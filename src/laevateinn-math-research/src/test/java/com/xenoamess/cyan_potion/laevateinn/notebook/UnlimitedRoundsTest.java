package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.UNLIMITED;
import static org.junit.jupiter.api.Assertions.*;

class UnlimitedRoundsTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String STATE = "research/workflow/state.json";
    @TempDir Path root;

    private Notebook open() throws IOException {
        return new Notebook(root, root.resolve("profile"));
    }

    private ResearchRun reload(ResearchRun run) throws IOException {
        open().saveRun(run.id(), run);
        var restored = open().run(run.id()).orElseThrow();
        assertEquals(run, restored);
        assertEquals(UNLIMITED, restored.limit());
        assertEquals(UNLIMITED, restored.groupLimit());
        return restored;
    }

    private static ResearchRun retry(ResearchRun run, int rounds) {
        for (int i = 0; i < rounds; i++) {
            var dispatched = run.dispatch("v1", "rules");
            run = dispatched.finish(dispatched.pending().id(), StepReport.unverified("v1", "继续核对"));
        }
        return run;
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void reviewedAndQueuedOpeningsKeepOneGroupPastTenTurnsAndThroughReconciliation(boolean queued)
            throws IOException {
        var book = open();
        var card = book.topics().add("Paths", "How many endpoints?");
        for (int invalid : new int[]{0, -2, Integer.MIN_VALUE}) {
            assertThrows(IllegalArgumentException.class, () -> book.startQueued(card, "", invalid));
            assertThrows(IllegalArgumentException.class, () -> book.startReviewed(card, "", invalid));
        }
        book.checkQueued(card);
        var paper = queued ? book.startQueued(card, "", UNLIMITED, Notebook.Harness.DIRECT)
                : book.startReviewed(card, "", UNLIMITED, Notebook.Harness.DIRECT);
        var id = paper.id();
        var run = reload(retry(book.run(id).orElseThrow(), 11));
        assertEquals(1, run.group());
        assertEquals(11, run.used());
        assertEquals(ResearchRun.Status.READY, run.status());
        var held = reload(run.dispatch("v1", "rules").pause());
        assertEquals(12, held.pending().number());
        var unknown = reload(held.recover().resume());
        assertEquals(ResearchRun.Status.UNKNOWN, unknown.status());
        var refused = unknown.reject(unknown.pending().id(), "未受理");
        var next = reload(refused.recover().dispatch("v1", "rules"));
        assertEquals(12, next.pending().number());
        assertNotEquals(held.pending().id(), next.pending().id());
        var stopped = reload(next.interrupted(next.pending().id(), "已受理后中断").stop());
        assertEquals(12, stopped.used());
        var reopened = open();
        assertEquals(paper, reopened.start(card.id(), "", 2));
        assertEquals(Notebook.Harness.DIRECT, reopened.harness(id).orElseThrow());
        assertEquals(stopped, reopened.run(id).orElseThrow());
        assertThrows(IOException.class, () -> reopened.startQueued(card, "", UNLIMITED));
        assertEquals(13, reload(stopped.resume().recover().dispatch("v1", "rules")).pending().number());
    }

    @Test void unlimitedHistoryStillRejectsChangedCountersAndInventedGrants() throws IOException {
        var book = open();
        String id = book.start(book.topics().add("Leaves", "How many?").id(), "").id();
        var run = reload(retry(book.run(id).orElseThrow(), 11));
        var bytes = book.store().readCommittedEvidence(id, STATE).orElseThrow();
        var state = JSON.readTree(bytes);
        assertEquals(UNLIMITED, state.at("/run/limit").intValue());
        var raw = (ObjectNode) state.path("run");
        for (int used : new int[]{10, 12}) {
            raw.put("used", used);
            assertThrows(IOException.class, () -> Notebook.inspectCheckpoint(id, JSON.writeValueAsBytes(state)));
        }
        raw.put("used", 0).put("group", 2);
        raw.withArray("history").addObject().put("action", "EXTEND").put("step", 1).put("group", 1)
                .putNull("attempt").putNull("instruction").putNull("report").putArray("gaps");
        assertThrows(IOException.class, () -> Notebook.inspectCheckpoint(id, JSON.writeValueAsBytes(state)));
        assertEquals(run, open().run(id).orElseThrow());
    }

    private static ResearchRun passedWhilePaused(ResearchRun pending) {
        String revision = pending.pending().revision();
        String text = "本版全文所有数学结论均已完成形式化证明。";
        var receipts = StepReport.required(4).stream()
                .map(c -> new StepReport.Receipt(c, revision, "local", c.name())).toList();
        var report = new StepReport(revision, text, StepReport.Meaning.COMPLETE, text, List.of(), receipts)
                .withOpinion(4, UUID.randomUUID(), "a".repeat(64));
        return pending.pause().finish(pending.pending().id(), report);
    }

    @ParameterizedTest @ValueSource(ints = {5, 6})
    void editsRevisitProofAndResumeTheEditingCountAfterALatePass(int step) throws IOException {
        var book = open();
        String id = book.start(book.topics().add("Paths", "How many?").id(), "").id();
        // An imported checkpoint may begin at the audit. The review case has a spent proof history.
        var ready = step == 6 ? ResearchRun.start(id, 6)
                : passedWhilePaused(retry(ResearchRun.start(id, 4), 10).dispatch("v1", "rules")).resume();
        assertEquals(step, ready.step());
        var pending = retry(ready, 11).dispatch("v1", "rules");
        var edit = new StepReport("v2", "修订完成。", StepReport.Meaning.INCOMPLETE, "修订完成。",
                List.of(ResearchRun.REVISION_PROOF_GAP), List.of(), 1);
        var proof = reload(pending.finish(pending.pending().id(), "v2", edit));
        assertEquals(4, proof.step());
        assertEquals(step == 5 ? 11 : 0, proof.used());
        var request = reload(proof.dispatch("v2", "rules"));
        assertEquals(step, request.proofRevisionStep());
        var late = reload(passedWhilePaused(request));
        assertEquals(ResearchRun.Status.PAUSED, late.status());
        var back = reload(late.resume());
        assertEquals(step, back.step());
        assertEquals(12, back.used());
        assertEquals(13, back.dispatch("v2", "rules").pending().number());
    }
}
