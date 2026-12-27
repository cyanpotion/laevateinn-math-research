package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

final class StudioAssistantUsageTest {
    @TempDir Path home;

    @Test void onlyIndexesCurrentCandidatesWithoutEchoingOrSavingThem() throws IOException {
        Path profile = home.resolve("private-profile");
        var notebook = new Notebook(home, profile);
        notebook.store().create("synthetic", "PrivateTitle");
        notebook.store().saveDraft("synthetic", "PrivateManuscript", null);
        String form = StudioAssistantActions.template("prior", notebook, "synthetic", 1, home, profile)
                .replace("检索日期=", "检索日期=2023-02-01")
                .replace("已查渠道=", "已查渠道=PrivateLibrary");
        StudioAssistantActions.save("prior", notebook, "synthetic", 1, home, profile, form);
        assertTrue(StudioAssistantActions.excerpt("prior", notebook, "synthetic", 1, home, profile)
                .contains("2023-02-01"));
        var before = snapshot();
        var report = StudioAssistantUsage.report(notebook, "synthetic", 1, home, profile);
        assertEquals(before, snapshot());
        assertEquals(18, report.lines().count());
        assertTrue(report.contains("前作对照（prior）  可预览摘录"), report);
        assertTrue(report.contains("资料档案（sources）  本版暂无可用摘录"), report);
        assertTrue(report.contains("不会自动选入讨论"), report);
        assertTrue(report.contains("不代表研究完成或通过验收"));
        assertTrue(report.contains("可预览 " + report.lines().filter(s -> s.endsWith("可预览摘录")).count() + " / 16"));
        for (String value : List.of("Private", "synthetic", "2023-02-01", "未核对原文", home.toString())) {
            assertFalse(report.contains(value), report);
        }
        assertTrue(StudioAssistantUsage.report(notebook, "synthetic", 1, home, home.resolve("other"))
                .contains("前作对照（prior）  本版暂无可用摘录"));

        try (var files = Files.list(profile.resolve("prior"))) {
            Files.writeString(files.filter(p -> p.toString().endsWith(".txt")).findFirst().orElseThrow(), "Private");
        }
        var damaged = StudioAssistantUsage.report(notebook, "synthetic", 1, home, profile);
        assertTrue(damaged.contains("前作对照（prior）  资料读取或校验失败"), damaged);
        assertFalse(damaged.contains("Private"));
        assertTrue(damaged.contains("修订说明（revisiondesk）"));
    }

    @Test void changedAndUnreadableSourcesAreDistinctFromMissingAndDamagedRegistrations() throws IOException {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        notebook.store().create("p", "Local");
        notebook.store().saveDraft("p", "Example", null);
        var pdf = Files.write(home.resolve("Private-Source.pdf"), PaperPdf.draft("Private", "Private text"));
        String form = """
                操作=登记
                编号=PrivateID
                题名=Private title
                来源=Private library
                版本=Private edition
                用途=Private claim
                页码=1
                PDF=%s
                """.formatted(pdf);
        assertTrue(StudioAssistantActions.save("sources", notebook, "p", 1, home, profile, form).contains("已登记"));
        String ready = StudioAssistantUsage.report(notebook, "p", 1, home, profile);
        assertTrue(ready.contains("资料档案（sources）  可预览摘录"), ready);
        long available = ready.lines().filter(s -> s.endsWith("可预览摘录")).count();
        Files.writeString(pdf, "Private changed bytes");
        String changed = StudioAssistantUsage.report(notebook, "p", 1, home, profile);
        Files.delete(pdf);
        String missing = StudioAssistantUsage.report(notebook, "p", 1, home, profile);
        for (String report : List.of(changed, missing)) {
            assertTrue(report.contains("资料档案（sources）  原件或登记状态待核"), report);
            assertTrue(report.contains("可预览 " + (available - 1) + " / 16"), report);
        }
        try (var files = Files.list(profile.resolve("sources"))) {
            Files.writeString(files.filter(p -> p.toString().endsWith(".json")).findFirst().orElseThrow(), "Private");
        }
        String corrupt = StudioAssistantUsage.report(notebook, "p", 1, home, profile);
        assertTrue(corrupt.contains("资料档案（sources）  资料读取或校验失败"), corrupt);
        for (String report : List.of(ready, changed, missing, corrupt)) {
            for (String value : List.of("Private", home.toString(), "登记时 PDF", "前作资料登记共")) {
                assertFalse(report.contains(value), report);
            }
        }
    }

