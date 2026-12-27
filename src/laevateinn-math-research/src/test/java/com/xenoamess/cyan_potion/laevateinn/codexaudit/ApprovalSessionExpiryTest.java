package com.xenoamess.cyan_potion.laevateinn.codexaudit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.codexaudit.ApprovalSession.Finding;
import static org.junit.jupiter.api.Assertions.*;

class ApprovalSessionExpiryTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final ApprovalSession.Scope scope =
            new ApprovalSession.Scope(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    private final ApprovalSession session = new ApprovalSession(scope, "thread", "turn");

    private static ObjectNode resolution(int id) {
        var event = JSON.createObjectNode().put("method", "serverRequest/resolved");
        event.putObject("params").put("threadId", "thread").put("requestId", id);
        return event;
    }

    @Test void aNewSessionCannotReuseAnEmptyReceiptWithIdenticalNativeIds() {
        session.close();
        var receipt = session.report();
        assertTrue(session.isCurrent(receipt));
        var fresh = new ApprovalSession(scope, "thread", "turn");
        fresh.close();
        assertTrue(fresh.isCurrent(fresh.report()));
        assertFalse(fresh.isCurrent(receipt));
    }

    @Test void lateUnknownResolutionInvalidatesTheReceiptWithoutReopeningTheSession() {
        session.close();
        var receipt = session.report();
        var previous = resolution(8);
        previous.withObject("/params").put("turnId", "previous-turn");
        session.observe(previous);
        assertTrue(session.isCurrent(receipt));
        session.observe(resolution(8));
        assertFalse(session.isCurrent(receipt));
        assertFalse(receipt.needsReview());
        var updated = session.report();
        assertTrue(updated.closed());
        assertTrue(updated.findings().contains(Finding.UNMATCHED_RESOLUTION));
        assertTrue(updated.findings().contains(Finding.AFTER_CLOSE));
        assertFalse(session.isCurrent(updated));
    }

    @Test void aDuplicateResolutionAfterClosureStillLeavesTheConfirmedRefusalIntact() {
        var request = JSON.createObjectNode().put("id", 7).put("method", "item/commandExecution/requestApproval");
        request.putObject("params").put("threadId", "thread").put("turnId", "turn")
                .put("itemId", "item").put("kind", "humanCommand").put("startedAtMs", 100);
        session.decline(request);
        session.observe(resolution(7));
        session.close();
        var receipt = session.report();
        session.observe(resolution(7));
        assertTrue(session.isCurrent(receipt));
    }

    @Test void malformedLateResolutionCannotLeaveACleanReceiptCurrent() {
        session.close();
        var receipt = session.report();
        var malformed = resolution(3);
        malformed.withObject("/params").remove("requestId");
        session.observe(malformed);
        assertFalse(session.isCurrent(receipt));
        assertTrue(session.report().findings().contains(Finding.MALFORMED));
        assertTrue(session.report().findings().contains(Finding.AFTER_CLOSE));
    }
}
