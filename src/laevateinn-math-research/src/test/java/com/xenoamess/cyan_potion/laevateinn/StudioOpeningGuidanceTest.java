package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StudioOpeningGuidanceTest {
    private static final String LOCATOR = "请核对开题资料的 locator 栏，须用一行实质内容填写。";

    private static ResearchRun blocked(int step, String gap, int local) {
        var run = ResearchRun.start("paper", step, 2).dispatch("v1", "rules");
        var report = new StepReport("v1", "Check", StepReport.Meaning.BLOCKED, "Check",
                List.of(gap), List.of(), local);
        return run.finish(run.pending().id(), report);
    }

    @Test void showOnlyTheLocalOpeningAdviceForTheCurrentRound() {
        String digest = "f".repeat(64);
        var run = blocked(1, LOCATOR + "\n本机已留存未核验的开题阶段稿，仍需完成初稿。记录摘要 " + digest, 1);
        for (var text : List.of(StudioReview.template(run), StudioTimeline.report(run))) {
            assertTrue(text.contains("前作定位不完整"), text);
            assertFalse(text.contains(digest));
        }
        for (var other : List.of(blocked(1, LOCATOR, 0), blocked(1, LOCATOR + " private", 1),
                blocked(2, LOCATOR, 1), run.recover())) {
            assertTrue(StudioReview.guidance(other).isEmpty());
        }
    }

    @Test void heldReplyTakesPrecedenceOverAnyDraftDiagnosis() {
        assertTrue(StudioReview.guidance(blocked(1, StudioReview.HELD_REPLY, 1))
                .stream().anyMatch(line -> line.contains("不会自动重发")));
    }
}
