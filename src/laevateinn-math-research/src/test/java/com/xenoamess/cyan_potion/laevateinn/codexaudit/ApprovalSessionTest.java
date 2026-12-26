package com.xenoamess.cyan_potion.laevateinn.codexaudit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.codexaudit.ApprovalSession.Action;
import static com.xenoamess.cyan_potion.laevateinn.codexaudit.ApprovalSession.Finding;
import static com.xenoamess.cyan_potion.laevateinn.codexaudit.ApprovalSession.Intent;
import static com.xenoamess.cyan_potion.laevateinn.codexaudit.ApprovalSession.Outcome;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApprovalSessionTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String THREAD = "private-thread";
    private static final String TURN = "private-turn";
    private static final String ITEM = "private-item";
    private final ApprovalSession.Scope scope =
            new ApprovalSession.Scope(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    private final ApprovalSession session = new ApprovalSession(scope, THREAD, TURN);

    private static ObjectNode event(String method) {
        ObjectNode frame = JSON.createObjectNode().put("method", method);
        frame.putObject("params").put("threadId", THREAD).put("turnId", TURN);
        return frame;
    }

    private static ObjectNode request(String tool, int id) {
        ObjectNode frame = event("item/" + tool + "/requestApproval").put("id", id);
        frame.withObject("/params").put("itemId", ITEM).put("startedAtMs", 1234567890123L);
        return frame;
    }

    private static ObjectNode resolved(int requestId) {
        var frame = event("serverRequest/resolved");
        frame.withObject("/params").put("requestId", requestId).remove("turnId");
        return frame;
    }

    private static ObjectNode completed(String tool, String status) {
        var frame = event("item/completed");
        var item = frame.withObject("/params").put("completedAtMs", 1234567891234L)
                .putObject("item").put("id", ITEM).put("type", tool).put("status", status);
        if ("fileChange".equals(tool)) {
            item.putArray("changes");
        } else {
            item.put("command", "private-command").put("cwd", "private-path").putArray("commandActions");
        }
        return frame;
    }

    private JsonNode reply(ObjectNode frame) {
        return JSON.valueToTree(session.decline(frame));
    }

    @Test
    void chineseSummaryDistinguishesOpenClosedAndUnconfirmedEvidenceWithoutIdentifiers() {
        var command = request("commandExecution", 15);
        command.withObject("/params").put("command", "private-command").put("reason", "private-reason");
        reply(command);
        session.recordIntent(session.report().entries().getFirst().target(), Intent.ALLOW_ONCE);
        session.observe(resolved(15));
        assertTrue(session.report().chinese().contains("拒绝未确认"));
        session.observe(completed("commandExecution", "declined"));
        assertTrue(session.report().chinese().contains("尚未结束"));
        session.close();
        var report = session.report();
        String text = report.chinese();
        assertTrue(text.contains("均已拒绝"));
        assertTrue(text.contains("工具报告拒绝 1 项"));
        assertTrue(text.contains("没有授予执行权限"));
        assertFalse(text.contains("private-"));
        assertFalse(text.contains("1234567890123"));
        assertFalse(text.contains(report.threadHash()));
        assertFalse(text.contains(report.entries().getFirst().target().requestHash()));
        assertFalse(text.contains(scope.registrationId().toString()));
        session.observe(completed("commandExecution", "completed"));
        assertTrue(session.report().chinese().contains("证据冲突"));
        assertFalse(session.report().chinese().contains("均已拒绝"));
        assertEquals(text, report.chinese());
    }

    @Test
    void protocolSummaryDoesNotTreatAnEmptySessionOrUnmatchedApprovalAsRefusal() {
        session.close();
        assertTrue(session.report().chinese().contains("未记录审批请求"));
        var approval = event("item/autoApprovalReview/completed");
        approval.withObject("/params").putObject("review").put("status", "approved");
        session.observe(approval);
        String text = session.report().chinese();
        assertTrue(text.contains("证据冲突"));
        assertTrue(text.contains("协议异常"));
        assertFalse(text.contains("均已拒绝"));
    }

    @Test
    void callbacksWithoutItemOutcomesRemainSeparateFromToolReportedRefusals() {
        var network = request("commandExecution", 5);
        network.withObject("/params").putObject("networkApprovalContext").put("host", "private-host").put("protocol", "https");
        reply(network);
        session.observe(resolved(5));
        reply(request("fileChange", 6));
        session.observe(completed("fileChange", "declined"));
        session.close();
        String text = session.report().chinese();
        assertTrue(text.contains("仅需回调且已确认 1 项"));
        assertTrue(text.contains("未确认 1 项"));
        assertTrue(text.contains("工具报告拒绝 0 项"));
        assertFalse(text.contains("private-host"));
    }

    @Test
    void malformedCallbackMetadataCannotTurnMissingToolEvidenceIntoConfirmedRefusal() {
        var blankId = request("commandExecution", 18);
        blankId.withObject("/params").put("approvalId", "  ");
        var invalidContext = request("commandExecution", 18);
        invalidContext.withObject("/params").put("networkApprovalContext", "private-host");
        var missingHost = request("commandExecution", 18);
        missingHost.withObject("/params").putObject("networkApprovalContext").put("host", false);
        for (var frame : java.util.List.of(blankId, invalidContext, missingHost)) {
            var attempt = new ApprovalSession(scope, THREAD, TURN);
            JsonNode declined = JSON.valueToTree(attempt.decline(frame));
            assertEquals("decline", declined.at("/result/decision").asText());
            attempt.observe(resolved(18));
            var end = event("turn/completed");
            end.withObject("/params").putObject("turn").put("id", TURN).put("status", "completed").putArray("items");
            attempt.observe(end);
            var report = attempt.report();
            assertTrue(report.findings().contains(Finding.MALFORMED));
            assertFalse(attempt.isCurrent(report));
            assertFalse(report.chinese().contains("均已拒绝"));
            assertFalse(report.toString().contains("private-"));
        }
    }

    @Test
    void nullOptionalFieldsStillRequireToolDenialForAnOrdinaryCommand() {
        var frame = request("commandExecution", 19);
        frame.withObject("/params").putNull("approvalId").putNull("networkApprovalContext");
        reply(frame);
        session.observe(resolved(19));
        assertTrue(session.report().needsReview());
        session.observe(completed("commandExecution", "declined"));
        session.close();
        assertTrue(session.isCurrent(session.report()));
    }

    @Test
    void commandRefusalIsSeparateFromCallbackResolutionAndDeclinedOutcome() throws Exception {
        var command = request("commandExecution", 4);
        command.withObject("/params").put("command", "private-command").put("reason", "private-reason");
        assertEquals(JSON.readTree("""
                {"id":4,"result":{"decision":"decline"}}
                """), reply(command));
        var initial = session.report();
        assertTrue(initial.needsReview());
        assertEquals(Outcome.PENDING, initial.entries().getFirst().outcome());
        session.observe(resolved(4));
        assertTrue(session.report().needsReview());
        var stale = completed("commandExecution", "declined");
        stale.withObject("/params").put("turnId", "previous");
        session.observe(stale);
        assertTrue(session.report().needsReview());
        session.observe(completed("commandExecution", "declined"));
        assertFalse(session.report().needsReview());
        assertEquals(Outcome.DECLINED, session.report().entries().getFirst().outcome());
        assertFalse(initial.entries().getFirst().resolved());
        assertThrows(UnsupportedOperationException.class, initial.entries()::clear);
        assertFalse(JSON.writeValueAsString(session.report()).contains("private-"));
    }

    @Test
    void refusesRootGrantsAndAdditionalPermissionsWithTypedIds() throws Exception {
        var file = request("fileChange", 1);
        file.withObject("/params").put("grantRoot", "private-folder");
        assertEquals("decline", reply(file).at("/result/decision").asText());
        var access = request("permissions", 1).put("id", "1");
        access.withObject("/params").put("cwd", "private-cwd").putObject("permissions")
                .putObject("network").put("enabled", true);
        assertEquals(JSON.readTree("""
                {"id":"1","result":{"permissions":{},"scope":"turn"}}
                """), reply(access));
        session.observe(completed("fileChange", "declined"));
        session.observe(resolved(1));
        assertTrue(session.report().entries().getFirst().resolved());
        assertFalse(session.report().entries().getLast().resolved());
        ObjectNode second = resolved(1);
        second.withObject("/params").put("requestId", "1");
        session.observe(second);
        assertFalse(session.report().needsReview());
        assertFalse(session.report().toString().contains("private-"));
    }

    @Test
    void callbacksSharingAnItemCannotReusePlayerIntentOrEnableExecution() throws Exception {
        var first = request("commandExecution", 1);
        first.withObject("/params").put("approvalId", "private-alpha").put("kind", "writeStdin");
        assertEquals("decline", reply(first).at("/result/decision").asText());
        var target = session.report().entries().getFirst().target();
        session.recordIntent(target, Intent.ALLOW_FOR_SESSION);
        var second = request("commandExecution", 2);
        second.withObject("/params").put("approvalId", "private-beta")
                .putObject("networkApprovalContext").put("host", "private-host").put("protocol", "https");
        assertEquals("decline", reply(second).at("/result/decision").asText());
        var report = session.report();
        assertEquals(Action.WRITE_STDIN, report.entries().getFirst().action());
        assertEquals(Action.NETWORK, report.entries().getLast().action());
        assertNotEquals(target.proposalHash(), report.entries().getLast().target().proposalHash());
        assertNotEquals(report.entries().getFirst().callbackHash(), report.entries().getLast().callbackHash());
        assertEquals(1, report.reviews().size());
        assertThrows(IllegalStateException.class, () -> session.recordIntent(target, Intent.DENY));
        var another = new ApprovalSession(scope, THREAD, TURN);
        another.decline(first);
        assertThrows(IllegalStateException.class, () -> another.recordIntent(target, Intent.ALLOW_ONCE));
        session.close();
        assertThrows(IllegalStateException.class,
                () -> session.recordIntent(report.entries().getLast().target(), Intent.ALLOW_ONCE));
        assertEquals("decline", reply(request("commandExecution", 3)).at("/result/decision").asText());
        assertTrue(session.report().findings().contains(Finding.AFTER_CLOSE));
        assertFalse(JSON.writeValueAsString(session.report()).contains("private-"));
    }

    @Test
    void abandonedRequestRemainsUnresolvedAfterAnotherThreadAcknowledgesIt() {
        var command = request("commandExecution", 4);
        command.withObject("/params").put("kind", "humanCommand");
        assertEquals("decline", reply(command).at("/result/decision").asText());
        var wrongThread = resolved(4);
        wrongThread.withObject("/params").put("threadId", "foreign");
        session.observe(wrongThread);
        session.close();
        session.observe(resolved(4));
        var entry = session.report().entries().getFirst();
        assertEquals(Action.HUMAN_COMMAND, entry.action());
        assertFalse(entry.resolved());
        assertTrue(session.report().needsReview());
    }

    @Test
    void malformedForeignReplayedAndUnknownRequestsFailClosed() {
        var original = request("fileChange", 10);
        reply(original);
        original.withObject("/params").put("grantRoot", "another-path");
        assertEquals("decline", reply(original).at("/result/decision").asText());
        var stale = request("commandExecution", 11);
        stale.withObject("/params").put("threadId", "other-thread");
        assertEquals("decline", reply(stale).at("/result/decision").asText());
        var malformed = request("permissions", 12);
        assertEquals("{}", reply(malformed).at("/result/permissions").toString());
        assertEquals(-32601, reply(event("unknown/tool").put("id", 13)).at("/error/code").asInt());
        assertEquals(1, session.report().entries().size());
        assertTrue(session.report().findings().containsAll(java.util.Set.of(
                Finding.REUSED_ID, Finding.MALFORMED, Finding.WRONG_SCOPE, Finding.UNSUPPORTED)));
        assertThrows(IllegalArgumentException.class, () -> reply(original.put("id", 0.5)));
        assertTrue(session.report().closed());
    }

    @Test
    void queuedAcknowledgementCannotSettleAnotherPapersIdenticallyNumberedRequest() {
        var command = request("commandExecution", 1);
        reply(command);
        session.observe(resolved(1));
        session.observe(completed("commandExecution", "declined"));
        session.close();
        var receipt = session.report();
        assertTrue(session.isCurrent(receipt));
        var anotherPaper = new ApprovalSession.Scope(UUID.randomUUID(), scope.registrationId(), scope.attemptId());
        try (var other = new ApprovalSession(anotherPaper, THREAD, TURN)) {
            other.decline(command);
            other.observe(scope, resolved(1));
            other.observe(anotherPaper, completed("commandExecution", "declined"));
            assertFalse(other.report().entries().getFirst().resolved());
            assertTrue(other.report().findings().contains(Finding.WRONG_SCOPE));
            assertThrows(IllegalStateException.class,
                    () -> other.recordIntent(receipt.entries().getFirst().target(), Intent.ALLOW_ONCE));
            assertFalse(other.isCurrent(receipt));
        }
        var fresh = new ApprovalSession(scope, THREAD, TURN);
        fresh.decline(command);
        fresh.observe(resolved(1));
        fresh.observe(completed("commandExecution", "declined"));
        fresh.close();
        assertFalse(fresh.isCurrent(receipt));
    }

    @Test
    void earlierOutcomeAndExplicitOldTurnAcknowledgementCannotClearTheCurrentRequest() {
        reply(request("fileChange", 13));
        var oldResolution = resolved(13);
        oldResolution.withObject("/params").put("turnId", "old-turn");
        session.observe(oldResolution);
        assertFalse(session.report().entries().getFirst().resolved());
        var early = completed("fileChange", "declined");
        early.withObject("/params").put("completedAtMs", 1234567890122L);
        session.observe(early);
        session.observe(resolved(13));
        assertTrue(session.report().findings().contains(Finding.MALFORMED));
        assertEquals(Outcome.PENDING, session.report().entries().getFirst().outcome());
        session.close();
        session.observe(completed("fileChange", "declined"));
        assertEquals(Outcome.PENDING, session.report().entries().getFirst().outcome());
    }

    @Test
    void lateContradictionInvalidatesCleanReceiptWithoutReopeningSession() {
        reply(request("commandExecution", 4));
        session.observe(resolved(4));
        var target = session.report().entries().getFirst().target();
        assertThrows(IllegalStateException.class, () -> session.recordIntent(target, Intent.ALLOW_FOR_SESSION));
        session.observe(completed("commandExecution", "declined"));
        var terminal = event("turn/completed");
        var items = terminal.withObject("/params").putObject("turn").put("id", TURN)
                .put("status", "completed").putArray("items");
        session.observe(terminal);
        var clean = session.report();
        assertTrue(session.isCurrent(clean));
        session.observe(completed("commandExecution", "declined"));
        var wrongTurn = completed("commandExecution", "completed");
        wrongTurn.withObject("/params").put("turnId", "unrelated");
        session.observe(wrongTurn);
        assertTrue(session.isCurrent(clean));
        items.add(completed("commandExecution", "completed").at("/params/item"));
        session.observe(terminal);
        session.observe(completed("commandExecution", "declined"));
        assertTrue(session.report().closed());
        assertEquals(Outcome.CONFLICT, session.report().entries().getFirst().outcome());
        assertTrue(session.report().findings().contains(Finding.CONFLICT));
        assertTrue(session.report().findings().contains(Finding.AFTER_CLOSE));
        assertFalse(session.isCurrent(clean));
        assertFalse(session.isCurrent(session.report()));
    }

    private static ObjectNode terminal(String status) {
        var end = event("turn/completed");
        end.withObject("/params").remove("turnId");
        end.withObject("/params").putObject("turn").put("id", TURN).put("status", status)
                .put("itemsView", "notLoaded").putArray("items");
        return end;
    }

    @Test
    void terminationPreventsLateResolutionsAndToolDenialsFromSettlingAnAttempt() {
        var error = event("error");
        error.withObject("/params").put("willRetry", false).putObject("error").put("message", "private-error");
        var threadClosed = event("thread/closed");
        threadClosed.withObject("/params").remove("turnId");
        var contradictory = terminal("completed");
        contradictory.withObject("/params/turn").putObject("error").put("message", "private-error");
        for (var end : java.util.List.of(threadClosed, error, terminal("interrupted"), terminal("failed"),
                terminal("inProgress"), contradictory)) {
            var attempt = new ApprovalSession(scope, THREAD, TURN);
            attempt.decline(request("commandExecution", 1));
            attempt.observe(end);
            assertTrue(attempt.report().closed());
            attempt.observe(resolved(1));
            attempt.observe(completed("commandExecution", "declined"));
            var report = attempt.report();
            assertFalse(report.entries().getFirst().resolved());
            assertEquals(Outcome.PENDING, report.entries().getFirst().outcome());
            assertFalse(attempt.isCurrent(report));
            assertTrue(report.chinese().contains("中止"));
            assertFalse(report.toString().contains("private-"));
            JsonNode refusal = JSON.valueToTree(attempt.decline(request("fileChange", 2)));
            assertEquals("decline", refusal.at("/result/decision").asText());
            assertTrue(attempt.report().findings().contains(Finding.AFTER_CLOSE));
        }
    }

    @Test
    void abortedTurnCanNeverBeCurrentEvenAfterAllCallbacksWereResolved() {
        var checkpoint = request("commandExecution", 11);
        checkpoint.withObject("/params").put("kind", "humanCommand");
        reply(checkpoint);
        session.observe(resolved(11));
        session.observe(terminal("interrupted"));
        assertFalse(session.isCurrent(session.report()));
        assertFalse(session.report().chinese().contains("均已拒绝"));
    }

    @Test
    void retryAndOtherThreadsDoNotCloseTheSessionOrInvalidateNormalThreadCleanup() {
        var retry = event("error");
        retry.withObject("/params").put("willRetry", true);
        session.observe(retry);
        var closed = event("thread/closed");
        closed.withObject("/params").put("threadId", "unrelated").remove("turnId");
        session.observe(closed);
        assertFalse(session.report().closed());
        session.observe(terminal("completed"));
        var clean = session.report();
        closed.withObject("/params").put("threadId", THREAD);
        session.observe(closed);
        assertTrue(session.isCurrent(clean));
    }

    @Test
    void networkAndStdinCallbacksRequireTheNativeRoutingFieldsEvenWhenResolved() {
        var stdin = request("commandExecution", 7);
        stdin.withObject("/params").put("kind", "writeStdin");
        var network = request("commandExecution", 7);
        network.withObject("/params").putObject("networkApprovalContext").put("host", "private-host");
        var badProtocol = network.deepCopy();
        badProtocol.withObject("/params/networkApprovalContext").put("protocol", "unknown");
        var unknownKind = network.deepCopy();
        unknownKind.withObject("/params").put("kind", "unknown");
        unknownKind.withObject("/params/networkApprovalContext").put("protocol", "https");
        for (var request : java.util.List.of(stdin, network, badProtocol, unknownKind)) {
            var attempt = new ApprovalSession(scope, THREAD, TURN);
            JsonNode refusal = JSON.valueToTree(attempt.decline(request));
            assertEquals("decline", refusal.at("/result/decision").asText());
            attempt.observe(resolved(7));
            attempt.observe(terminal("completed"));
            assertFalse(attempt.isCurrent(attempt.report()));
            assertTrue(attempt.report().entries().isEmpty());
            assertFalse(attempt.report().toString().contains("private-"));
        }
    }

    @Test
    void lateStartedToolOrCommandOutputInvalidatesAnOtherwiseCleanReceipt() {
        var activity = event("item/started");
        activity.withObject("/params").put("startedAtMs", 1234567890123L)
                .putObject("item").put("type", "collabAgentToolCall").put("id", ITEM).put("status", "inProgress");
        var delta = event("item/commandExecution/outputDelta");
        delta.withObject("/params").put("itemId", ITEM).put("delta", "private-output");
        for (var late : java.util.List.of(activity, delta)) {
            var attempt = new ApprovalSession(scope, THREAD, TURN);
            attempt.observe(terminal("completed"));
            var clean = attempt.report();
            assertTrue(attempt.isCurrent(clean));
            attempt.observe(late);
            assertFalse(attempt.isCurrent(clean));
            assertTrue(attempt.report().findings().contains(Finding.AFTER_CLOSE));
            assertTrue(attempt.report().findings().contains(Finding.UNEXPECTED_TOOL));
            assertFalse(attempt.report().toString().contains("private-"));
        }
    }

    @Test
    void aDeclinedLabelCannotHideALateSuccessfulExitCode() {
        reply(request("commandExecution", 3));
        session.observe(resolved(3));
        session.observe(completed("commandExecution", "declined"));
        session.observe(terminal("completed"));
        var clean = session.report();
        assertTrue(session.isCurrent(clean));
        var late = completed("commandExecution", "declined");
        late.withObject("/params/item").put("exitCode", 0).put("aggregatedOutput", "private-output");
        session.observe(late);
        assertFalse(session.isCurrent(clean));
        assertEquals(Outcome.CONFLICT, session.report().entries().getFirst().outcome());
        assertTrue(session.report().findings().contains(Finding.AFTER_CLOSE));
        assertFalse(session.report().toString().contains("private-"));
    }

    @Test
    void laterDeclinedStatusCannotEraseConflictingExecutionOrUnexpectedTool() {
        reply(request("commandExecution", 5));
        session.observe(resolved(5));
        session.observe(completed("commandExecution", "completed"));
        session.observe(completed("commandExecution", "declined"));
        var unexpected = event("item/autoApprovalReview/completed");
        unexpected.withObject("/params").putObject("review").put("status", "approved");
        session.observe(unexpected);
        var terminal = event("turn/completed");
        terminal.withObject("/params").putObject("turn").put("id", TURN).put("status", "completed")
                .putArray("items").add(completed("fileChange", "completed").at("/params/item"));
        session.observe(terminal);
        var result = session.report();
        assertTrue(result.closed());
        assertTrue(result.needsReview());
        assertEquals(Outcome.CONFLICT, result.entries().getFirst().outcome());
        assertTrue(result.findings().containsAll(java.util.Set.of(Finding.CONFLICT,
                Finding.UNEXPECTED_APPROVAL, Finding.UNEXPECTED_TOOL)));
        assertTrue(result.reviews().isEmpty());
    }
}
