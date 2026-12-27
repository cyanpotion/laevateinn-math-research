package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.Draft;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class RevisionRecoveryTest {
    @TempDir Path home;
    private static final Draft REVISION = new Draft("Tree paths", "Every longest path has two distinct endpoints.");

    private Notebook paper(String collection, String id, String body) throws IOException {
        var book = new Notebook(home, home.resolve("player"), home.resolve(collection));
        book.store().create(id, "Trees");
        book.store().saveDraft(id, ArticleSource.write("Trees", body), null);
        return book;
    }

    private static Map<Path, String> fingerprint(Path root) throws IOException, NoSuchAlgorithmException {
        var result = new TreeMap<Path, String>();
        var hash = MessageDigest.getInstance("SHA-256");
        try (var files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                result.put(root.relativize(file), HexFormat.of().formatHex(hash.digest(Files.readAllBytes(file))));
            }
        }
        return result;
    }

    @Test
    void reopensTheExactFullManuscriptWithoutChangingThePaperOrItsHistory() throws Exception {
        Path profile = home.resolve("玩家 æ");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "Where can a longest path end?").id(), "stable").id();
        book.saveDraft(id, "Trees", "Let T be a finite tree.");
        var original = fingerprint(book.collection());
        var draft = new Draft("Bounds for $n$ vertices", "# Proof\r\n\r\n"
                + "A path in a tree cannot contain a repeated vertex.\r\n".repeat(2200)
                + "Hence $1 \\le n$.  \n");
        assertTrue(draft.body().length() > 65_535);
        RevisionRecovery.save(book, id, 1, profile, draft);
        var reopened = new Notebook(home, profile);
        assertEquals(draft, RevisionRecovery.load(reopened, id, 1, profile).orElseThrow());
        assertTrue(RevisionRecovery.load(reopened, id, 1, home.resolve("another-player")).isEmpty());
        RevisionRecovery.save(reopened, id, 1, profile, REVISION);
        assertEquals(REVISION, RevisionRecovery.load(book, id, 1, profile).orElseThrow());
        assertEquals(original, fingerprint(book.collection()));
    }

    @Test
    void sameNumberDifferentSourceAndSameSourceDifferentPaperOrEditionNeverMatch() throws Exception {
        Path profile = home.resolve("player");
        var first = paper("first", "A", "A path has vertices.");
        RevisionRecovery.save(first, "A", 1, profile, REVISION);
        var second = paper("second", "A", "A different base.");
        assertTrue(RevisionRecovery.load(second, "A", 1, profile).isEmpty());
        var different = new Draft("Other tree", "Every leaf is a vertex.");
        RevisionRecovery.save(second, "A", 1, profile, different);
        assertEquals(REVISION, RevisionRecovery.load(first, "A", 1, profile).orElseThrow());
        var store = first.store();
        var source = store.readVersion("A", 1);
        store.create("B", "Trees");
        store.saveDraft("B", source, null);
        assertTrue(RevisionRecovery.load(first, "B", 1, profile).isEmpty());
        var working = store.open("A").directory().resolve("manuscript/main.tex");
        Files.writeString(working, "External edits");
        assertTrue(RevisionRecovery.load(first, "A", 1, profile).isEmpty());
        assertThrows(IOException.class, () -> RevisionRecovery.save(first, "A", 1, profile, different));
        Files.writeString(working, source);
        assertEquals(REVISION, RevisionRecovery.load(first, "A", 1, profile).orElseThrow());
        store.saveDraft("A", source, null);
        assertTrue(RevisionRecovery.load(first, "A", 1, profile).isEmpty());
        assertTrue(RevisionRecovery.load(first, "A", 2, profile).isEmpty());
        assertThrows(IOException.class, () -> RevisionRecovery.save(first, "A", 1, profile, different));
        assertEquals(different, RevisionRecovery.load(second, "A", 1, profile).orElseThrow());
    }

    @Test
    void unsafeOrMalformedEditsCannotReplaceAnExistingCandidate() throws Exception {
        var book = paper("papers", "A", "Let T be a tree.");
        Path profile = home.resolve("player");
        RevisionRecovery.save(book, "A", 1, profile, REVISION);
        for (var invalid : List.of(new Draft("Title\nBy Someone", "Proof."),
                new Draft("Author: Example Person", "Proof."),
                new Draft("Title", "Contact sample@example.invalid for details."),
                new Draft("Title", "Affiliation: Synthetic Laboratory"),
                new Draft("Title", "Proof of $\\unsupported{n}$."))) {
            assertThrows(IOException.class, () -> RevisionRecovery.save(book, "A", 1, profile, invalid));
        }
        assertThrows(IOException.class, () -> RevisionRecovery.save(book, "A", 1, book.collection(), REVISION));
        assertEquals(REVISION, RevisionRecovery.load(book, "A", 1, profile).orElseThrow());
    }

    @Test
    void rejectsCorruptionAndRechecksBothManuscriptRulesEvenWithAValidChecksum() throws Exception {
        var book = paper("papers", "A", "An acyclic graph.");
        Path profile = home.resolve("player");
        RevisionRecovery.save(book, "A", 1, profile, REVISION);
        Path file;
        try (var entries = Files.list(profile.resolve("revision-recovery"))) {
            file = entries.filter(p -> p.toString().endsWith(".bin")).findFirst().orElseThrow();
        }
        byte[] record = Files.readAllBytes(file);
        byte[] damaged = record.clone();
        damaged[damaged.length - 1] ^= 1;
        for (var bytes : List.of(new byte[0], damaged)) {
            Files.write(file, bytes);
            assertThrows(IOException.class, () -> RevisionRecovery.load(book, "A", 1, profile));
        }
        // A checksum detects damage, not whether the restored text is safe to edit or share.
        var binding = HexFormat.of().parseHex(file.getFileName().toString().replace(".bin", ""));
        for (String invalid : List.of("Title\nAffiliation: Synthetic Laboratory", "Title\nUnclosed $n.")) {
            var bytes = invalid.getBytes(UTF_8);
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(binding);
            Files.write(file, ByteBuffer.allocate(36 + bytes.length).put(record, 0, 4)
                    .put(digest.digest(bytes)).put(bytes).array());
            assertThrows(IOException.class, () -> RevisionRecovery.load(book, "A", 1, profile));
        }
    }
}
