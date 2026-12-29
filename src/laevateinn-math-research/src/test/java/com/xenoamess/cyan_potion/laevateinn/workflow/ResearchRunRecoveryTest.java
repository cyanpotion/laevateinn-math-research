package com.xenoamess.cyan_potion.laevateinn.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.TransportIssue;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ResearchRunRecoveryTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void transportReasonBelongsOnlyToTheReservedRequestEvenAcrossPlayerControls() throws Exception {
        var calls = ResearchRun.CallIds.random();
        var sent = ResearchRun.start("tree", 6, 2).dispatch("v1", "rules", calls);
        var attempt = sent.pending();
        var receipt = new ResearchRun.InstructionReceipt(calls.coordinator(), false, List.of());
        assertSame(sent, sent.uncertain("other", TransportIssue.TIMEOUT));
        assertEquals(sent.uncertain(attempt.id()), sent.uncertain(attempt.id(), null));
        for (var issue : TransportIssue.values()) {
            var waiting = sent.uncertain(attempt.id(), issue).withInstructionReceipt(attempt, receipt);
            assertEquals(2, waiting.history().size());
            var event = waiting.history().getLast();
            assertEquals(Action.UNKNOWN, event.action());
            assertEquals(issue, event.transportIssue());
            assertEquals(receipt, event.instructionReceipt());
            assertEquals(sent.gaps(), event.gaps());
            assertSame(waiting, waiting.uncertain(attempt.id(), TransportIssue.LOCAL_IO));
            var held = waiting.pause().instruct("note", "补查引文").stop();
            var restored = mapper.readValue(mapper.writeValueAsBytes(held), ResearchRun.class);
            assertEquals(issue, restored.pendingIssue());
            assertEquals(issue, restored.resume().pendingIssue());
            assertEquals(attempt, restored.pending());
            assertEquals(sent.used(), restored.used());
            assertEquals(sent.gaps(), restored.gaps());
            var settled = restored.resume().finish(attempt.id(), StepReport.unverified("v1", "待复核"));
            assertEquals(Action.QUARANTINE, settled.history().getLast().action());
            assertNull(settled.pendingIssue());
            var next = settled.dispatch("v1", "rules", ResearchRun.CallIds.random());
            assertNull(next.recover().pendingIssue());
        }
    }

    @Test void forgedTransportReasonsFailEvenAfterTheAffectedReservationWasReleased() {
        var first = ResearchRun.start("tree", 5, 1).dispatch("v1", "rules");
        var waiting = first.uncertain(first.pending().id(), TransportIssue.CONNECTION);
        var retry = waiting.reject(first.pending().id(), "未受理").recover().dispatch("v1", "rules");
        assertEquals(first.pending().number(), retry.pending().number());
        assertNull(retry.pendingIssue());
        ObjectNode wrongAction = mapper.valueToTree(retry);
        ((ObjectNode) wrongAction.at("/history/2")).put("transportIssue", "TIMEOUT");
        assertThrows(IOException.class, () -> mapper.treeToValue(wrongAction, ResearchRun.class));
        ObjectNode wrongRequest = mapper.valueToTree(retry);
        ((ObjectNode) wrongRequest.at("/history/1")).set("attempt", wrongRequest.get("pending"));
        assertThrows(IOException.class, () -> mapper.treeToValue(wrongRequest, ResearchRun.class));
    }

    @Test void restoredReservationMustMatchItsOwnDispatchWhileThePlayerIsPaused() throws Exception {
        var first = ResearchRun.start("tree", 6).dispatch("v1", "rules");
        var retry = first.reject(first.pending().id(), "未受理").recover().dispatch("v1", "rules");
        var pending = retry.uncertain(retry.pending().id()).pause().instruct("note", "补查引文");
        var restored = mapper.readValue(mapper.writeValueAsBytes(pending), ResearchRun.class).resume();
        var reply = StepReport.unverified("v1", "待复核");
        assertSame(restored, restored.finish(first.pending().id(), reply));
        var settled = restored.finish(retry.pending().id(), reply);
        assertEquals(Action.QUARANTINE, settled.history().getLast().action());

        // The paper, group, slot and revision are identical. A stale ID could credit the wrong response.
        ObjectNode stale = mapper.valueToTree(pending);
        stale.set("pending", mapper.valueToTree(first.pending()));
        assertThrows(IOException.class, () -> mapper.treeToValue(stale, ResearchRun.class));
    }

    @Test void unfinishedDispatchCannotBeRestoredAsReadyOrWithDifferentInstructions() {
        var sent = ResearchRun.start("tree", 6).dispatch("v1", "rules");
        ObjectNode detached = mapper.valueToTree(sent);
        detached.putNull("pending").put("phase", "READY");
        assertThrows(IOException.class, () -> mapper.treeToValue(detached, ResearchRun.class));

        ObjectNode replaced = mapper.valueToTree(sent);
        ((ObjectNode) replaced.get("pending")).put("instructionCount", 1);
        assertThrows(IOException.class, () -> mapper.treeToValue(replaced, ResearchRun.class));
    }
}
