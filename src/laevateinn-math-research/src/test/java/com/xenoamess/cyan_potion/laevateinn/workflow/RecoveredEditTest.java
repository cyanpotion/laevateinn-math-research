package com.xenoamess.cyan_potion.laevateinn.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RecoveredEditTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static ResearchRun reload(ResearchRun run) throws Exception {
        var restored = JSON.readValue(JSON.writeValueAsBytes(run), ResearchRun.class);
        assertEquals(run, restored);
        return restored;
    }

    private static StepReport proof(String revision) {
        String text = "本版全文所有数学结论均已完成形式化证明。";
        var checks = StepReport.required(4).stream()
                .map(check -> new StepReport.Receipt(check, revision, "local", check.name())).toList();
        return new StepReport(revision, text, StepReport.Meaning.COMPLETE, text, List.of(), checks)
                .withOpinion(4, UUID.randomUUID(), "a".repeat(64));
    }

    private static ResearchRun pass(ResearchRun ready, String revision) {
        assertEquals(4, ready.step());
        var sent = ready.dispatch(revision, "proof-rules");
        return sent.finish(sent.pending().id(), proof(revision));
    }

    private static ResearchRun retry(ResearchRun ready) {
        var sent = ready.dispatch("v1", "rules");
        return sent.finish(sent.pending().id(), StepReport.unverified("v1", "待核对。"));
    }

    private static ResearchRun editing(ResearchRun review, int step) {
        assertEquals(5, review.step());
        if (step == 5) return review;
        for (int i = review.used(); i < review.groupLimit(); i++) review = retry(review);
        return review.skip();
    }

    private static void assertReturned(ResearchRun original, ResearchRun current, String revision) {
        assertEquals(Status.READY, current.status());
        assertEquals(original.step(), current.step());
        assertEquals(original.group(), current.group());
        assertEquals(original.used(), current.used());
        assertEquals(original.groupLimit(), current.groupLimit());
        assertEquals(original.skipped(), current.skipped());
        assertNull(current.pending());
        assertEquals(original.used() + 1, current.dispatch(revision, "rules").pending().number());
    }

    @ParameterizedTest @ValueSource(ints = {5, 6})
    void changedFileAfterQuarantineRoutesOnceWithoutSpendingARequest(int step) throws Exception {
        var sent = ResearchRun.start("paper", 4, 3).dispatch("draft", "proof-rules");
        var review = sent.finish(sent.pending().id(), "v1", proof("v1"));
        var pending = editing(review, step).dispatch("v1", "rules", ResearchRun.CallIds.random());
        var ready = reload(pending.instruct("edit", "请核对改动后的边界条件。")
                .finish(pending.pending().id(), "v2", StepReport.unverified("v2", "已保存改动。")));
        assertEquals(Action.QUARANTINE, ready.history().getLast().action());
        assertSame(ready, ready.reproveIfChanged("v1"));

        var back = reload(ready.reproveIfChanged("v2"));
        assertEquals(Status.READY, back.status());
        assertEquals(4, back.step());
        assertEquals(1, back.used());
        assertEquals(ready.total(), back.total());
        assertNull(back.pending());
        assertEquals(ready.instructions(), back.instructions());
        assertEquals(ready.history(), back.history().subList(0, back.history().size() - 1));
        var event = back.history().getLast();
        assertEquals(Action.REPROVE, event.action());
        assertEquals(step, event.step());
        assertEquals(ready.group(), event.group());
        assertEquals("v2", event.proofRevision());
        assertEquals(List.of(ResearchRun.REVISION_PROOF_GAP), event.gaps());
        assertEquals(event.gaps(), back.gaps());
        assertNull(event.nextLimit());
        assertNull(event.attempt());
        assertNull(event.report());
        assertNull(event.instruction());
        assertNull(event.instructionReceipt());
        assertSame(back, back.reproveIfChanged("v2"));

        var checking = reload(back.dispatch("v2", "proof-rules"));
        assertEquals(step, checking.proofRevisionStep());
        assertEquals(0, back.dispatch("different", "proof-rules").proofRevisionStep());
        assertEquals(1, checking.pending().instructionCount());
        var passed = reload(checking.finish(checking.pending().id(), proof("v2")));
        assertReturned(ready, passed, "v2");
        assertEquals(ready.total() + 1, passed.total());
        assertSame(passed, passed.reproveIfChanged("v2"));
        assertEquals(4, passed.reproveIfChanged("v1").step());
    }

    @ParameterizedTest @ValueSource(ints = {5, 6})
    void proofAndEditingKeepTheirOwnExtendedGroupsAcrossReopen(int step, @TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var card = book.topics().add("Paths", "How many paths?");
        var id = book.start(card.id(), "stable", 1).id();
        var run = book.run(id).orElseThrow();
        while (run.step() < 4) run = retry(run).skip();
        var review = pass(run, "v1");
        var editingLimit = retry(editing(review, step));
        var ready = retry(editingLimit.extend(3));
        book.saveRun(id, ready);

        var spent = book.saveRun(id, ready.reproveIfChanged("v2"));
        assertEquals(4, spent.step());
        assertEquals(Status.LIMIT, spent.status());
        assertEquals(1, spent.used());
        assertEquals(ready.total(), spent.total());
        assertThrows(IllegalStateException.class, () -> spent.dispatch("v2", "proof-rules"));
        var reopened = new Notebook(home, profile);
        assertEquals(spent, reopened.run(id).orElseThrow());
        var pending = reopened.saveRun(id, spent.extend(2).dispatch("v2", "proof-rules"));
        assertEquals(2, pending.group());
        assertEquals(2, pending.groupLimit());
        assertEquals(1, pending.pending().number());
        var late = reopened.saveRun(id, pending.pause().finish(pending.pending().id(), proof("v2")));
        assertEquals(Status.PAUSED, late.status());

        var resumed = new Notebook(home, profile);
        var returned = resumed.saveRun(id, resumed.run(id).orElseThrow().resume());
        assertReturned(ready, returned, "v2");
        assertEquals(2, returned.group());
        assertEquals(3, returned.groupLimit());
        assertEquals(1, returned.used());
        assertEquals(ready.total() + 1, returned.total());
        var next = resumed.saveRun(id, returned.reproveIfChanged("v3"));
        assertEquals(4, next.step());
        assertEquals(2, next.group());
        assertEquals(2, next.groupLimit());
        assertEquals(1, next.used());
        assertReturned(ready, resumed.saveRun(id, pass(next, "v3")), "v3");
    }

    @ParameterizedTest @ValueSource(ints = {5, 6})
    void anInterruptedRoundCostsOneSlotAndARefusedReservationCostsNone(int step) throws Exception {
        var fresh = editing(pass(ResearchRun.start("paper", 4, 3), "v1"), step);
        var accepted = fresh.dispatch("v1", "rules", ResearchRun.CallIds.random());
        var spent = accepted.interrupted(accepted.pending().id(), "中断").recover();
        assertEquals(1, spent.used());
        for (var start : List.of(fresh, spent)) {
            var refused = start.dispatch("v1", "rules", ResearchRun.CallIds.random());
            var ready = refused.reject(refused.pending().id(), "未受理").recover();
            var proof = reload(ready.reproveIfChanged("v2"));
            assertEquals(start.total(), proof.total());
            var returned = reload(pass(proof, "v2"));
            assertReturned(start, returned, "v2");
            assertEquals(start.total() + 1, returned.total());
            var next = returned.dispatch("v2", "rules", ResearchRun.CallIds.random());
            assertTrue((step == 5 ? next.interruptedReview() : next.interruptedBlindReview()).isEmpty());
        }
    }

    @Test void anInstructionDuringTheNewProofQuarantinesItsAnswerAndKeepsTheReturnPoint() throws Exception {
        var ready = retry(pass(ResearchRun.start("paper", 4), "v1"));
        var pending = ready.reproveIfChanged("v2").dispatch("v2", "proof-rules");
        var changed = pending.instruct("note", "请核对零值情况。");
        var again = reload(changed.finish(pending.pending().id(), proof("v2")));
        assertEquals(Action.QUARANTINE, again.history().getLast().action());
        assertEquals(4, again.step());
        assertSame(again, again.reproveIfChanged("v2"));
        var returned = reload(pass(again, "v2"));
        assertReturned(ready, returned, "v2");
        assertEquals(changed.instructions(), returned.instructions());
        assertEquals(ready.total() + 2, returned.total());
        assertTrue(returned.unlimited());
    }

    @ParameterizedTest @ValueSource(ints = {5, 6})
    void onlyReadyEditingWithAnEarlierProofCanMove(int step) throws Exception {
        var proof = ResearchRun.start("paper", 4, 1);
        var skipped = editing(LegacySkip.skip(retry(proof)), step);
        var ready = editing(pass(proof, "v1"), step);
        var pending = ready.dispatch("v1", "rules");
        for (var run : List.of(proof, skipped, ResearchRun.start("import", step), ready.pause(), ready.stop(),
                pending, pending.uncertain(pending.pending().id()), pending.reject(pending.pending().id(), "暂不可用"),
                retry(ready))) {
            var restored = reload(run);
            assertSame(restored, restored.reproveIfChanged("v2"));
        }
    }
}
