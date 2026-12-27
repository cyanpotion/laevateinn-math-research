package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.migration.LegacyCopy;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.charset.StandardCharsets.UTF_16;
import static org.junit.jupiter.api.Assertions.*;

class LegacyArchiveTest {
    @TempDir Path home;
    private Path legacy() { return home.resolve("older"); }
    private Notebook desk() throws IOException { return new Notebook(home, home.resolve("profile")); }

    private Path old(String relative) throws IOException {
        Path file = legacy().resolve("papers/beta").resolve(relative);
        Files.createDirectories(file.getParent());
        return file;
    }

    private LegacyCopy.Material review() throws IOException {
        return LegacyCopy.prepare(legacy(), LegacyPreview.scan(legacy()).papers().getFirst());
    }

    @Test void preservesOriginalFilesInOneLocalCommitWithoutActivatingHistoricalEvidence() throws Exception {
        String text = "A tree consists of vertices.\r\n";
        var main = Files.writeString(old("src/main.tex"), text, UTF_16);
        var bytes = PaperPdf.draft("Trees", "A tree consists of vertices.");
        Files.write(old("main.pdf"), bytes);
        Files.writeString(old("research/state.json"), "{\"paper_id\":\"beta\",\"title\":\"Trees\",\"stage\":\"passed\"}");
        Files.writeString(old("research/claims.json"), "{\"claim\":\"historical only\"}");
        Files.writeString(old("experiments/check.py"), "raise RuntimeError('never executed')");
        Files.writeString(old(".git/config"), "old config");
        Files.writeString(old("private/contacts.txt"), "not imported");
        var material = review();
        var book = desk();
        assertTrue(book.findLegacy(material.fingerprint()).isEmpty());
        var entry = book.importLegacy(material);
        String id = entry.id();
        Path repository = entry.directory();
        assertEquals(Notebook.legacyId(material.fingerprint()), id);
        assertNotEquals("beta", id);
        assertEquals("Trees", entry.title());
        assertEquals(Notebook.Kind.IMPORTED, book.kind(id));
        assertTrue(book.run(id).isEmpty() && book.origin(id).isEmpty() && book.draft(id).isEmpty());
        assertTrue(book.topics().cards().isEmpty());
        assertFalse(book.articleBuildVerified(id, 1));
        assertEquals(text, book.store().readVersion(id, 1));
        assertArrayEquals(bytes, book.store().readPdf(id, 1, bytes.length));
        assertEquals(text, Files.readString(main, UTF_16));
        assertEquals("old config", Files.readString(old(".git/config")));
        assertFalse(Files.exists(repository.resolve("research/claims.json")));
        assertFalse(Files.exists(repository.resolve("experiments/check.py")));
        material.verify(repository.resolve("research/legacy"));
        assertEquals("", git(repository, "remote"));
        assertEquals("", git(repository, "status", "--porcelain"));
        assertEquals("1", git(repository, "rev-list", "--count", "HEAD"));
        String tracked = git(repository, "ls-files");
        assertTrue(tracked.contains("research/legacy/history.json"));
        assertFalse(tracked.contains("private/") || tracked.contains(".py"));
        assertThrows(IOException.class, () -> book.saveDraft(id, 1, "Wrong", "Do not change the baseline."));
        assertThrows(IOException.class, () -> book.store().saveDraft(id, 1, "bad", null));
        assertThrows(IOException.class, () -> book.store().saveEvidence(id, "research/legacy/history.json", bytes));

        var reopened = desk();
        assertEquals(entry, reopened.importLegacy(material));
        assertEquals("1", git(repository, "rev-list", "--count", "HEAD"));
        Files.move(legacy(), home.resolve("detached"));
        assertEquals(Optional.of(id), reopened.findLegacy(material.fingerprint()));
        assertEquals(Optional.of(text), reopened.legacySource(id));
        assertEquals(1, reopened.store().list().size());
    }

    @Test void sourceOnlyAndPdfOnlyCopiesStayDistinctFromSingleFileImport() throws Exception {
        var book = desk();
        String text = "There are two leaves.";
        Path source = Files.writeString(old("main.tex"), text);
        var article = book.importLegacy(review());
        assertEquals(Optional.of(text), book.legacySource(article.id()));
        assertTrue(article.versions().getFirst().pdf().isEmpty());
        Files.delete(source);
        byte[] content = PaperPdf.draft("Trees", "Only the PDF survived.");
        Path pdf = Files.write(old("main.pdf"), content);
        var copy = book.importLegacy(review());
        assertNotEquals(article.id(), copy.id());
        assertTrue(book.legacySource(copy.id()).isEmpty());
        assertArrayEquals(content, book.store().readPdf(copy.id(), 1, content.length));
        var independent = book.importPdf(pdf);
        assertNotEquals(copy.id(), independent.id());
        assertTrue(book.legacySource(independent.id()).isEmpty());
        assertEquals(3, book.store().list().size());
        assertEquals(Optional.of(text), desk().legacySource(article.id()));
    }

