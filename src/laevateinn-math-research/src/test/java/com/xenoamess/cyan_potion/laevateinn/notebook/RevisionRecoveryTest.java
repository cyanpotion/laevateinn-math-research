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
                + "A path in a tree cannot contain a repeated vertex.\r\n".repeat(85_000)
                + "Hence $1 \\le n$.  \n");
        assertTrue(draft.body().length() > 4 * 1024 * 1024);
        RevisionRecovery.save(book, id, 1, profile, draft);
        var reopened = new Notebook(home, profile);
        assertTrue(draft.equals(RevisionRecovery.load(reopened, id, 1, profile).orElseThrow()));
        assertTrue(RevisionRecovery.load(reopened, id, 1, home.resolve("another-player")).isEmpty());
        RevisionRecovery.save(reopened, id, 1, profile, REVISION);
        assertEquals(REVISION, RevisionRecovery.load(book, id, 1, profile).orElseThrow());
        assertEquals(original, fingerprint(book.collection()));
    }

    @Test
    void aLargeArchivedBaseStillRequiresTheExactWorkingCopyThroughItsLastByte() throws Exception {
        Path profile = home.resolve("player");
        var book = paper("papers", "A", "A tree has one fewer edge than vertices.\n".repeat(45_000));
        String source = book.store().readVersion("A", 1);
        assertTrue(source.length() > 4 * 1024 * 1024);
        var before = fingerprint(book.collection());
        RevisionRecovery.save(book, "A", 1, profile, REVISION);
        var reopened = new Notebook(home, profile, book.collection());
        assertEquals(REVISION, RevisionRecovery.load(reopened, "A", 1, profile).orElseThrow());
        assertEquals(before, fingerprint(book.collection()));

        var working = reopened.store().open("A").directory().resolve("manuscript/main.tex");
        Files.writeString(working, source.substring(0, source.length() - 1) + " ");
        assertTrue(RevisionRecovery.load(reopened, "A", 1, profile).isEmpty());
        assertThrows(IOException.class, () -> RevisionRecovery.save(reopened, "A", 1, profile,
                new Draft("New proposal", "The change must not be adopted.")));
        Files.writeString(working, source);
        assertEquals(REVISION, RevisionRecovery.load(reopened, "A", 1, profile).orElseThrow());
        assertEquals(before, fingerprint(book.collection()));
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
        // Pin the original RVC1 file name, header and checksum independently of the current writer.
        var sha = MessageDigest.getInstance("SHA-256");
        byte[] binding = sha.digest(("A\n1\n" + book.store().readVersion("A", 1)).getBytes(UTF_8));
        Path file = profile.resolve("revision-recovery").resolve(HexFormat.of().formatHex(binding) + ".bin");
        byte[] record = Files.readAllBytes(file);
        byte[] payload = (REVISION.title() + "\n" + REVISION.body()).getBytes(UTF_8);
        sha.update(binding);
        assertArrayEquals(ByteBuffer.allocate(36 + payload.length).putInt(0x52564301)
                .put(sha.digest(payload)).put(payload).array(), record);
        byte[] damaged = record.clone();
        damaged[damaged.length - 1] ^= 1;
        for (var bytes : List.of(new byte[0], damaged)) {
            Files.write(file, bytes);
            assertThrows(IOException.class, () -> RevisionRecovery.load(book, "A", 1, profile));
        }
        // A checksum detects damage, not whether the restored text is safe to edit or share.
        for (var bytes : List.of("Title\nAffiliation: Synthetic Laboratory".getBytes(UTF_8),
                "Title\nUnclosed $n.".getBytes(UTF_8), new byte[]{'T', '\n', 'A', (byte) 0xff})) {
            sha.update(binding);
            Files.write(file, ByteBuffer.allocate(36 + bytes.length).put(record, 0, 4)
                    .put(sha.digest(bytes)).put(bytes).array());
            assertThrows(IOException.class, () -> RevisionRecovery.load(book, "A", 1, profile));
        }
    }
}
