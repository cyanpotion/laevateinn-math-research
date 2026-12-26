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
