package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StudioStepChecklistCollisionTest {
    private static final String PRIVATE = "private-title · author@example.invalid · 选择=跳过";
    private static final Receipt OVERLAP = new Receipt(Check.OVERLAP, "v1", "private-session", "/private/path");

    private static ResearchRun settle(ResearchRun run, StepReport report) {
        var pending = run.dispatch("v1", "private-rules");
        return pending.finish(pending.pending().id(), report);
    }

    private static ResearchRun collision(ResearchRun run) {
        return settle(run, new StepReport("v1", PRIVATE, StepReport.Meaning.COLLISION, PRIVATE,
                List.of(), List.of(OVERLAP)));
    }

    private static String checklist(ResearchRun run) {
        String text = StudioStepChecklist.report(run);
        for (String hidden : List.of("private", "author@", "选择=跳过", "身份卡", "署名"))
            assertFalse(text.contains(hidden), text);
        return text;
    }

    @Test void aConfirmedQuoteIsEvidenceAndNeverAnOutstandingTask() {
        var waiting = collision(ResearchRun.start("private-id", 6, 1));
        String text = checklist(waiting);
        assertTrue(text.contains("前作覆盖核心问题"));
        assertTrue(text.contains("假设、结论和覆盖范围"));
        assertTrue(text.contains("处理研究") && text.contains("选「A」") && text.contains("选「C」"));
        assertFalse(text.contains("当前待核") || text.contains("初核表"));
        String stopped = checklist(waiting.stop());
        assertTrue(stopped.contains("已停止") && stopped.contains("恢复后"));
        assertEquals(text, checklist(waiting.stop().resume()));
        String ended = checklist(waiting.abandon());
        assertTrue(ended.contains("已终止，未上架"));
        assertFalse(ended.contains("当前待核") || ended.contains("处理研究"));
    }

    @Test void aMissingDerivativeDoesNotInheritTheOriginalCoverage() {
        var fresh = collision(ResearchRun.start("private-id", 1, 1)).derive();
        assertTrue(checklist(fresh).contains(Check.DERIVATIVE.description()));
        var retry = settle(fresh, new StepReport("v1", PRIVATE, StepReport.Meaning.BLOCKED, "",
                List.of("前作覆盖核心问题", PRIVATE), List.of()));
        assertEquals(ResearchRun.Status.COLLISION, retry.phase());
        String text = checklist(retry);
        assertTrue(text.contains("缺少可核验的衍生目标"));
        assertTrue(text.contains("处理研究") && text.contains("重新查重"));
        assertFalse(text.contains("前作覆盖核心问题") || text.contains("当前待核"));
        assertFalse(checklist(retry.abandon()).contains("当前待核"));
        var stale = new Receipt(Check.OVERLAP, "old", "private-session", "/private/path");
        var unsupported = settle(fresh, new StepReport("v1", PRIVATE, StepReport.Meaning.COLLISION,
                PRIVATE, List.of("前作覆盖核心问题"), List.of(stale)));
        assertTrue(checklist(unsupported).contains("缺少可核验的衍生目标"));
        assertFalse(checklist(unsupported).contains("前作覆盖核心问题"));
        assertTrue(checklist(collision(fresh)).contains("前作覆盖核心问题"));
    }

    @Test void aClaimWithDuplicateReceiptsCannotPromptACollisionDecision() {
        var run = settle(ResearchRun.start("private-id", 1), new StepReport("v1", PRIVATE,
                StepReport.Meaning.COLLISION, PRIVATE, List.of(), List.of(OVERLAP, OVERLAP)));
        assertEquals(ResearchRun.Status.READY, run.phase());
        String text = checklist(run);
        assertTrue(text.contains("回执重复") && text.contains("当前待核"));
        assertFalse(text.contains("前作覆盖核心问题") || text.contains("处理研究"));
    }
}
