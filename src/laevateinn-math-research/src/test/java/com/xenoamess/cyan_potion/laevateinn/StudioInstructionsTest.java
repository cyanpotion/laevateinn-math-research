package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.InstructionReceipt;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioInstructionsTest {
    private static final String PRIVATE = "私人笔记和答复均称已采纳";

    @Test void onlyAcknowledgedIdsAreDeliveredAndASeparateRoundCanIncludeBoth() throws Exception {
        var request = UUID.randomUUID();
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        var original = ResearchRun.start(PRIVATE, 3).dispatch("v1", PRIVATE);
        var attempt = original.pending();
        var amended = original.instruct(first.toString(), PRIVATE).instruct(second.toString(), PRIVATE);
        var before = StudioTimeline.report(amended);
        assertTrue(before.contains("同轮送达未知"));
        assertFalse(before.contains("已送达"));
        var settled = amended.finish(attempt.id(), StepReport.unverified("v1", PRIVATE))
                .withInstructionReceipt(attempt, new InstructionReceipt(request, true, List.of(second)));
        var next = settled.dispatch("v1", PRIVATE);
        var result = next.finish(next.pending().id(), StepReport.unverified("v1", PRIVATE))
                .withInstructionReceipt(next.pending(), new InstructionReceipt(UUID.randomUUID(), true, List.of()));
        var reopened = JSON.readValue(JSON.writeValueAsBytes(result), ResearchRun.class);
        assertEquals(result, reopened);
        var text = StudioTimeline.report(reopened);
        assertTrue(text.contains("第 1 条  ·  同轮送达未知，已进入后续轮（第 3 步 1 组第 2 次）"), text);
        assertTrue(text.contains("第 2 条  ·  同轮已送达，已进入后续轮（第 3 步 1 组第 2 次）"), text);
        assertEquals(2, text.lines().filter(line -> line.contains("尚无采纳依据")).count());
        for (var hidden : List.of(PRIVATE, first.toString(), second.toString(), request.toString(), "已采纳")) {
            assertFalse(text.contains(hidden), hidden);
        }
    }

    @Test void aReservationOrBlindReceiptCannotProveCoordinatorDelivery() {
        var ready = ResearchRun.start(PRIVATE, 5).instruct("local", PRIVATE);
        var calls = ResearchRun.CallIds.random();
        var pending = ready.dispatch("v1", PRIVATE, calls);
        var attempt = pending.pending();
        assertTrue(StudioTimeline.report(ready).contains("仅本地记录"));
        assertTrue(StudioTimeline.report(pending).contains("送达未知"));
        assertTrue(StudioTimeline.report(pending.reject(attempt.id(), PRIVATE)).contains("仅本地记录"));
        var stopped = pending.interrupted(attempt.id(), PRIVATE);
        assertSame(stopped, stopped.withInstructionReceipt(attempt,
                new InstructionReceipt(calls.independent(), true, List.of())));
        String text = StudioTimeline.report(stopped);
        assertTrue(text.contains("送达未知"));
        assertFalse(text.contains("已进入后续轮") || text.contains("已送达"));
    }

    @Test void olderRepliesAndADerivativeTargetCannotAttestToEarlierInstructions() throws Exception {
        var pending = ResearchRun.start(PRIVATE, 1).instruct("old", PRIVATE).dispatch("v1", PRIVATE);
        var collision = new StepReport("v1", PRIVATE, StepReport.Meaning.COLLISION, PRIVATE, List.of(),
                List.of(new StepReport.Receipt(StepReport.Check.OVERLAP, "v1", PRIVATE, PRIVATE)));
        var legacy = pending.finish(pending.pending().id(), collision);
        assertFalse(JSON.writeValueAsString(legacy).contains("instructionReceipt"));
        var next = legacy.derive().instruct("new", PRIVATE).dispatch("v2", PRIVATE);
        var result = next.finish(next.pending().id(), StepReport.unverified("v2", PRIVATE))
                .withInstructionReceipt(next.pending(), new InstructionReceipt(UUID.randomUUID(), true, List.of()));
        String text = StudioTimeline.report(result);
        assertTrue(text.contains("第 1 条  ·  送达未知"), text);
        assertTrue(text.contains("第 2 条  ·  已进入后续轮"), text);
    }
}
