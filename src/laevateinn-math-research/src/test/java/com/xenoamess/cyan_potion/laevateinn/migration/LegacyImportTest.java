package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.migration.LegacyImport.Result;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyImport.Status;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xenoamess.cyan_potion.laevateinn.migration.LegacyImport.Status.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real local repositories, synthetic source workspaces and a temporary profile only. */
class LegacyImportTest {
    @TempDir Path home;

    private Notebook book() throws IOException {
        return new Notebook(home, home.resolve("profile"));
    }

    private Path old() { return home.resolve("old synthetic workspace"); }

    private Path put(String name, String value) throws IOException {
        Path file = old().resolve("papers").resolve(name);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, value);
    }

    private void paper(String name, String id, String title) throws IOException {
        put(name + "/main.md", "Synthetic content " + name);
        put(name + "/research/state.json",
                "{\"paper_id\":\"" + id + "\",\"title\":\"" + title + "\",\"stage\":\"done\"}");
    }

    private static List<Status> statuses(Result result) {
        return result.items().stream().map(LegacyImport.Item::status).toList();
    }

    @Test void formStartsEmptyAndOnlyItsFirstLineCanGrantASelection() throws Exception {
        var notebook = book();
        put("a/main.md", "PRIVATE SOURCE BODY");
        put("b/main.tex", "Another text");
        put("c/main.typ", "Another proof");
        var plan = LegacyImport.plan(old(), notebook);
        String empty = plan.template();
        assertTrue(empty.startsWith("选择=\n"));
        assertFalse(empty.contains(home.toString()));
        assertFalse(empty.contains("PRIVATE SOURCE BODY"));
        for (String invalid : List.of("", " ", "*", "0", "1,", "01", "1-5", "1-2,2", "2-1", "+3",
                "1,3,4", "1-999999999999", "a/main.md", "\n1", "1\n选择=2", "全部")) {
            assertThrows(IOException.class, () -> plan.select(invalid), invalid);
        }
        String filled = empty.replace("选择=", "选择=1，2-3");
        for (String bad : List.of(empty, filled + " ", filled.replace("#2", "#1"), "选择=1", "选择=1\n" + filled)) {
            assertThrows(IOException.class, () -> plan.selectForm(bad));
        }
        assertThrows(IOException.class, () -> LegacyImport.plan(old(), notebook).selectForm(filled));
        var selection = plan.selectForm(filled.replace("\n", "\r\n"));
        assertTrue(selection.confirmation().contains("6 个文件"));
        assertTrue(selection.confirmation().contains(plan.rows().stream().mapToLong(LegacyImport.Row::bytes).sum() + " 字节"));
        assertEquals(List.of(DEFERRED, DEFERRED, DEFERRED), statuses(selection.run(() -> true)));
        assertFalse(Files.exists(notebook.collection()));
        assertThrows(IOException.class, () -> LegacyImport.plan(old(), new Notebook(home, home.resolve("profile"), old())));
    }

    @Test void blockedRowsAndMissingSubmodulesDoNotGrantPermissionsToOtherRows() throws Exception {
        var notebook = book();
        put("INDEX.md", "| ID | Title |\n| --- | --- |\n| orphan | missing |\n");
        Files.writeString(old().resolve(".gitmodules"), "path = papers/empty\nurl = https://hidden.invalid/\n");
        Files.createDirectories(old().resolve("papers/empty"));
        paper("a", "repeated", "First");
        paper("b", "repeated", "Second");
        put("c/main.md", "Same content");
        put("d/main.md", "Same content");
        put("e/main.tex", "\\author{Hidden Name}");
        put("f/main.md", "unambiguous");
        put("g/main.md", "not unique");
        put("g/src/main.tex", "also main");
        paper("h", "occupied", "Latex");
        Files.createDirectories(notebook.collection().resolve("paper-OCCUPIED"));
        var plan = LegacyImport.plan(old(), notebook);
        assertEquals(List.of(CONFLICT, CONFLICT, CONFLICT, CONFLICT, BLOCKED, MISSING, READY, CONFLICT, CONFLICT, MISSING),
                plan.rows().stream().map(LegacyImport.Row::status).toList());
        assertFalse(plan.template().contains("Hidden Name"));
        assertFalse(plan.template().contains("hidden.invalid"));
        assertTrue(plan.template().contains("仅有索引"));
        assertTrue(plan.template().contains("未检出"));
        for (var row : plan.rows()) {
            if (!row.selectable()) assertThrows(IOException.class, () -> plan.select("7," + row.number()));
        }
        assertTrue(notebook.store().list().isEmpty());
    }

    @Test void sameTitlesAreNeverMergedAndRestartOnlyAddsOutstandingPapers() throws Exception {
        var notebook = book();
        paper("a", "first", "Same title");
        paper("b", "second", "Same title");
        var original = put("b/private/profile.txt", "NEVER IMPORT THIS");
        put("b/.git/hooks/post-checkout", "not executable");
        put("b/research/claims.json", "{\"status\":\"verified\"}");
        var plan = LegacyImport.plan(old(), notebook);
        assertTrue(plan.rows().stream().allMatch(row -> row.selectable() && row.detail().contains("同名")));
        var selection = plan.select("2,1");
        var checks = new AtomicInteger();
        var batch = selection.run(() -> checks.incrementAndGet() > 1);
        assertEquals(List.of(IMPORTED, DEFERRED), statuses(batch), batch.report());
        var id = batch.items().getFirst().paperId();
        var imported = notebook.store().open(id);
        assertEquals(Notebook.Kind.IMPORTED, notebook.kind(id));
        assertTrue(notebook.run(id).isEmpty());
        assertTrue(notebook.origin(id).isEmpty());
        assertEquals("Synthetic content b", notebook.legacySource(id).orElseThrow());
        assertFalse(Files.exists(imported.directory().resolve("research/claims.json")));
        assertFalse(Files.exists(imported.directory().resolve(".git/hooks/post-checkout")));
        assertEquals("NEVER IMPORT THIS", Files.readString(original));
        var history = imported.directory().resolve("research/legacy/history.json");
        assertFalse(Files.readString(history).contains("profile.txt"));
        assertFalse(Files.readString(history).contains(old().toString()));
        var ref = imported.directory().resolve(".git/refs/heads/master");
        String head = Files.readString(ref);
        var reopened = book();
        var resume = LegacyImport.plan(old(), reopened);
        assertEquals(ALREADY, resume.rows().getLast().status());
        var continued = resume.select("1-2").run();
        assertEquals(List.of(IMPORTED, ALREADY), statuses(continued), continued.report());
        assertEquals(id, continued.items().getLast().paperId());
        assertNotEquals(id, continued.items().getFirst().paperId());
        assertEquals(2, reopened.store().list().size());
        assertEquals(List.of(ALREADY, ALREADY), statuses(selection.run()));
        assertEquals(head, Files.readString(ref));
        Files.writeString(history, "tampered");
        var damaged = LegacyImport.plan(old(), reopened);
        assertEquals(CONFLICT, damaged.rows().getLast().status());
        assertThrows(IOException.class, () -> damaged.select("2"));
        assertEquals("tampered", Files.readString(history));
    }

    @Test void selectionsBindToOriginalMaterialsEvenWhenRowNumbersChange() throws Exception {
        var notebook = book();
        put("b/main.md", "original b");
        put("c/main.md", "original c");
        var removed = put("d/main.md", "original d");
        var selection = LegacyImport.plan(old(), notebook).select("1,2,3");
        put("a/main.md", "inserted after selection");
        put("c/main.md", "replaced after selection");
        Files.delete(removed);
        var result = selection.run();
        assertEquals(List.of(IMPORTED, CHANGED, CHANGED), statuses(result), result.report());
        assertEquals("original b", notebook.legacySource(result.items().getFirst().paperId()).orElseThrow());
        assertEquals(1, notebook.store().list().size());
        assertFalse(result.report().contains("original b"));
        assertFalse(result.report().contains(home.toString()));
    }

    @Test void onlySelectedRowsCanWriteAndBadPdfDoesNotStopTheBatch() throws Exception {
        var notebook = book();
        put("a/main.pdf", "%PDF-1.7\nbroken file");
        var file = put("b/article.pdf", "");
        byte[] pdf;
        try (var doc = new PDDocument(); var out = new ByteArrayOutputStream()) {
            doc.addPage(new PDPage());
            doc.save(out);
            pdf = out.toByteArray();
        }
        Files.write(file, pdf);
        put("c/main.md", "not selected");
        var plan = LegacyImport.plan(old(), notebook);
        assertTrue(plan.rows().get(1).pdfOnly());
        var result = plan.select("1,2").run();
        assertEquals(List.of(FAILED, IMPORTED), statuses(result), result.report());
        assertEquals(1, notebook.store().list().size());
        var id = result.items().getLast().paperId();
        assertTrue(notebook.legacySource(id).isEmpty());
        assertArrayEquals(pdf, notebook.store().readPdf(id, 1, pdf.length));
        assertArrayEquals(pdf, Files.readAllBytes(file));
        assertEquals(Notebook.Kind.IMPORTED, notebook.kind(id));
        assertTrue(notebook.run(id).isEmpty());
    }

    @Test void changedDestinationIsNotAuthorizedAndSourceRootCannotBeSubstituted() throws Exception {
        var notebook = book();
        paper("old", "taken", "Example");
        var selected = LegacyImport.plan(old(), notebook).select("1");
        Files.createDirectories(notebook.collection().resolve("paper-taken"));
        assertEquals(List.of(CONFLICT), statuses(selected.run()));
        assertTrue(notebook.store().list().isEmpty());
        Files.move(old(), home.resolve("saved"));
        paper("old", "taken", "Example");
        assertThrows(IOException.class, selected::run);
        assertTrue(notebook.store().list().isEmpty());
    }

    @Test void uncreatedShelfCannotFollowAReplacedAncestorAfterApproval() throws Exception {
        Path drive = Files.createDirectory(home.resolve("目标盘"));
        Path shelf = drive.resolve("资料/旧稿");
        var notebook = new Notebook(home, home.resolve("profile"), shelf);
        var source = put("a/main.md", "Reviewed manuscript");
        var selected = LegacyImport.plan(old(), notebook).select("1");
        assertTrue(Files.notExists(shelf.getParent()));

        Files.move(drive, home.resolve("离线"));
        Files.createDirectory(drive);
        var denied = assertThrows(IOException.class, selected::run);
        assertFalse(denied.getMessage().contains(drive.toString()));
        assertTrue(Files.notExists(shelf.getParent()));
        assertEquals("Reviewed manuscript", Files.readString(source));

        var reviewed = LegacyImport.plan(old(), notebook).select("1").run();
        assertEquals(List.of(IMPORTED), statuses(reviewed), reviewed.report());
        assertEquals("Reviewed manuscript", notebook.legacySource(reviewed.items().getFirst().paperId()).orElseThrow());
    }

    @Test void concurrentWindowsCreateOneArchiveAndReportOnlyOneNewPaper() throws Exception {
        put("a/main.md", "One edition");
        var first = LegacyImport.plan(old(), book()).select("1");
        var second = LegacyImport.plan(old(), book()).select("1");
        var start = new CyclicBarrier(2);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = List.of(first, second).stream().map(batch -> workers.submit(() -> {
                start.await(15, TimeUnit.SECONDS);
                return batch.run().items().getFirst();
            })).toList();
            var one = futures.getFirst().get(30, TimeUnit.SECONDS);
            var two = futures.getLast().get(30, TimeUnit.SECONDS);
            assertEquals(one.paperId(), two.paperId());
            assertEquals(Set.of(IMPORTED, ALREADY), Set.of(one.status(), two.status()));
        }
        assertEquals(1, book().store().list().size());
    }

    @Test void locatingExistingPaperNeverAuthorizesRecreatingAnArchiveMovedAfterPreview() throws Exception {
        var notebook = book();
        put("a/main.md", "Unique source");
        put("ghp_synthetic-marker/main.md", "Sensitive folder");
        var plan = LegacyImport.plan(old(), notebook);
        assertFalse(plan.template().contains("ghp_synthetic-marker"));
        assertFalse(plan.rows().getLast().selectable());
        var id = plan.select("1").run().items().getFirst().paperId();
        var registered = LegacyImport.plan(old(), notebook);
        assertEquals(ALREADY, registered.rows().getFirst().status());
        var locate = registered.select("1");
        assertTrue(locate.confirmation().contains("0 个文件，0 字节"));
        var directory = notebook.store().open(id).directory();
        Files.move(directory, home.resolve("aside"));
        assertEquals(List.of(CHANGED), statuses(locate.run()));
        assertFalse(Files.exists(directory));
        assertTrue(notebook.store().list().isEmpty());
    }
}
