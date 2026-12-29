package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.TransportIssue;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class NotebookTransportIssueTest {
    private static final String STATE = "research/workflow/state.json";

    @ParameterizedTest
    @EnumSource(value = TransportIssue.class, names = {"PROCESS_EXIT", "CODEX_TURN_FAILED", "CODEX_INTERRUPTED"})
    void legacyUnknownAndAttributedRetryRemainDistinctInCommittedHistory(TransportIssue issue, @TempDir Path home)
            throws Exception {
        var json = new JsonMapper();
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "Count the leaves.").id(), "").id();
        var sent = book.run(id).orElseThrow().dispatch("v1", "rules");
        var legacy = book.saveRun(id, sent.uncertain(sent.pending().id()));
        var original = book.store().readCommittedEvidence(id, STATE).orElseThrow();
        assertTrue(json.readTree(original).findValues("transportIssue").isEmpty());
        var reopened = new Notebook(home, profile);
        var restored = reopened.run(id).orElseThrow();
        assertEquals(legacy, restored);
        assertNull(restored.pendingIssue());

        var retry = restored.reject(restored.pending().id(), "未受理").recover().dispatch("v1", "rules");
        var receipt = new ResearchRun.InstructionReceipt(UUID.randomUUID(), false, List.of());
        var waiting = retry.uncertain(retry.pending().id(), issue)
                .withInstructionReceipt(retry.pending(), receipt);
        reopened.saveRun(id, waiting);
        var held = reopened.saveRun(id, waiting.pause().instruct("note", "补查引文"));
        var snapshot = reopened.store().readCommittedEvidence(id, STATE).orElseThrow();
        assertTrue(Notebook.inspectCheckpoint(id, snapshot).pending());
        var tree = json.readTree(snapshot);
        assertEquals(1, tree.findValues("transportIssue").size());
        var event = (ObjectNode) tree.at("/run/history").get(waiting.history().size() - 1);
        assertEquals(issue.name(), event.required("transportIssue").textValue());
        for (var invalid : List.of(json.readTree("0"), json.readTree("\"private diagnostics\""))) {
            event.set("transportIssue", invalid);
            assertThrows(IOException.class, () -> Notebook.inspectCheckpoint(id, json.writeValueAsBytes(tree)));
        }
        var afterRestart = new Notebook(home, profile);
        var pending = afterRestart.run(id).orElseThrow();
        assertEquals(held, pending);
        assertEquals(issue, pending.pendingIssue());
        assertEquals(retry.gaps(), pending.gaps());
        assertEquals(retry.used(), pending.used());
        assertThrows(IOException.class, () -> afterRestart.saveRun(id, legacy.pause()));
        assertArrayEquals(snapshot, afterRestart.store().readCommittedEvidence(id, STATE).orElseThrow());
    }
}
