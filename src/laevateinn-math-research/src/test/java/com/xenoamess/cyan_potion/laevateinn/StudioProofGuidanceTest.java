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