    @Test void changedInputsAndOverlappingCollectionsNeverPublishPartialEntries() throws Exception {
        Path main = Files.writeString(old("main.tex"), "Original theorem.");
        var material = review();
        var book = desk();
        var misplaced = new Notebook(home, home.resolve("profile"), legacy().resolve("nested"));
        assertThrows(IOException.class, () -> misplaced.importLegacy(material));
        assertFalse(Files.exists(misplaced.collection()));
        Files.writeString(main, "Changed theorem.");
        assertThrows(IOException.class, () -> book.importLegacy(material));
        assertTrue(book.store().list().isEmpty());
        assertTrue(book.findLegacy(material.fingerprint()).isEmpty());
        assertEquals("Changed theorem.", Files.readString(main));
        var saved = book.importLegacy(review());
        assertEquals(Optional.of("Changed theorem."), book.legacySource(saved.id()));
    }

    @Test void restartRechecksAndReusesOnlyCompletedHistoricalFiles() throws Exception {
        Path first = Files.writeString(old("main.tex"), "A connected tree.");
        Files.writeString(old("research/claims.json"), "{\"claim\":\"historical\"}");
        var material = review();
        var book = desk();
        String id = Notebook.legacyId(material.fingerprint());
        Path pending = Files.createDirectories(book.collection().resolve(".creating-legacy-" + id));
        Path partial = Files.copy(first, pending.resolve("item-00001.bin"));
        Object key = RecoveryFiles.fileKey(partial);
        assertTrue(book.store().list().isEmpty());
        var saved = desk().importLegacy(material);
        Path history = saved.directory().resolve("research/legacy");
        assertEquals(key, RecoveryFiles.fileKey(history.resolve("item-00001.bin")));
        assertTrue(Files.notExists(pending));
        material.verify(history);
        assertEquals(Optional.of(id), book.findLegacy(material.fingerprint()));
    }

    @Test void anExistingLocalNotebookWithTheSameIdIsNeverConvertedIntoAnImport() throws Exception {
        Files.writeString(old("main.tex"), "We count the components.");
        var material = review();
        String id = Notebook.legacyId(material.fingerprint());
        var book = desk();
        var existing = book.store().create(id, "Independent work");
        book.store().saveEvidence(id, "research/legacy/notes.txt", "existing notes".getBytes(UTF_8));
        assertTrue(book.locateLegacy(material.fingerprint()).isEmpty());
        assertThrows(IOException.class, () -> book.importLegacy(material));
        assertEquals(existing, book.store().open(id));
        assertTrue(book.legacySource(id).isEmpty());
        assertEquals(1, book.store().saveDraft(id, 0, "Still editable", null).versions().size());
    }

    @Test void simultaneousImportsReuseOneBaselineAndTamperingNeverTriggersReplacement() throws Exception {
        Files.writeString(old("main.tex"), "A tree has no cycles.");
        var material = review();
        var a = desk();
        var b = desk();
        var gate = new CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = pool.submit(() -> { gate.await(); return a.importLegacyReceipt(material); });
            var two = pool.submit(() -> { gate.await(); return b.importLegacyReceipt(material); });
            assertEquals(one.get().paper(), two.get().paper());
            assertNotEquals(one.get().created(), two.get().created());
        }
        assertEquals(1, a.store().list().size());
        var entry = a.store().list().getFirst();
        String fingerprint = material.fingerprint();
        Path config = entry.directory().resolve(".git/config");
        String original = Files.readString(config);
        Files.writeString(config, original + "[remote \"bad\"]\n\turl = ignored\n");
        assertEquals(Optional.of(entry.id()), b.locateLegacy(fingerprint));
        assertThrows(IOException.class, () -> b.findLegacy(fingerprint));
        Files.writeString(config, original);
        Path changed = entry.directory().resolve("research/legacy/item-00001.bin");
        Files.writeString(changed, "Changed!");
        assertThrows(IOException.class, () -> a.legacySource(entry.id()));
        assertThrows(IOException.class, () -> b.locateLegacy(fingerprint));
        assertThrows(IOException.class, () -> b.importLegacy(material));
        assertEquals("Changed!", Files.readString(changed));
        assertEquals(1, a.store().list().size());
    }

    private static String git(Path root, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true);
        var env = builder.environment();
        env.keySet().removeIf(key -> key.toUpperCase(Locale.ROOT).startsWith("GIT_"));
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        var process = builder.start();
        String result = new String(process.getInputStream().readAllBytes(), UTF_8);
        assertEquals(0, process.waitFor(), result);
        return result.strip();
    }
}
