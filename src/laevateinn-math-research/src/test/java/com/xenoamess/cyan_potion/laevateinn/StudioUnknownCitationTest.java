package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StudioUnknownCitationTest {
    @TempDir Path home;

    @ParameterizedTest @EnumSource(Notebook.Harness.class)
    void earlierCitationGapsCannotSettleAnUnknownCoordinatorAfterReopening(Notebook.Harness harness) throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var card = book.topics().add("Finite paths", "How many paths pass through a vertex?");
        String id = book.startReviewed(card, "", 1, harness).id();
        String origin = "https://example.invalid/paper/";
        var body = new StringBuilder("# Introduction\nConsider paths [1,2,3,4,5].\n\n# References\n");
        for (int i = 1; i <= 5; i++) body.append("[" + i + "] Example " + i + ". " + origin + i + "\n");
        book.saveDraft(id, 0, card.title(), body.toString());
        for (int i = 1; i <= 5; i++) {
            var file = Files.write(home.resolve("paper-" + i + ".pdf"), PaperPdf.draft("Reference", "Lemma " + i));
            String form = "操作=登记\n编号=S" + i + "\n题名=Reference\n来源=" + origin + i + "\n版本=v1\n页码=1\nPDF=" + file;
            assertTrue(SourceDesk.save(book, id, 1, home, profile, form).contains("已登记"));
            assertEquals(SourceDesk.Availability.READY, SourceDesk.probe(book, id, 1, profile, origin + i));
        }
        var run = book.run(id).orElseThrow();
        while (run.step() < 6) {
            var previous = run.dispatch("edition", "rules");
            run = LegacySkip.skip(previous.interrupted(previous.pending().id(), "fixture").recover());
        }
        String revision = "v1-" + "a".repeat(64);
        var first = run.dispatch(revision, "rules", ResearchRun.CallIds.random());
        var audit = new StepReport.Receipt(StepReport.Check.COMMIT, revision, "reference-audit-git",
                "sha256:" + "b".repeat(64));
        var prior = first.finish(first.pending().id(), new StepReport(revision, "private", StepReport.Meaning.INCOMPLETE,
                "", List.of("C5 缺原文"), List.of(audit), 1));
        var calls = ResearchRun.CallIds.random();
        var sent = prior.extend().dispatch(revision, "rules", calls);
        var owner = UUID.randomUUID();
        var budget = new StudioBudget(profile);
        try (var ticket = budget.begin(owner, id, 6, false, "private-model", calls.coordinator())) {
            ticket.finish(Outcome.UNKNOWN);
        }
        book.saveRun(id, sent.uncertain(sent.pending().id()));
        var reopened = new Notebook(home, profile);
        assertEquals(harness, reopened.harness(id).orElseThrow());
        var unknown = reopened.run(id).orElseThrow();
        assertEquals(ResearchRun.Status.UNKNOWN, unknown.status());
        assertEquals(prior.gaps(), unknown.gaps());
        assertTrue(StudioReview.awaitingReceipt(unknown));
        var status = StudioReceiptStatus.read(profile, unknown);
        var sheet = StudioReview.receiptTemplate(unknown, status);
        assertTrue(sheet.contains("协调请求 受理未知") && sheet.contains("不能证明未受理"));
        var held = StudioReview.reconcile(unknown, sheet.replaceFirst("选择=", "选择=保持未知"), status);
        assertEquals(unknown, held);
        var lost = StudioReview.reconcile(unknown, sheet.replaceFirst("选择=", "选择=确认结果丢失"), status);
        assertEquals(ResearchRun.Status.BLOCKED, lost.status());
        assertEquals(1, lost.used());
        assertNull(lost.pending());
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(1, receipts.size());
        assertEquals(Outcome.UNKNOWN, receipts.getFirst().usage().outcome());
        var notice = StudioResearch.notice(unknown);
        assertTrue(notice.contains("受理未知") && notice.contains("勿重发"), notice);
        assertFalse(notice.contains("本步待核") || notice.contains("private"));
        var advice = StudioResearch.guidance(unknown, false, true);
        assertTrue(advice.contains("不能判定本轮失败") && advice.contains("研究记录 → 核对请求"), advice);
        var steps = StudioResearch.receiptGuidance(unknown);
        assertTrue(steps.contains("保持未知") && steps.contains("已受理且结果无法恢复")
                && steps.contains("确认结果丢失"));
        assertFalse(StudioResearch.notice(sent).contains("受理未知"));
        assertFalse(StudioResearch.receiptGuidance(sent).contains("确认结果丢失"));
        assertFalse(StudioResearch.guidance(unknown.pause(), false, true).contains("核对请求"));
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            assertTrue(steps.lines().allMatch(line -> canvas.width(line, 18) <= 743));
            assertTrue(advice.lines().allMatch(line -> canvas.width(line, 17) <= 594));
        } finally {
            canvas.g.dispose();
        }
    }
}
