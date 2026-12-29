package com.xenoamess.cyan_potion.laevateinn.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ResearchAutoExtensionTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static ResearchRun reload(ResearchRun run) throws Exception {
        var copy = JSON.readValue(JSON.writeValueAsBytes(run), ResearchRun.class);
        assertEquals(run, copy);
        return copy;
    }

    private static void mustWait(ResearchRun run) {
        assertFalse(run.canContinueVerification());
        assertThrows(IllegalStateException.class, run::continueVerification);
    }

    private static StepReport unfinished(String revision) {
        return new StepReport(revision, "仍有待核项。", Meaning.INCOMPLETE, "仍有待核项。",
                List.of("继续核对本版"), List.of());
    }

    private static ResearchRun retry(ResearchRun ready) {
        var sent = ready.dispatch("v1", "rules");
        return sent.finish(sent.pending().id(), unfinished("v1"));
    }

    private static ResearchRun prove(ResearchRun ready, String revision) {
        assertEquals(4, ready.step());
        var checks = StepReport.required(4).stream()
                .map(check -> new StepReport.Receipt(check, revision, "local", check.name())).toList();
        String text = "本版全文所有数学结论均已完成形式化证明。";
        var report = new StepReport(revision, text, Meaning.COMPLETE, text, List.of(), checks)
                .withOpinion(4, UUID.randomUUID(), "a".repeat(64));
        var sent = ready.dispatch(revision, "proof-rules");
        return sent.finish(sent.pending().id(), report);
    }

    private static ResearchRun editingAfterFullProofGroup(int step) {
        var review = prove(ResearchRun.start("paper", 4, 1), "v1");
        return step == 5 ? review : retry(review).skip();
    }

    private static ResearchRun edit(ResearchRun ready, String revision, int localGaps) {
        var sent = ready.dispatch("v1", "editing-rules", ResearchRun.CallIds.random());
        var result = new StepReport(revision, "已保存修订稿。", Meaning.INCOMPLETE, "已保存修订稿。",
                List.of(ResearchRun.REVISION_PROOF_GAP), List.of(), localGaps);
        return sent.finish(sent.pending().id(), revision, result);
    }

    @ParameterizedTest @ValueSource(ints = {4, 6})
    void freshRetryKeepsBindingsAndTheOneGroupOverrideExpires(int step) throws Exception {
        var first = retry(ResearchRun.start("paper", step, 2).instruct("message", "补核边界"));
        mustWait(first);
        var custom = retry(first).extend(1);
        var calls = step == 6 ? ResearchRun.CallIds.random() : null;
        var sent = custom.dispatch("v1", "rules", calls);
        var receipt = new ResearchRun.InstructionReceipt(calls == null ? UUID.randomUUID() : calls.coordinator(),
                true, List.of());
        var limit = reload(sent.finish(sent.pending().id(), unfinished("v1"))
                .withInstructionReceipt(sent.pending(), receipt));
        assertTrue(limit.canContinueVerification());
        var next = reload(limit.continueVerification());
        assertEquals(limit.extend(), next);
        assertEquals(Status.READY, next.status());
        assertEquals(step, next.step());
        assertEquals(3, next.group());
        assertEquals(1, next.groupLimit(step, 2));
        assertEquals(2, next.groupLimit());
        assertEquals(0, next.used());
        assertNull(next.pending());
        assertEquals(limit.gaps(), next.gaps());
        assertEquals(limit.total(), next.total());
        assertEquals(limit.history(), next.history().subList(0, limit.history().size()));
        assertEquals(Action.EXTEND, next.history().getLast().action());
        assertThrows(IllegalStateException.class, limit::skip);
        mustWait(next);
    }

    @ParameterizedTest @ValueSource(ints = {5, 6})
    void lastEditAndSpentProofGroupEachGetOneRecordedExtension(int step) throws Exception {
        var limit = reload(edit(editingAfterFullProofGroup(step), "v2", 1));
        assertEquals(step, limit.step());
        assertEquals(Status.LIMIT, limit.status());
        assertTrue(limit.canContinueVerification());
        var proof = reload(limit.continueVerification());
        assertEquals(limit.extend().extend(), proof);
        assertEquals(List.of(step, 4), proof.history().subList(limit.history().size(), proof.history().size())
                .stream().map(ResearchRun.Event::step).toList());
        assertEquals(Status.READY, proof.status());
        assertEquals(4, proof.step());
        assertEquals(2, proof.group());
        assertEquals(List.of(ResearchRun.REVISION_PROOF_GAP), proof.gaps());
        assertEquals(limit.total(), proof.total());
        assertEquals(limit.skipped(), proof.skipped());
        var back = reload(prove(proof, "v2"));
        assertEquals(step, back.step());
        assertEquals(2, back.group());
        assertEquals(0, back.used());
    }

    @ParameterizedTest @ValueSource(ints = {5, 6})
    void aMidGroupEditRenewsOnlyTheSpentProofGroup(int step) throws Exception {
        var ready = retry(editingAfterFullProofGroup(step)).extend(3);
        var limit = edit(ready, "v2", 1);
        assertEquals(4, limit.step());
        assertEquals(Status.LIMIT, limit.status());
        var proof = reload(limit.continueVerification());
        assertEquals(limit.extend(), proof);
        var back = reload(prove(proof, "v2"));
        assertEquals(step, back.step());
        assertEquals(2, back.group());
        assertEquals(1, back.used());
        assertEquals(3, back.groupLimit());
    }

    @Test void lastReviewEditUsesTheRemainingProofSlot() throws Exception {
        var review = prove(ResearchRun.start("paper", 4, 2), "v1");
        var limit = edit(retry(review), "v2", 1);
        var proof = reload(limit.continueVerification());
        assertEquals(limit.extend(), proof);
        assertEquals(4, proof.step());
        assertEquals(1, proof.group());
        assertEquals(1, proof.used());
        var back = prove(proof, "v2");
        assertEquals(5, back.step());
        assertEquals(2, back.group());
        assertEquals(0, back.used());
    }

    @Test void onlyTheSavedSheetAndAnsweredCoordinatorOfThisAttemptRenewReview() throws Exception {
        var calls = ResearchRun.CallIds.random();
        var run = ResearchRun.start("paper", 5, 1).dispatch("v1", "rules", calls);
        var reviewer = ResearchRun.automaticReviewer(calls.independent().toString());
        var sheet = new StepReport.Receipt(StepReport.Check.REVIEW, "v1", reviewer,
                "research/reviews/" + reviewer + ".json");
        var ack = new ResearchRun.InstructionReceipt(calls.coordinator(), true, List.of());
        String id = run.pending().id();
        for (var meaning : List.of(Meaning.COMPLETE, Meaning.INCOMPLETE)) {
            var answer = new StepReport("v1", "已读。", meaning, "已读。", List.of("待核"), List.of(sheet));
            var bare = run.finish(id, answer);
            mustWait(bare);
            mustWait(bare.withInstructionReceipt(run.pending(),
                    new ResearchRun.InstructionReceipt(calls.coordinator(), false, List.of())));
            var exhausted = reload(bare.withInstructionReceipt(run.pending(), ack));
            assertTrue(exhausted.canContinueVerification());
            var next = reload(exhausted.continueVerification());
            assertEquals(5, next.step());
            assertEquals(2, next.group());
            assertEquals(0, next.used());
            assertEquals(exhausted.gaps(), next.gaps());
            mustWait(exhausted.pause().resume());
            mustWait(exhausted.instruct("new", "补查边界"));
        }
        var foreign = new StepReport.Receipt(StepReport.Check.REVIEW, "v1", "other", sheet.location());
        var wrong = new StepReport.Receipt(StepReport.Check.REVIEW, "v1", reviewer, "other");
        var stale = new StepReport.Receipt(StepReport.Check.REVIEW, "v0", reviewer, sheet.location());
        for (var receipts : List.of(List.of(foreign), List.of(wrong), List.of(stale), List.of(sheet, sheet))) {
            var reply = new StepReport("v1", "待核。", Meaning.INCOMPLETE, "待核。", List.of("待核"), receipts);
            mustWait(run.finish(id, reply).withInstructionReceipt(run.pending(), ack));
        }
        var blocked = new StepReport("v1", "待处理。", Meaning.BLOCKED, "待处理。", List.of("手录"), List.of(sheet));
        mustWait(run.finish(id, blocked).withInstructionReceipt(run.pending(), ack));
    }

    @Test void anOrdinaryReviewOrModelQuotedMarkerCannotAuthorizeProof() {
        for (int step : List.of(0, 1, 2, 3, 5, 7)) mustWait(retry(ResearchRun.start("paper", step, 1)));
        var review = editingAfterFullProofGroup(5);
        mustWait(edit(review, "v1", 1));
        mustWait(edit(review, "v2", 0));
        var limit = edit(review, "v2", 1);
        mustWait(limit.skip());
        mustWait(limit.extend());
        mustWait(edit(LegacySkip.skip(retry(ResearchRun.start("paper", 4, 1))), "v2", 1));
    }

    @ParameterizedTest @ValueSource(ints = {4, 6})
    void aCompletionClaimWithoutVerificationCanRetryButCannotAdvance(int step) {
        var sent = ResearchRun.start("paper", step, 1).dispatch("v1", "rules");
        var claim = new StepReport("v1", "已完成。", Meaning.COMPLETE, "已完成。", List.of(), List.of());
        var limit = sent.finish(sent.pending().id(), claim);
        assertEquals(Action.RETRY, limit.history().getLast().action());
        var ready = limit.continueVerification();
        assertEquals(step, ready.step());
        assertFalse(ready.gaps().isEmpty());
        assertEquals(Action.EXTEND, ready.history().getLast().action());
    }

    @ParameterizedTest @ValueSource(ints = {4, 6})
    void interruptionsManualDecisionsAndStaleOrUncertainRepliesDoNotRenew(int step) {
        var sent = ResearchRun.start("paper", step, 1).dispatch("v1", "rules");
        String id = sent.pending().id();
        var answer = unfinished("v1");
        var limit = sent.finish(id, answer);
        var blocked = new StepReport("v1", "需核对本机工具。", Meaning.BLOCKED, "需核对本机工具。",
                List.of("本机工具不可用"), List.of(), 1);
        var collision = new StepReport("v1", "已撞题。", Meaning.COLLISION, "已撞题。", List.of(), List.of());
        for (var state : List.of(sent, sent.uncertain(id), sent.uncertain(id).finish(id, answer),
                sent.reject(id, "未受理"), sent.interrupted(id, "中断").recover(), sent.finish(id, blocked),
                sent.finish(id, StepReport.unverified("v1", "缺少完整回复")), sent.finish(id, collision),
                sent.finish(id, "v2", answer),
                sent.instruct("changed", "改题").finish(id, answer), sent.pause().resume().finish(id, answer),
                limit.pause(), limit.stop(), limit.pause().resume(), limit.stop().resume(),
                limit.instruct("later", "重新检查"))) mustWait(state);
        assertEquals(Status.READY, limit.pause().resume().extend().status());
    }
}
