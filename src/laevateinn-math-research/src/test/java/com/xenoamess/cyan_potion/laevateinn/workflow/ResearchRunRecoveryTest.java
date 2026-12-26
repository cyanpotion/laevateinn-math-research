package com.xenoamess.cyan_potion.laevateinn.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ResearchRunRecoveryTest {
    private final ObjectMapper mapper = new ObjectMapper();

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
