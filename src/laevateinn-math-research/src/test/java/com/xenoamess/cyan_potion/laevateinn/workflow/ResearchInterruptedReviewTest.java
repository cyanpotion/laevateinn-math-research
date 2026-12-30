package com.xenoamess.cyan_potion.laevateinn.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.CallIds;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.InstructionReceipt;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ResearchInterruptedReviewTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static ResearchRun dispatch(ResearchRun ready) {
        return ready.dispatch("v1", "rules", CallIds.random());
    }

    private static ResearchRun interrupt(ResearchRun sent) {
        return sent.interrupted(sent.pending().id(), "中断");
    }

    @Test void aBlindReaderSurvivesOnlySettledInterruptionsAndAnUnchangedReservationChain() {
        var first = dispatch(ResearchRun.start("paper", 6, 1));
        UUID original = first.pending().calls().independent();
        var unknown = first.uncertain(first.pending().id());
        assertTrue(unknown.interruptedBlindReview().isEmpty());
        assertTrue(unknown.recover().interruptedBlindReview().isEmpty());
        var ready = interrupt(unknown).recover().extend(2);
        var second = dispatch(ready);
        assertEquals(Optional.of(original), second.interruptedBlindReview());
        assertTrue(second.interruptedReview().isEmpty());
        var stopped = second.uncertain(second.pending().id())
                .withInstructionReceipt(second.pending(), receipt(second, false, original));
        assertEquals(Optional.of(original), dispatch(interrupt(stopped).recover()).interruptedBlindReview());
        for (var bad : List.of(dispatch(ready.instruct("new", "核对新来源")),
                ready.dispatch("v2", "rules", CallIds.random()), ready.dispatch("v1", "changed", CallIds.random()),
                dispatch(first.reject(first.pending().id(), "未受理").recover()),
                dispatch(interrupt(second).withInstructionReceipt(second.pending(),
                        receipt(second, false, UUID.randomUUID())).recover()),
                dispatch(interrupt(second).withInstructionReceipt(second.pending(), receipt(second, true, original)).recover()),
                dispatch(interrupt(dispatch(ResearchRun.start("paper", 5))).recover()))) {
            assertTrue(bad.interruptedBlindReview().isEmpty());
        }
    }

    @Test void aDeclinedWriterMayOnlyContinueAPreviouslyInterruptedSheet() {
        for (int step : List.of(5, 6)) {
            var first = dispatch(ResearchRun.start("paper", step, 2));
            UUID original = first.pending().calls().independent();
            var retry = dispatch(interrupt(first).recover());
            for (int i = 0; i < 2; i++) {
                var declined = retry.reject(retry.pending().id(), "未发出");
                assertEquals(1, declined.used());
                for (var invalid : List.of(declined,
                        declined.withInstructionReceipt(retry.pending(), receipt(retry, false, UUID.randomUUID())),
                        declined.withInstructionReceipt(retry.pending(), receipt(retry, true, original)))) {
                    var next = dispatch(invalid.recover());
                    assertTrue(next.interruptedReview().isEmpty());
                    assertTrue(next.interruptedBlindReview().isEmpty());
                }
                var rejected = declined.withInstructionReceipt(retry.pending(), receipt(retry, false, original));
                retry = dispatch(rejected.recover());
                assertEquals(2, retry.pending().number());
                assertEquals(Optional.of(original), step == 5 ? retry.interruptedReview() : retry.interruptedBlindReview());
            }
        }
    }

    private static InstructionReceipt receipt(ResearchRun sent, boolean answered, UUID review) {
        return new InstructionReceipt(sent.pending().calls().coordinator(), answered, List.of(), review);
    }

    private static Receipt sheet(UUID request) {
        String source = ResearchRun.automaticReviewer(request.toString());
        return new Receipt(Check.REVIEW, "v1", source, "research/reviews/" + source + ".json");
    }

    private static ResearchRun settle(ResearchRun sent, InstructionReceipt receipt, Receipt... sheets) {
        var report = new StepReport("v1", "待核", Meaning.INCOMPLETE, "待核", List.of("待核"), List.of(sheets));
        return sent.finish(sent.pending().id(), report).withInstructionReceipt(sent.pending(), receipt);
    }

    @Test void theOriginalRequestSurvivesRepeatedInterruptionsAndNotebookReopen(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "Count edges.").id(), "stable", 1).id();
        var first = dispatch(ResearchRun.start(id, 5, 1));
        var original = first.pending().calls().independent();
        var blocked = interrupt(first);
        assertNull(blocked.history().getLast().instructionReceipt());
        assertTrue(blocked.interruptedReview().isEmpty());
        var next = dispatch(blocked.recover().extend(2));
        for (int i = 0; i < 2; i++) {
            assertNotEquals(original, next.pending().calls().independent());
            assertEquals(Optional.of(original), next.interruptedReview());
            var stopped = interrupt(next).withInstructionReceipt(next.pending(), receipt(next, false, original));
            book.saveRun(id, stopped);
            var restored = new Notebook(home, profile).run(id).orElseThrow();
            assertEquals(stopped, restored);
            var ready = restored.recover();
            next = dispatch(ready.status() == ResearchRun.Status.LIMIT ? ready.extend() : ready);
        }
        assertEquals(Optional.of(original), next.interruptedReview());
        var saved = settle(next, receipt(next, true, original), sheet(original));
        book.saveRun(id, saved);
        var limit = new Notebook(home, profile).run(id).orElseThrow();
        assertEquals(saved, limit);
        assertEquals(5, limit.step());
        assertTrue(limit.canContinueVerification());
        var fresh = dispatch(limit.continueVerification());
        assertTrue(fresh.interruptedReview().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> limit.extend().dispatch("v1", "rules",
                new CallIds(original, UUID.randomUUID())));
    }

    @Test void onlyMatchingCurrentCallsAndTheOriginalSheetCanRenew() throws Exception {
        var first = dispatch(ResearchRun.start("p", 5, 2));
        var original = first.pending().calls().independent();
        var next = dispatch(interrupt(first).recover());
        var answered = receipt(next, true, original);
        assertTrue(settle(next, answered, sheet(original)).canContinueVerification());
        var legacy = new InstructionReceipt(next.pending().calls().coordinator(), true, List.of());
        var bytes = JSON.writeValueAsBytes(legacy);
        assertFalse(JSON.readTree(bytes).has("resumedReview"));
        assertEquals(legacy, JSON.readValue(bytes, InstructionReceipt.class));
        assertTrue(settle(next, legacy, sheet(next.pending().calls().independent())).canContinueVerification());
        for (var bad : List.of(settle(next, answered), settle(next, legacy, sheet(original)),
                settle(next, answered, sheet(next.pending().calls().independent())),
                settle(next, answered, sheet(original), sheet(original)),
                settle(next, receipt(next, false, original), sheet(original)),
                settle(next, receipt(next, true, first.pending().calls().coordinator()), sheet(original)))) {
            assertFalse(bad.canContinueVerification());
        }
    }

    @Test void theSameReviewCannotServeAsTwoIndependentRounds() {
        var first = dispatch(ResearchRun.start("p", 5, 4));
        var original = first.pending().calls().independent();
        var next = dispatch(interrupt(first).recover());
        var sheet = sheet(original);
        var complete = StepReport.required(5).stream().map(check -> check == Check.REVIEW ? sheet
                : new Receipt(check, "v1", "local", check.name())).toList();
        var report = new StepReport("v1", "已完成", Meaning.COMPLETE, "已完成", List.of(), complete);
        assertTrue(report.gaps(5).isEmpty());
        var reviewed = next.finish(next.pending().id(), report)
                .withInstructionReceipt(next.pending(), receipt(next, true, original));
        assertEquals(5, reviewed.step());
        var repeated = dispatch(reviewed);
        assertTrue(repeated.interruptedReview().isEmpty());
        assertEquals(5, repeated.finish(repeated.pending().id(), report).step());
        var independent = complete.stream().map(r -> r.check() == Check.REVIEW
                ? sheet(repeated.pending().calls().independent()) : r).toList();
        var fresh = new StepReport("v1", "已完成", Meaning.COMPLETE, "已完成", List.of(), independent);
        assertEquals(6, repeated.finish(repeated.pending().id(), fresh).step());
    }

    @Test void aNewEditionStillRoutesToProofWithoutBorrowingAnOldScore() {
        var first = dispatch(ResearchRun.start("p", 5, 2));
        var next = dispatch(interrupt(first).recover());
        var edit = new StepReport("v2", "改稿", Meaning.INCOMPLETE, "改稿",
                List.of(ResearchRun.REVISION_PROOF_GAP), List.of(), 1);
        var changed = next.finish(next.pending().id(), "v2", edit);
        var actual = receipt(next, true, first.pending().calls().independent());
        assertEquals(4, changed.withInstructionReceipt(next.pending(), actual).continueVerification().step());
        assertFalse(changed.withInstructionReceipt(next.pending(), receipt(next, true, UUID.randomUUID()))
                .canContinueVerification());
    }

    @Test void instructionsOtherSettlementsAndUnknownDeliveryBreakTheLink() {
        var first = dispatch(ResearchRun.start("p", 5));
        var ready = interrupt(first).recover();
        var next = dispatch(ready);
        var interruptedAgain = interrupt(next);
        var unknown = first.uncertain(first.pending().id());
        for (var bad : List.of(first, next.pause(), next.uncertain(next.pending().id()),
                next.instruct("n", "新增指令"), dispatch(ready.instruct("n", "新增指令")),
                ready.dispatch("v1", "rules"), ready.dispatch("v2", "rules", CallIds.random()),
                ready.dispatch("v1", "changed", CallIds.random()), dispatch(interrupt(unknown).recover()),
                dispatch(interruptedAgain.withInstructionReceipt(next.pending(),
                        receipt(next, true, first.pending().calls().independent())).recover()),
                dispatch(next.reject(next.pending().id(), "未受理").recover()),
                dispatch(next.finish(next.pending().id(), StepReport.unverified("v1", "重试"))),
                dispatch(interrupt(ResearchRun.start("p", 5).dispatch("v1", "rules")).recover()),
                dispatch(interrupt(dispatch(ResearchRun.start("p", 6))).recover()))) {
            assertTrue(bad.interruptedReview().isEmpty());
        }
        var resumed = dispatch(interrupt(first.pause()).resume().recover());
        assertEquals(next.interruptedReview(), resumed.interruptedReview());
        // Without a receipt linking the second interruption, only its own ID may be looked up.
        assertEquals(Optional.of(next.pending().calls().independent()),
                dispatch(interruptedAgain.recover()).interruptedReview());
    }

    @Test void aCopiedIdCannotRepairAMissingDispatchOrAnInterruptionWithWrongCalls() throws Exception {
        var first = dispatch(ResearchRun.start("p", 5, 3));
        var original = first.pending().calls().independent();
        var second = dispatch(interrupt(first).recover());
        var stopped = interrupt(second).withInstructionReceipt(second.pending(), receipt(second, false, original));
        var next = dispatch(stopped.recover());
        assertEquals(Optional.of(original), next.interruptedReview());
        for (String field : List.of("dispatch", "coordinator", "resumedReview", "missing", "recovery")) {
            var tree = JSON.valueToTree(next).path("history");
            var link = (ObjectNode) tree.get(4).path("instructionReceipt");
            switch (field) {
                case "dispatch" -> ((ObjectNode) tree.get(0).path("attempt")).put("id", "unrelated");
                case "missing" -> link.remove("resumedReview");
                case "recovery" -> ((ObjectNode) tree.get(2)).put("action", "RESUME");
                default -> link.put(field, UUID.randomUUID().toString());
            }
            ObjectNode copy = JSON.valueToTree(next);
            copy.set("history", tree);
            var forged = JSON.treeToValue(copy, ResearchRun.class);
            assertNotEquals(Optional.of(original), forged.interruptedReview());
            assertFalse(settle(forged, receipt(forged, true, original), sheet(original)).canContinueVerification());
        }
    }
}