    @Test void alteredArchiveCannotGiveAFalseEmptyOrAvailableIndex() throws IOException {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        notebook.store().create("p", "Private");
        var paper = notebook.store().saveDraft("p", "Private original", PaperPdf.draft("Private", "Private text"));
        var version = paper.versions().getFirst();
        Files.writeString(version.pdf().orElseThrow(), "Private changed PDF");
        var pdf = StudioAssistantUsage.report(notebook, "p", 1, home, profile);
        assertTrue(pdf.contains("归档 PDF 无法核对"), pdf);
        Files.delete(version.pdf().orElseThrow());
        assertEquals(pdf, StudioAssistantUsage.report(notebook, "p", 1, home, profile));
        Files.writeString(version.source(), "Private changed source");
        var source = StudioAssistantUsage.report(notebook, "p", 1, home, profile);
        assertTrue(source.contains("归档原稿无法核对"), source);
        for (String blocked : List.of(pdf, source)) {
            assertTrue(blocked.contains("可预览 0 / 16"), blocked);
            assertFalse(blocked.contains("本版暂无可用摘录"), blocked);
            assertFalse(blocked.contains("Private"), blocked);
            assertFalse(blocked.contains(home.toString()), blocked);
        }
    }

    @Test void privateAttachmentsOnAnImportedPdfCannotBePreviewedForDiscussion() throws IOException {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var source = Files.write(home.resolve("Private.pdf"), PaperPdf.draft("Private", "Synthetic text."));
        String id = notebook.importPdf(source).id();
        attachLetter(notebook, id, profile);
        checkReadOnly(notebook, id, profile);
    }

    @Test void shelvingInAnotherWindowRetiresPreviewsWithoutAddingAnEdition() throws IOException {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String id = notebook.start(notebook.topics().add("Trees", "How many leaves?").id(), null, 1).id();
        notebook.saveDraft(id, "Trees", "Consider a finite tree.");
        attachLetter(notebook, id, profile);
        assertTrue(StudioAssistantUsage.report(notebook, id, 1, home, profile).contains("投稿附信（letters）  可预览摘录"));

        var other = new Notebook(home, profile);
        var run = other.run(id).orElseThrow();
        for (int step = 1; step <= 7; step++) {
            run = run.dispatch("v1", "rules");
            run = LegacySkip.skip(run.finish(run.pending().id(), StepReport.unverified("v1", "Open")));
        }
        other.saveRun(id, run);
        assertEquals(Notebook.Kind.COMPLETED, notebook.kind(id));
        assertEquals(1, notebook.store().open(id).versions().size());
        checkReadOnly(notebook, id, profile);
    }

    private void attachLetter(Notebook notebook, String id, Path profile) throws IOException {
        String form = StudioAssistantActions.template("letters", notebook, id, 1, home, profile);
        StudioAssistantActions.save("letters", notebook, id, 1, home, profile, form + " Private text.");
        assertFalse(StudioAssistantActions.excerpt("letters", notebook, id, 1, home, profile).isBlank());
    }

    private void checkReadOnly(Notebook notebook, String id, Path profile) throws IOException {
        var before = snapshot();
        String report = StudioAssistantUsage.report(notebook, id, 1, home, profile);
        assertEquals(before, snapshot());
        assertTrue(report.contains("可预览 0 / 16"), report);
        assertTrue(report.contains("只读"), report);
        assertFalse(report.contains("可预览摘录"), report);
        assertFalse(report.contains("Private"), report);
    }

    @Test void historicalMissingAndCancelledScansNeverOfferMaterial() throws IOException {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        notebook.store().create("p", "Example");
        notebook.store().saveDraft("p", "first", null);
        notebook.store().saveDraft("p", "second", null);
        String previous = StudioAssistantUsage.report(notebook, "p", 1, home, profile);
        assertEquals(16, previous.lines().filter(s -> s.contains("历史版只读")).count());
        assertTrue(previous.contains("可预览 0 / 16"));
        assertThrows(IOException.class, () -> StudioAssistantUsage.report(notebook, "p", 3, home, profile));
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class,
                    () -> StudioAssistantUsage.report(notebook, "p", 2, home, profile));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    private Map<Path, Long> snapshot() throws IOException {
        var entries = new TreeMap<Path, Long>();
        try (var files = Files.walk(home)) {
            for (Path path : files.toList()) entries.put(path, Files.getLastModifiedTime(path).toMillis());
        }
        return entries;
    }
}
