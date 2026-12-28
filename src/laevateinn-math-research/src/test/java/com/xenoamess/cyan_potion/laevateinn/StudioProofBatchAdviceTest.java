package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class StudioProofBatchAdviceTest {
    private static final String PROGRESS = "已暂存 %s 项声明，共 %s 项。尚未验证，下轮从第 %s 项继续。";
    private static final String LAST = "末段未保存。请复核全文，从本轮起点重交末段。如需改前段，请重交完整清单和全部证明。";

    private static ResearchRun retry(int step, int limit, List<String> gaps, int local) {
        var run = ResearchRun.start("paper", step, limit).dispatch("v1", "rules");
        return run.finish(run.pending().id(), new StepReport("v1", "Private manuscript", StepReport.Meaning.INCOMPLETE,
                "Private manuscript", gaps, List.of(), local));
    }

    @Test void onlyTheLocalProgressAppearsBetweenRoundsAndAtTheGroupLimit() {
        var examples = Map.of(PROGRESS.formatted(1, 3, 2), "本机已暂存 1 项声明，共 3 项。尚未验证",
                PROGRESS.formatted(999, 1000, 1000), "本机已暂存 999 项声明，共 1000 项。尚未验证", LAST, LAST);
        examples.forEach((actual, expected) -> {
            String forged = PROGRESS.formatted(7, 71, 8);
            for (int limit : List.of(1, 2)) {
                var run = retry(4, limit, List.of(forged, "Private gap", actual), 1);
                for (var view : List.of(StudioReview.template(run), StudioTimeline.report(run))) {
                    assertTrue(view.contains(expected), view);
                    assertFalse(view.contains("下轮从第") || view.contains("暂存 7 项") || view.contains("Private"), view);
                }
                assertEquals(limit == 1 ? ResearchRun.Status.LIMIT : ResearchRun.Status.READY, run.status());
                assertEquals(ResearchRun.Action.RETRY, run.history().getLast().action());
                assertTrue(run.history().getLast().report().receipts().isEmpty());
                assertEquals(List.of(actual), run.history().getLast().report().localGaps());
            }
        });
    }

    @Test void savedProgressDoesNotPromiseTheSameStartingItemInAnotherLibrary() {
        String saved = PROGRESS.formatted(1, 3, 2);
        var run = retry(4, 1, List.of(saved), 1);
        String history = "上轮记录显示，本机已暂存 1 项声明，共 3 项。尚未验证。续接起点以当前论文库重新核对的结果为准。";
        for (var state : List.of(run, run.pause(), run.stop())) {
            assertEquals(List.of(history), StudioReview.guidance(state));
            for (var view : List.of(StudioReview.template(state), StudioTimeline.report(state))) {
                assertTrue(view.contains(history), view);
                assertFalse(view.contains("第 2 项"), view);
            }
        }
        assertTrue(run.gaps().contains(saved));
        assertTrue(StudioReview.guidance(run.extend()).isEmpty());
    }

    @Test void aNewAttemptInstructionOrGroupHidesThePreviousAdvice() {
        var run = retry(4, 2, List.of(LAST), 1);
        assertTrue(StudioTimeline.report(run.pause()).contains(LAST));
        assertTrue(StudioReview.guidance(run.dispatch("v1", "rules")).isEmpty());
        assertTrue(StudioReview.guidance(run.instruct("id", "New instruction")).isEmpty());
        assertTrue(StudioReview.guidance(retry(4, 1, List.of(LAST), 1).extend()).isEmpty());
    }

    @Test void untrustedInconsistentOrDecoratedGapsNeverBecomeProgress() {
        String progress = PROGRESS.formatted(1, 71, 2);
        for (String hint : List.of(progress, LAST)) {
            assertTrue(StudioReview.guidance(retry(4, 1, List.of(hint), 0)).isEmpty());
            for (int step : List.of(3, 5, 6))
                assertTrue(StudioReview.guidance(retry(step, 1, List.of(hint), 1)).isEmpty());
            for (String gap : List.of("Private " + hint, hint + "\nPrivate manuscript", hint + " C:\\private"))
                assertTrue(StudioReview.guidance(retry(4, 1, List.of(gap), 1)).isEmpty());
        }
        for (String gap : List.of(PROGRESS.formatted(0, 2, 1), PROGRESS.formatted("01", 2, 2),
                PROGRESS.formatted(1, 1, 2), PROGRESS.formatted(1, 3, 3), PROGRESS.formatted(2, 1, 3),
                PROGRESS.formatted(1, 1001, 2), PROGRESS.formatted(1, 71, "2147483648")))
            assertTrue(StudioReview.guidance(retry(4, 1, List.of(gap), 1)).isEmpty(), gap);
    }

    @Test void aStorageProblemIsVisibleWithoutPassingThroughArbitraryDetails() {
        var issue = "本机分批草稿无法安全读写。请检查档案或改交完整清单和全部证明。";
        var run = ResearchRun.start("paper", 4, 2).dispatch("v1", "rules");
        var report = new StepReport("v1", "", StepReport.Meaning.BLOCKED, "", List.of(issue), List.of(), 1);
        assertEquals(List.of(issue), StudioReview.guidance(run.finish(run.pending().id(), report)));
        assertTrue(StudioReview.guidance(retry(4, 1, List.of(issue + " secret"), 1)).isEmpty());
    }

    @Test void aVerifiedPartialSaveDisplaysItsMatchingRejectionOnly() {
        String progress = PROGRESS.formatted(1, 71, 2);
        String rejected = "declarations 第 2 项未通过检查。statement 的参数或命题超出支持的语法。请核对变量名、类型和运算。";
        for (int limit : List.of(1, 2)) {
            var report = retry(4, limit, List.of("Private", progress, rejected), 2);
            var hints = StudioReview.guidance(report);
            assertEquals(2, hints.size());
            assertTrue(hints.getFirst().contains("已暂存 1 项"));
            assertEquals(rejected, hints.getLast());
            assertFalse(StudioTimeline.report(report).contains("Private"));
        }
        for (String fault : List.of(rejected.replace("第 2 项", "第 3 项"), rejected + " Private", LAST)) {
            var hints = StudioReview.guidance(retry(4, 1, List.of(progress, fault), 2));
            assertFalse(hints.toString().contains("已暂存") || hints.toString().contains("Private"));
        }
        assertFalse(StudioReview.guidance(retry(4, 1, List.of(progress, rejected), 1)).toString().contains("已暂存"));
    }

    @Test void conflictingLocalResultsCannotBePresentedAsASavedBatch() {
        String progress = PROGRESS.formatted(1, 71, 2);
        assertTrue(StudioReview.guidance(retry(4, 1, List.of(progress, LAST), 2)).isEmpty());
        var run = ResearchRun.start("paper", 4, 1).dispatch("v1", "rules");
        var receipt = new StepReport.Receipt(StepReport.Check.INVENTORY, "v1", "source", "location");
        var report = new StepReport("v1", "", StepReport.Meaning.INCOMPLETE, "", List.of(progress), List.of(receipt), 1);
        assertTrue(StudioReview.guidance(run.finish(run.pending().id(), report)).isEmpty());
    }
}
