package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class SourceCacheExclusionTest {
    private static final String HASH = "ab".repeat(32);
    private static final String INDEX = HASH + ".json";
    private static final String CACHE = "public-" + HASH + ".pdf";
    private static final List<String> PRIVATE = List.of(CACHE, "removed-" + HASH, INDEX + ".cleared");
    private static final String HEADER = "{\"scope\":\"" + INDEX + "\",\"checksum\":\""
            + "de".repeat(32) + "\",\"items\":";
    private static final String RECORD = HEADER + "{\"P0123456789abcde\":{\"path\":\"local.pdf\"}}}";
    @TempDir Path root;

    @Test void onlyExactArtifactsAndSourceArchiveHeadersMatch() throws IOException {
        for (String file : PRIVATE) {
            String name = file.toUpperCase(Locale.ROOT);
            assertTrue(ProfileRecords.named(Path.of(name)));
            assertTrue(ProfileRecords.contains("100755 " + name + "\0"));
            assertFalse(ProfileRecords.named(Path.of(name + ".bak")));
            assertFalse(ProfileRecords.contains("100644 " + name + ".bak\0"));
            byte[] tree = ("100644 " + file + "\0").getBytes(UTF_8);
            var scanner = new CollectionHistory.CredentialCheck();
            scanner.accept(tree, 20);
            byte[] tail = Arrays.copyOfRange(tree, 20, tree.length);
            var error = assertThrows(IOException.class, () -> scanner.accept(tail, tail.length));
            assertEquals(CollectionMigration.PRIVATE, error.getMessage());
        }
        assertTrue(ProfileRecords.named(Path.of("Sources", INDEX)));
        assertTrue(ProfileRecords.contains(HEADER + "{}}"));
        assertTrue(ProfileRecords.contains(RECORD.replace("\":", "\" : ")));
        assertFalse(ProfileRecords.contains(HEADER + "[]}"));
        assertFalse(ProfileRecords.contains("40000 sources\0"));
        for (String name : List.of("sources", INDEX, HASH + ".pdf", "public-notes.pdf", "removed-data",
                "notes.json.cleared", "public-" + HASH.substring(1) + ".pdf")) {
            assertFalse(ProfileRecords.named(Path.of(name)), name);
            assertFalse(ProfileRecords.contains("100644 " + name + "\0"), name);
        }
    }

    @Test void legacyImportKeepsTheActualPdfAndOrdinarySourcesButOmitsASecondCachedPdf() throws IOException {
        Path old = root.resolve("old");
        Path paper = Files.createDirectories(old.resolve("papers/Entry"));
        Path sources = Files.createDirectory(paper.resolve("sources"));
        byte[] pdf = PaperPdf.draft("Example", "A test");
        Files.write(sources.resolve("public-notes.pdf"), pdf);
        Files.write(sources.resolve(CACHE), PaperPdf.draft("Other", "An unrelated reference"));
        Files.writeString(sources.resolve("methods.txt"), "Methods");
        Path research = Files.createDirectory(paper.resolve("research"));
        Files.writeString(Files.createDirectory(research.resolve("sources")).resolve(INDEX), "torn");
        Files.writeString(research.resolve(INDEX), "{\"samples\":[1]}");
        Files.writeString(research.resolve("renamed.txt"), "x".repeat(8190) + RECORD);

        var candidate = LegacyPreview.scan(old).papers().getFirst();
        assertTrue(candidate.issues().contains(LegacyPreview.Issue.PRIVATE_OMITTED));
        assertEquals(List.of("research/" + INDEX, "sources/methods.txt", "sources/public-notes.pdf"),
                candidate.items().stream().map(LegacyPreview.Item::path).sorted().toList());
        var material = LegacyCopy.prepare(old, candidate);
        assertArrayEquals(pdf, material.pdf().orElseThrow());
        Path history = Files.createDirectory(root.resolve("history"));
        material.copyTo(history);
        assertEquals(material.fingerprint(), LegacyCopy.verify(history));
        Path index = history.resolve("history.json");
        Files.writeString(index, Files.readString(index).replace("public-notes.pdf", CACHE));
        assertThrows(IOException.class, () -> LegacyCopy.verify(history));
    }

    @Test void collectionChecksLooseCopiesAndHistoricalTreeNamesBeforeCopying() throws IOException {
        Path profile = root.resolve("player");
        var book = new Notebook(root, profile);
        var paper = book.start(book.topics().add("Trees", "Count edges.").id(), "stable");
        book.store().saveEvidence(paper.id(), "research/sources/results.json", "{}".getBytes(UTF_8));
        Path target = root.resolve("copy");
        CollectionMigration.preview(book.collection(), target, profile);
        Path sources = paper.directory().resolve("research/sources");
        for (String file : PRIVATE) {
            Path misplaced = Files.createFile(sources.resolve(file));
            assertPrivate(book, target, profile);
            Files.delete(misplaced);
        }
        Path renamed = Files.writeString(sources.resolve("entry.txt"), RECORD);
        assertPrivate(book, target, profile);
        Files.delete(renamed);

        // Only the Git tree retains the private filename. The blob itself is ordinary research data.
        book.store().saveEvidence(paper.id(), "research/sources/" + CACHE, "sample".getBytes(UTF_8));
        Files.delete(sources.resolve(CACHE));
        assertPrivate(book, target, profile);
    }

    private static void assertPrivate(Notebook book, Path target, Path profile) {
        var error = assertThrows(IOException.class, () -> CollectionMigration.preview(book.collection(), target, profile));
        assertEquals(CollectionMigration.PRIVATE, error.getMessage());
        assertTrue(Files.notExists(target));
    }
}
