package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.submission.PortalForm.Field;
import com.xenoamess.cyan_potion.laevateinn.submission.PortalForm.Page;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueDesk;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import org.apache.pdfbox.Loader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class StudioSubmissionLengthTest {
    private static final Path HOME = Path.of(".");
    @TempDir Path profile;
    private Notebook book;
    private String id;

    @BeforeEach void setup() throws IOException {
        book = new Notebook(HOME, profile, profile.resolve("collection"));
        id = book.start(book.topics().add("Trees", "How many leaves?").id(), "stable").id();
    }

    private void selectShortNote() throws IOException {
        String revision = Stage.revisionOf(book, id);
        String rules = book.rules().snapshot(2, RuleLoader.Role.COORDINATOR).digest();
        var pending = book.saveRun(id, ResearchRun.start(id, 2).dispatch(revision, rules));
        var context = new Stage.Context(book, HOME, profile, pending, 1, 70, revision);
        var data = StudioSearchHistoryTest.sample();
        ((ObjectNode) data.at("/routes/0")).put("路线", "Short Note");
        var answer = new Stage.Answer(data, "survey", true, Instant.now(), Instant.now(),
                false, Meaning.COMPLETE, List.of());
        var evidence = new JournalStage().apply(context, answer, null);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps()::toString);
        var report = new StepReport(revision, "选刊完成", Meaning.COMPLETE, "选刊完成", List.of(), evidence.receipts());
        assertEquals(3, book.saveRun(id, pending.finish(pending.pending().id(), report)).step());
    }

    @Test void theRevisedAnonymousPdfAndRouteReachBothApprovalsWithoutChangingTheArticle() throws Exception {
        assumeTrue(TexCompiler.available());
        String body = "Each end of a longest path is a leaf.\n\n".repeat(120);
        book.saveArticle(id, 0, "Finite trees", body);
        selectShortNote();
        var original = new StudioSubmissionThread(HOME, profile, book, id, 1);
        var old = original.preview("核对篇幅", null);
        int before;
        try (var first = Loader.loadPDF(book.store().readPdf(id, 1))) {
            before = first.getNumberOfPages();
        }
        assertTrue(old.body().contains("本版匿名 PDF 总页数  " + before + " 页"), old::body);

        book.saveArticle(id, 1, "Finite trees", body + "# References\n"
                + "A. Example. Further notes on trees. Example Journal.\n\n".repeat(36));
        assertThrows(IOException.class, () -> original.answer(old, old.body(),
                (rules, text, stream) -> fail("Old edition sent"), ignored -> {}));
        byte[] pdf = book.store().readPdf(id, 2);
        int pages;
        try (var revised = Loader.loadPDF(pdf)) {
            pages = revised.getNumberOfPages();
        }
        assertTrue(pages > before);
        var desk = new StudioSubmissionThread(HOME, profile, book, id, 2);
        var page = new Page("https://journal.test", "Files", "stamp",
                List.of(new Field("f1", "upload", "Manuscript", List.of())));
        var prompt = desk.preview("请核对补引后的稿件。", page);
        desk.answer(prompt, prompt.body(), (rules, text, stream) -> {
            assertEquals(prompt.body(), text);
            assertTrue(rules.contains("建议和硬性上限") && rules.contains("不得擅自删改"));
            return """
                    {"reply":"请先核对篇幅。","action":{"field":"f1","value":"main.pdf"}}""";
        }, ignored -> {});
        assertNotNull(desk.plan());
        for (String preview : List.of(prompt.body(), desk.confirm(desk.plan()))) {
            assertTrue(preview.contains("预选期刊  Example 1"), preview);
            assertTrue(preview.contains("预选栏目或路线  Short Note"));
            assertTrue(preview.contains("本版匿名 PDF 总页数  " + pages + " 页"));
            assertTrue(preview.contains("实际版式"));
            assertFalse(preview.contains("Article"));
            assertFalse(preview.contains("synthetic.invalid"));
        }
        assertArrayEquals(pdf, book.store().readPdf(id, 2));
        assertEquals(2, book.store().open(id).versions().size());
        assertEquals(0, new SubmissionLedger(profile).statistics().submissions());
    }

    @Test void anUncompiledPreviewHasNoPageClaimAndChangingTheRouteInvalidatesConsent() throws Exception {
        book.saveDraft(id, "Trees", "A longest path.");
        selectShortNote();
        var desk = new StudioSubmissionThread(HOME, profile, book, id, 1);
        var old = desk.preview("帮我核对。", null);
        assertTrue(old.files().contains("main.pdf"));
        assertTrue(old.body().contains("本版匿名 PDF 总页数  未核实"));
        assertTrue(old.body().contains("预选栏目或路线  Short Note"));
        var manual = VenueDesk.template(book, id, 1, HOME, profile).replace("首投=自动", "首投=Example 3 | regular");
        assertTrue(VenueDesk.save(book, id, 1, HOME, profile, manual).contains("玩家指定"));
        assertThrows(IOException.class, () -> desk.answer(old, old.body(),
                (rules, text, stream) -> fail("Obsolete choice sent"), ignored -> {}));
        String switched = desk.preview("按新栏目核对。", null).body();
        assertTrue(switched.contains("预选期刊  Example 3\n预选栏目或路线  regular"), switched);
        assertFalse(switched.contains("Short Note"));
        String form = StudioSubmissions.template(profile, id).replace("\n事件=", "\n事件=计划")
                .replace("\n期刊=", "\n期刊=Other Journal").replace("\n版本=", "\n版本=1")
                .replace("稿型=Article", "稿型=Letter");
        assertTrue(StudioSubmissions.record(profile, id, form).startsWith("已在本机登记计划"));
        String preview = desk.preview("请按登记核对。", null).body();
        assertTrue(preview.contains("登记期刊  Other Journal\n登记稿型  Letter"), preview);
        assertTrue(preview.contains("预选期刊及栏目  尚未核实"), preview);
        assertFalse(preview.contains("Short Note"));
    }
}
