package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalDraft;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalDraftTest;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StudioJournalGuidanceTest {
    private static final String PRIVATE = "private manuscript https://synthetic.invalid/secret";

    private static String reportedBlock() throws IOException {
        // A blocked survey must stop before accessing the notebook or reserving a journal.
        var run = ResearchRun.start("paper", 2).dispatch("v1", "rules");
        var context = new Stage.Context(null, null, null, run, 1, 70, "v1");
        var answer = new Stage.Answer(JsonNodeFactory.instance.objectNode(), "request", true,
                Instant.EPOCH, Instant.EPOCH, false, StepReport.Meaning.BLOCKED, List.of("https://synthetic.invalid"));
        var evidence = new JournalStage().apply(context, answer, null);
        assertTrue(evidence.requiresPlayer());
        assertTrue(evidence.receipts().isEmpty());
        return evidence.gaps().getFirst();
    }

    private static ResearchRun finish(int step, int limit, StepReport.Meaning meaning, String reason, int local) {
        var run = ResearchRun.start("paper", step, limit).dispatch("v1", "rules");
        var report = new StepReport("v1", PRIVATE, meaning, PRIVATE, List.of(PRIVATE, reason), List.of(), local);
        return run.finish(run.pending().id(), report);
    }

    @Test void bothViewsExplainTheBlockedSurveyWithoutChangingTheDecision() throws IOException {
        String reason = reportedBlock();
        for (int limit : List.of(1, 2)) {
            var run = finish(2, limit, StepReport.Meaning.BLOCKED, reason, 1);
            String form = StudioReview.template(run);
            for (String view : List.of(form, StudioTimeline.report(run))) {
                for (String label : List.of("未登记首投", "作者指南", "必付费用", "AI 政策", "分区",
                        "其他期刊", "不得编造", "未核实")) assertTrue(view.contains(label), view);
                assertFalse(view.contains("private"));
                assertFalse(view.contains("synthetic.invalid"));
            }
            String decision = limit == 1 ? "续组" : "已解除";
            var next = StudioReview.apply(run, form.replaceFirst("选择=", "选择=" + decision));
            assertEquals(limit == 1 ? run.extend() : run.recover(), next);
            assertEquals(run.gaps(), next.gaps());
            assertTrue(StudioReview.guidance(next).isEmpty());
        }
    }

    @Test void aModelQuoteOrAnotherStageCannotSupplyTheLocalDiagnosis() throws IOException {
        String reason = reportedBlock();
        for (var run : List.of(finish(2, 1, StepReport.Meaning.BLOCKED, reason, 0),
                finish(2, 1, StepReport.Meaning.BLOCKED, reason + PRIVATE, 1),
                finish(2, 1, StepReport.Meaning.INCOMPLETE, reason, 1),
                finish(3, 1, StepReport.Meaning.BLOCKED, reason, 1))) {
            assertTrue(StudioReview.guidance(run).isEmpty());
        }
    }

    @Test void aRetainedSurveyKeepsTheSameGuidanceWithoutPublishingItsContents(@TempDir Path profile)
            throws IOException {
        Path home = Path.of(".");
        var book = new Notebook(home, profile, profile.resolve("collection"));
        var card = book.topics().add("Trees", "Is a path unique?");
        String id = book.start(card.id(), "stable", 1).id();
        book.saveDraft(id, "Trees", "A tree has a unique path between any two vertices.");
        String revision = Stage.revisionOf(book, id);
        var pending = book.saveRun(id, ResearchRun.start(id, 2, 1).dispatch(revision, "rules"));
        var context = new Stage.Context(book, home, profile, pending, 1, 70, revision);
        var answer = new Stage.Answer(JournalDraftTest.sample(), "request", true, Instant.EPOCH, Instant.EPOCH,
                false, StepReport.Meaning.BLOCKED, List.of("https://synthetic.invalid/evidence"));
        var evidence = new JournalStage().apply(context, answer, null);
        var report = new StepReport(revision, PRIVATE, answer.meaning(), PRIVATE, evidence.gaps(), evidence.receipts(), 1);
        var saved = book.saveRun(id, pending.finish(pending.pending().id(), report));
        assertEquals(pending.history().size(), JournalDraft.latestIndex(saved));
        var expected = StudioReview.guidance(finish(2, 1, answer.meaning(), reportedBlock(), 1));
        assertFalse(expected.isEmpty());
        assertEquals(expected, StudioReview.guidance(saved));
        for (String view : List.of(StudioReview.template(saved), StudioTimeline.report(saved))) {
            assertTrue(view.contains(expected.getFirst()));
            for (String hidden : List.of("记录摘要", "Example 1", "synthetic.invalid", "private"))
                assertFalse(view.contains(hidden), view);
        }
        String marked = evidence.gaps().getFirst();
        assertTrue(StudioReview.guidance(finish(2, 1, answer.meaning(), marked, 0)).isEmpty());
        assertTrue(StudioReview.guidance(finish(2, 1, answer.meaning(), marked + PRIVATE, 1)).isEmpty());
    }

    @Test void labelGuidanceAcceptsLegacyAndIndexedLocalChecksInBothViews() {
        for (String reason : List.of("期刊或路线标签需先在本机核对。", "第 1 条的期刊标签需先在本机核对。",
                "第 10 条的路线标签需先在本机核对。", "第 12 条的分区标签需先在本机核对。")) {
            var run = finish(2, 1, StepReport.Meaning.COMPLETE, reason, 1);
            assertEquals(ResearchRun.Action.RETRY, run.history().getLast().action());
            for (String view : List.of(StudioReview.template(run), StudioTimeline.report(run))) {
                for (String part : List.of(reason, "正式刊名", "简短路线名", "分区标签", "来源字段"))
                    assertTrue(view.contains(part), view);
                assertFalse(view.contains("private"));
                assertFalse(view.contains("synthetic.invalid"));
            }
            assertTrue(StudioReview.guidance(finish(2, 1, StepReport.Meaning.COMPLETE, reason, 0)).isEmpty());
            assertTrue(StudioReview.guidance(finish(3, 1, StepReport.Meaning.COMPLETE, reason, 1)).isEmpty());
        }
    }

    @Test void labelGuidanceRejectsOtherFieldsOutOfRangeNumbersAndExtraText() {
        String label = "第 1 条的期刊标签需先在本机核对。";
        for (String reason : List.of(label.replace("1", "0"), label.replace("1", "01"), label.replace("1", "13"),
                label.replace("期刊", "费用"), PRIVATE + label, label + PRIVATE, "期刊或路线标签需先在本机核对。" + PRIVATE)) {
            assertTrue(StudioReview.guidance(finish(2, 1, StepReport.Meaning.COMPLETE, reason, 1)).isEmpty());
        }
    }
}
