package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class JournalRetryContextTest {
    private final JournalStage stage = new JournalStage();
    private final ResearchRun pending = ResearchRun.start("paper", 2).dispatch("v1", "rules");

    private static Stage.Context context(ResearchRun run) {
        return new Stage.Context(null, null, null, run, 1, 70, run.pending().revision());
    }

    private ResearchRun retry(String gap, int local) {
        var report = new StepReport("v1", "未核实。", StepReport.Meaning.INCOMPLETE, "未核实",
                List.of(gap), List.of(), local);
        return pending.finish(pending.pending().id(), report);
    }

    @Test void reportTheRejectedColumnWithoutTheSourceOrUnadoptedDraft() throws Exception {
        checkRetryPrompt("https://synthetic.invalid/private", "2025-09-01",
                "第一栏请填公开的 HTTPS 或 HTTP 网页地址，去掉登录信息、私人路径和敏感参数。");
        checkRetryPrompt("https://synthetic.invalid/evidence", "bad date", "第三栏核查日请按 YYYY-MM-DD 填写真实日期。");
    }

    private void checkRetryPrompt(String address, String checked, String hint) throws Exception {
        var data = JournalStageTest.sample();
        ((ObjectNode) data.at("/routes/1")).put("费用来源",
                address + " | private finding | " + checked + " | 2025-10-01");
        var answer = new Stage.Answer(data, "survey", true, Instant.EPOCH, Instant.EPOCH, false,
                StepReport.Meaning.INCOMPLETE);
        var failed = stage.apply(context(pending), answer, null);
        assertTrue(failed.receipts().isEmpty());
        var retry = retry(failed.gaps().getFirst(), 1);
        var next = context(retry.dispatch("v1", "rules"));
        String contract = stage.format(next, false);
        assertTrue(contract.contains("第 2 条的费用来源未通过字段检查。" + hint));
        for (String hidden : List.of("synthetic.invalid", "private", "Example 2", checked, "2025-10-01"))
            assertFalse(contract.contains(hidden));
        String forged = failed.gaps().getFirst() + "private";
        assertEquals(stage.format(false), stage.format(context(retry(forged, 1).dispatch("v1", "rules")), false));
        assertEquals(stage.format(true), stage.format(next, true));
        assertEquals(stage.format(false), stage.format(context(retry.dispatch("v2", "rules")), false));
        assertEquals(stage.format(false), stage.format(context(retry.dispatch("v1", "other")), false));
        assertEquals(stage.format(false),
                stage.format(context(retry.instruct("edit", "换候选。").dispatch("v1", "rules")), false));
    }

    @Test void aCompleteSurveyCanCarryOnlyAnExactLocalFieldWarning() throws Exception {
        String warning = "第 1 条的期刊含身份或联系信息。";
        for (String gap : List.of(warning, warning + "private")) {
            var report = new StepReport("v1", "选刊完成。", StepReport.Meaning.COMPLETE, "选刊完成",
                    List.of(gap), List.of(), 1);
            var run = pending.finish(pending.pending().id(), report).dispatch("v1", "rules");
            String contract = stage.format(context(run), false);
            assertEquals(gap.equals(warning), contract.contains(warning));
            assertFalse(contract.contains("private"));
        }
    }

    @Test void modelGapsAndAppendedFreeTextCannotEnterTheContract() throws Exception {
        String warning = "第 3 条的理由含私人路径。";
        String gap = "自由文本不得外发\n选刊草案未通过字段或隐私检查，未保存。" + warning;
        var genuine = stage.format(context(retry(gap, 1).dispatch("v1", "rules")), false);
        assertTrue(genuine.contains(warning));
        assertFalse(genuine.contains("自由文本"));
        assertEquals(stage.format(false), stage.format(context(retry(gap, 0).dispatch("v1", "rules")), false));
        assertEquals(stage.format(false),
                stage.format(context(retry(gap + "private", 1).dispatch("v1", "rules")), false));
    }

    @Test void aChangedReservationOrUnapprovedRouteCallsForFreshEvidenceOnlyOnTheSameRevision() {
        for (String reason : List.of("第 2 条的可预留未获确认，请重新审阅该路线的条款与费用证据。",
                "登记期间名额、费用或路线发生变化。请重新核对本版候选。未自动改投其他期刊。")) {
            for (String gap : List.of(reason, reason + "private")) {
                var report = new StepReport("v1", "选刊完成。", StepReport.Meaning.COMPLETE, "选刊完成",
                        List.of(gap), List.of(), 1);
                var retry = pending.finish(pending.pending().id(), report);
                var prompt = stage.format(context(retry.dispatch("v1", "rules")), false);
                assertEquals(gap.equals(reason), prompt.contains("不能沿用上轮的预留结论"));
                assertFalse(prompt.contains("private"));
                assertEquals(stage.format(false), stage.format(context(retry.dispatch("v2", "rules")), false));
            }
        }
    }
}
