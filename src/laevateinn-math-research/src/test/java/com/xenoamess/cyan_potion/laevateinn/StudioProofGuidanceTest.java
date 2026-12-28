package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StudioProofGuidanceTest {
    private static ResearchRun blocked(int step, String gap, int local) {
        var run = ResearchRun.start("paper", step, 2).dispatch("v1", "rules");
        var report = new StepReport("v1", "Check", StepReport.Meaning.BLOCKED, "Check",
                List.of(gap), List.of(), local);
        return run.finish(run.pending().id(), report);
    }

    private static void advice(String gap, String expected) {
        var run = blocked(4, gap, 1);
        for (var text : List.of(StudioReview.template(run), StudioTimeline.report(run))) {
            assertTrue(text.contains(expected), text);
        }
        for (var invalid : List.of(blocked(4, gap, 0), blocked(4, gap + " private", 1),
                blocked(3, gap, 1), run.recover())) {
            assertTrue(StudioReview.guidance(invalid).isEmpty());
        }
    }

    @Test void automaticProofAndAConflictingLocalEditHaveDifferentGuidance() {
        var ready = ResearchRun.start("paper", 4);
        for (String view : List.of(StudioReview.template(ready), StudioTimeline.report(ready))) {
            assertTrue(view.contains("自动研究") && view.contains("独立模型复核全文"), view);
            assertFalse(view.contains("启用候选") || view.contains("全文核定"), view);
        }
        String conflict = "本版结论或证明文件已有其他改动，已保留原件。请在「整理结论」核对差异。";
        advice(conflict, "已保留原件");
        var hint = StudioReview.guidance(blocked(4, conflict, 1)).getFirst();
        assertTrue(hint.contains("整理结论") && hint.contains("核对差异"));
        assertFalse(hint.contains("改为是"));
        assertTrue(StudioReview.guidance(blocked(5, conflict, 1)).isEmpty());
    }

    private static ResearchRun revision(int step, int limit, String version, int local) {
        var pending = ResearchRun.start("paper", step, limit).dispatch("v1", "rules");
        var edited = new StepReport(version, "稿件已保存。", StepReport.Meaning.INCOMPLETE, "稿件已保存。",
                List.of(ResearchRun.REVISION_PROOF_GAP), List.of(), local);
        return pending.finish(pending.pending().id(), version, edited);
    }

    @Test void revisionRoutesAppearOnlyForAnActualLocalEditAndRespectTheGroupDecision() {
        for (int step : List.of(5, 6)) {
            var capped = revision(step, 1, "v2", 1);
            String form = StudioReview.template(capped);
            assertTrue(form.contains("「续组」 先回第 4 步核验修订稿"), form);
            assertTrue(form.contains("核验后继续第 " + step + " 步"), form);
            assertFalse(form.contains("留在本步") || form.contains("全文核定"), form);
            assertTrue(StudioTimeline.report(capped).contains("独立复核意见"));
            var extended = StudioReview.apply(capped, form.replaceFirst("选择=", "选择=续组"));
            for (var proof : List.of(extended, revision(step, 2, "v2", 1), extended.pause(), extended.stop().resume())) {
                assertEquals(4, proof.step());
                for (String view : List.of(StudioReview.template(proof), StudioTimeline.report(proof))) {
                    assertTrue(view.contains("修订稿已返回第 4 步") && view.contains("独立模型复核"), view);
                    assertFalse(view.contains("启用候选") || view.contains("全文核定"), view);
                }
            }
            if (step == 5) {
                assertTrue(form.contains("「跳过」 保留审稿未核实项，先回第 4 步"), form);
                assertTrue(StudioReview.template(capped.skip()).contains("修订稿已返回第 4 步"));
            }
            for (var unchanged : List.of(revision(step, 1, "v1", 1), revision(step, 1, "v2", 0))) {
                assertTrue(StudioReview.template(unchanged).contains("「续组」 留在本步"));
                assertFalse(StudioTimeline.report(unchanged).contains("先回第 4 步"));
            }
        }
    }

    @Test void currentChecklistAndNewFindingsLeadBackToTheSupplementEntries() {
        String checklist = "请在「整理结论」逐条核对全文与本篇 Lean 声明，逐项处理补项，补齐前提、证据位置和声明名，再将「全文核定」改为是并保存。";
        advice(checklist, "补项");
        advice("发现未登记的候选结论。请在「整理结论」逐项核对补项并重新全文核定。", "补项");
        advice("本篇已有证明文件或核定记录，已保留原件。请先核对本篇 Lean 输入。" + checklist, "保留原件");
    }

    @Test void missingProofAndRejectedNativeReportGiveDifferentNextSteps() {
        advice("Solution 中有定理只写了 by，请为每条声明补齐证明策略。", "Solution.lean");
        advice("原生 Comparator 核验未通过，请核对导出内容、目标、公理清单与报告格式。", "公理");
    }

    @Test void onlyKnownNativeStagesAreRecognized() {
        String gap = "本机 Lean 核验未完成（%s）。请核对工具链和本版证明。";
        for (String stage : List.of("prepare", "leanVersion", "lakeVersion", "audit", "challenge", "solution",
                "exportChallenge", "exportSolution", "replay", "compare", "cleanup")) {
            advice(gap.formatted(stage), "形式化准备");
        }
        assertTrue(StudioReview.guidance(blocked(4, gap.formatted("audit private"), 1)).isEmpty());
    }
}
