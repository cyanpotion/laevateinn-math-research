package com.xenoamess.cyan_potion.laevateinn.workflow;

import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class OptimizationConflictTest {
    private static final String DONE = "本轮主线复核已完成。";
    private static final String DENIAL = "不构成本题尚未处理的数学缺口";
    private static final Receipt REVISIONS = receipt(Check.REVISIONS);
    private static final Receipt BUILD = receipt(Check.BUILD);
    private static final Receipt EXHAUSTED = receipt(Check.EXHAUSTED);
    private static final Receipt TARGET = receipt(Check.TARGET);

    private static Receipt receipt(Check check) {
        return new Receipt(check, "v3", "local", check.name());
    }

    private static StepReport complete(String reply, Receipt... receipts) {
        return new StepReport("v3", reply, StepReport.Meaning.COMPLETE, DONE, List.of(), List.of(receipts));
    }

    private static ResearchRun settle(StepReport report) {
        var pending = ResearchRun.start("example", 3).dispatch("v3", "rules");
        return pending.finish(pending.pending().id(), report);
    }

    @Test void aClosedMainArgumentMayAcknowledgeEditorialRiskAndAnUnmetTarget() {
        var report = complete("学术增量有限是编辑选择风险，" + DENIAL + "。录用估计未知，未达到70%目标。\n" + DONE,
                REVISIONS, BUILD, EXHAUSTED);
        assertTrue(report.positiveConclusion(3));
        assertTrue(report.gaps(3).isEmpty());
        assertEquals(4, settle(report).step());
    }

    @Test void aCompleteDenialMayStartOrEndTheReplyOrStandBetweenClauses() {
        for (String text : List.of(
                DENIAL + "。" + DONE,
                DONE + "不构成尚未解决的问题",
                DONE + "不构成本稿尚未修复的证明漏洞；保留编辑风险。",
                DONE + "不构成本篇尚未完成的事项，已核实。",
                DONE + "核对完毕；不构成本轮尚未解决的实质性问题。",
                DONE + "不构成本文尚未处理的缺口，不构成当前尚未修复的漏洞。",
                DONE + "不构成主线尚未解决的数学问题。")) {
            assertTrue(complete(text, REVISIONS, BUILD, EXHAUSTED).gaps(3).isEmpty(), text);
        }
    }

    @Test void partialDenialsAndRealOutstandingWorkStillVetoTheWholeRound() {
        for (String text : List.of(
                "本题尚未处理的数学缺口。",
                "并非" + DENIAL + "。",
                DENIAL + "这一说法不成立。",
                "不能认定" + DENIAL + "。",
                "主证明尚未完成，" + DENIAL + "。",
                DENIAL + "，但仍需补证。",
                DENIAL + "；尚未处理的数学缺口还有一处。",
                "如果补齐即可结束。" + DENIAL + "。",
                "本稿尚未达到70%目标。" + DENIAL + "。还有证明问题。")) {
            var report = complete(DONE + text, REVISIONS, BUILD, EXHAUSTED);
            assertFalse(report.positiveConclusion(3), text);
            assertEquals(ResearchRun.Action.RETRY, settle(report).history().getLast().action(), text);
        }
    }

    @Test void onlyStepThreeWithOneCurrentExhaustionReceiptMayUseTheException() {
        var text = DONE + DENIAL + "。";
        var closed = complete(text, REVISIONS, BUILD, EXHAUSTED);
        for (int step : List.of(0, 1, 2, 4, 5, 6, 7)) {
            assertFalse(closed.positiveConclusion(step), "step " + step);
        }
        var old = new Receipt(Check.EXHAUSTED, "v2", "local", "previous");
        for (var report : List.of(complete(text, REVISIONS, BUILD),
                complete(text, REVISIONS, BUILD, old),
                complete(text, REVISIONS, BUILD, old, EXHAUSTED),
                complete(text, REVISIONS, BUILD, EXHAUSTED, EXHAUSTED),
                complete(text, REVISIONS, BUILD, TARGET))) {
            assertFalse(report.positiveConclusion(3));
            assertFalse(report.gaps(3).isEmpty());
        }
    }

    @Test void aDenialNeverSubstitutesForEvidenceOrClearsAnExplicitGap() {
        var text = DONE + DENIAL + "。";
        for (var report : List.of(complete(text, REVISIONS, EXHAUSTED),
                complete(text, BUILD, EXHAUSTED),
                new StepReport("v3", text, StepReport.Meaning.COMPLETE, DONE,
                        List.of("缺少边界证明"), List.of(REVISIONS, BUILD, EXHAUSTED)))) {
            assertFalse(report.gaps(3).isEmpty());
            assertEquals(3, settle(report).step());
        }
        assertTrue(complete(DONE, REVISIONS, BUILD, TARGET).gaps(3).isEmpty());
        assertFalse(complete(DONE + "本稿尚未达到70%目标。", REVISIONS, BUILD, TARGET).gaps(3).isEmpty());
        assertFalse(complete(DONE, REVISIONS, BUILD, TARGET, EXHAUSTED).gaps(3).isEmpty());
    }
}
