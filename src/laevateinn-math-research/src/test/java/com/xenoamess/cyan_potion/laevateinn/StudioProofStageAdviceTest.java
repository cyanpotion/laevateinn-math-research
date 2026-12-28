package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StudioProofStageAdviceTest {
    private static final String AUDIT = "本机 Lean 核验未完成（audit）。请核对工具链和本版证明。";
    private static final String PROGRESS = "本版清单含 4 项声明。原生核验尝试 3 条命令，正常退出 2 条。";
    private static final String OLD_PROGRESS = "本版已核定 4 项声明。原生核验尝试 3 条命令，正常退出 2 条。";

    private static ResearchRun blocked(int step, List<String> gaps, int local) {
        var run = ResearchRun.start("paper", step).dispatch("v1", "rules");
        return run.finish(run.pending().id(), new StepReport("v1", "Review", StepReport.Meaning.BLOCKED,
                "Review", gaps, List.of(), local));
    }

    @Test void bothViewsExplainTheRecordedStageAndKeepTheOriginalLocalEvidence() {
        String failure = "最后一条退出码 -1。";
        for (int step : List.of(4, 5, 6)) {
            for (String progress : List.of(PROGRESS, OLD_PROGRESS)) {
                var gaps = List.of(AUDIT, progress + failure);
                var run = blocked(step, gaps, 2);
                for (String view : List.of(StudioReview.template(run), StudioTimeline.report(run))) {
                    assertTrue(view.contains("公理审计"), view);
                    assertTrue(view.contains(PROGRESS + failure), view);
                    assertFalse(view.contains(OLD_PROGRESS) || view.contains("audit"), view);
                }
                assertEquals(gaps, run.history().getLast().report().localGaps());
                assertTrue(StudioReview.guidance(blocked(step, gaps, 0)).isEmpty());
            }
        }
    }

    @Test void onlyExactAndConsistentLocalCountsCanReachThePlayer() {
        for (var detail : List.of("最后一条超时。", "最后一条未取得退出码。", "最后一条退出码 2。", "最后一条退出码 -2147483648。")) {
            var hint = StudioReview.guidance(blocked(4, List.of(PROGRESS + detail), 1));
            assertTrue(hint.getFirst().contains(detail));
        }
        for (int count : List.of(0, 9)) {
            String all = "本版已核定 1 项声明。原生核验尝试 " + count + " 条命令，正常退出 " + count + " 条。";
            assertTrue(StudioReview.guidance(blocked(4, List.of(all), 1)).getFirst().contains("不代表证明通过"));
        }
        String large = PROGRESS.replace("4 项", "10001 项") + "最后一条超时。";
        assertTrue(StudioReview.guidance(blocked(4, List.of(large), 1)).getFirst().contains(large));
        for (var invalid : List.of(PROGRESS, PROGRESS + "最后一条退出码 2147483648。", PROGRESS + "最后一条退出码 0。",
                PROGRESS + "最后一条超时。\nPrivate manuscript", PROGRESS + "最后一条超时。 C:\\private",
                OLD_PROGRESS + "最后一条超时。\nPrivate manuscript", PROGRESS.replace("2 条", "4 条"),
                large.replace("10001", "2147483648"))) {
            assertTrue(StudioReview.guidance(blocked(4, List.of(invalid), 1)).isEmpty());
        }
    }
}
