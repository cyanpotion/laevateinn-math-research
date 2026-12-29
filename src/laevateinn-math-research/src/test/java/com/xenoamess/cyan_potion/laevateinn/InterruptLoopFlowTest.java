package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import static com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import static org.junit.jupiter.api.Assertions.*;

class InterruptLoopFlowTest {
    @TempDir Path home;

    private Notebook open() throws IOException {
        return new Notebook(home, home.resolve("profile"));
    }

    private ResearchRun start(int limit) throws IOException {
        var notebook = open();
        String card = notebook.topics().add("Trees", "How many leaves?").id();
        String id = notebook.start(card, "stable", limit).id();
        notebook.saveDraft(id, "Trees", "A tree on two vertices has two leaves.");
        return notebook.run(id).orElseThrow();
    }

    private ResearchRun reload(ResearchRun run) throws IOException {
        open().saveRun(run.id(), run);
        var restored = open().run(run.id()).orElseThrow();
        assertEquals(run, restored);
        return restored;
    }

    // Synthetic verifier receipts isolate workflow behavior. No real theorem or source is certified.
    private static StepReport answer(ResearchRun pending, String reply, String quote) {
        var checks = EnumSet.copyOf(StepReport.required(pending.step()));
        if (pending.step() == 3) checks.add(StepReport.Check.EXHAUSTED);
        String round = pending.pending().id();
        var evidence = checks.stream().map(check -> new StepReport.Receipt(check, "v1",
                "test-" + round + check, "fixture-" + round + check)).toList();
        return new StepReport("v1", reply, StepReport.Meaning.COMPLETE, quote, List.of(), evidence);
    }

    private static StepReport complete(ResearchRun pending) {
        String conclusion = switch (pending.step()) {
            case 4 -> "本版全文所有数学结论均已完成形式化证明。";
            case 6 -> "本版全篇参考文献及引用均已核验完成，无遗留问题。";
            default -> "已完成。";
        };
        return answer(pending, conclusion, conclusion);
    }

    private static ResearchRun settled(ResearchRun run) {
        var pending = run.dispatch("v1", "rules");
        return pending.finish(pending.pending().id(), complete(pending));
    }

    @Test void pausedInstructionsOutliveOldWorkerAndIncompleteProofCannotAdvance() throws IOException {
        var first = start(ResearchRun.UNLIMITED);
        var fourth = settled(settled(settled(first)));
        assertEquals(4, fourth.step());
        var request = reload(fourth.dispatch("v1", "rules"));
        String attempt = request.pending().id();
        var paused = reload(request.pause().instruct("msg", "先核对叶子的定义。"));
        var oldReply = complete(request);
        var stale = request.finish(attempt, oldReply);
        assertEquals(5, stale.step());
        assertThrows(IOException.class, () -> open().saveRun(request.id(), stale));
        var resumed = open().run(request.id()).orElseThrow();
        assertEquals(paused, resumed);
        var late = reload(resumed.recover().finish(attempt, oldReply));
        assertEquals(Status.PAUSED, late.status());
        assertEquals(Action.QUARANTINE, late.history().getLast().action());
        assertEquals(1, late.used());
        assertThrows(IllegalStateException.class, () -> late.dispatch("v1", "rules"));
        var retry = late.resume().dispatch("v1", "rules");
        assertEquals(1, retry.pending().instructionCount());
        assertSame(retry, retry.finish(attempt, oldReply));
        var incomplete = reload(retry.finish(retry.pending().id(),
                answer(retry, "部分已完成，仍需复核第二个结论。", "已完成")));
        assertEquals(4, incomplete.step());
        assertEquals(2, incomplete.used());
        assertEquals(Action.RETRY, incomplete.history().getLast().action());
        assertFalse(incomplete.gaps().isEmpty());
        var next = reload(settled(incomplete));
        assertEquals(5, next.step());
        assertEquals(0, next.used());
        assertEquals(List.of(new ResearchRun.Instruction("msg", "先核对叶子的定义。")), next.instructions());
        assertTrue(next.skipped().isEmpty());
    }

    @Test void interventionBreaksReviewPairAndTenthIncompleteAuditWaitsForANewGrant() throws IOException {
        var run = start(10);
        for (int i = 1; i < 5; i++) run = settled(run);
        var review = reload(settled(run).pause().instruct("check", "不要跳过附录。"));
        assertEquals(5, review.step());
        var firstAfterChange = reload(settled(review.resume()));
        assertEquals(5, firstAfterChange.step());
        assertEquals(2, firstAfterChange.used());
        var audit = settled(firstAfterChange);
        assertEquals(6, audit.step());
        for (int i = 1; i < audit.limit(); i++) {
            var pending = audit.dispatch("v1", "rules");
            audit = pending.finish(pending.pending().id(), StepReport.unverified("v1", "文献仍在复核。"));
        }
        var last = reload(audit.dispatch("v1", "rules").pause());
        assertEquals(10, last.pending().number());
        var result = answer(last, "初核已完成，独立盲核尚未完成。", "已完成");
        var held = reload(last.finish(last.pending().id(), result));
        assertEquals(Status.PAUSED, held.status());
        assertEquals(Status.LIMIT, held.phase());
        assertEquals(10, held.used());
        assertEquals(6, held.step());
        var limited = held.resume();
        assertThrows(IllegalStateException.class, () -> limited.dispatch("v1", "rules"));
        var continued = reload(limited.extend());
        assertEquals(2, continued.group());
        assertEquals(0, continued.used());
        assertEquals(6, continued.step());
        assertEquals(held.total(), continued.total());
        assertEquals(held.gaps(), continued.gaps());
        var finalStep = reload(settled(continued));
        assertEquals(7, finalStep.step());
        assertEquals(1, finalStep.group());
        assertEquals(0, finalStep.used());
        assertEquals(held.total() + 1, finalStep.total());
        assertTrue(finalStep.skipped().isEmpty());
        assertEquals(Notebook.Kind.NOTES, open().kind(run.id()));
    }
}
