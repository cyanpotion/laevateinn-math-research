package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;

import java.io.IOException;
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
}
