package com.xenoamess.cyan_potion.laevateinn.inference;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Receives visible text, public tool progress and payload-free activity updates on the requesting thread.
 * Each POST gets five minutes for the first complete SSE data event, including
 * response headers, then five minutes between events. A data heartbeat counts
 * for liveness only. Comments and partial frames never extend the wait.
 * Transport interruptions can reconnect within the active turn. Explicit rejections stop it.
 */
public interface ResponseActivity extends Consumer<String> {
    enum Phase {
        CONNECTING, CONNECTED, ACCEPTED, SEARCHING, SEARCHED, GENERATING, COMPLETED, HEARTBEAT, STALLED, RETRYING
    }

    /** Identifiers for one POST. Empty server IDs and a sequence of -1 mean unavailable. */
    record Receipt(UUID clientRequestId, String requestId, String responseId, long sequenceNumber) {
        private static final Pattern REQUEST = Pattern.compile(
                "req_[A-Za-z0-9_-]{1,124}|[0-9a-fA-F]{32}|[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
        private static final Pattern RESPONSE = Pattern.compile("resp_[A-Za-z0-9_-]{1,123}");

        public Receipt {
            Objects.requireNonNull(clientRequestId);
            if (requestId == null || !REQUEST.matcher(requestId).matches()) requestId = "";
            if (responseId == null || !RESPONSE.matcher(responseId).matches()) responseId = "";
            if (sequenceNumber < -1) throw new IllegalArgumentException("Invalid sequence number");
        }

        @Override public String toString() { return "Receipt[stream]"; }
    }

    /** Only interactive turns with their own approval can receive direct questions. */
    default ResponseQuestions.Channel questions() { return null; }

    /** Optional caller-generated ID for the first POST. The transport supplies a fresh UUID by default. */
    default UUID clientRequestId() { return null; }

    /** Called on the worker after backoff, before another HTTP attempt for an active draw. */
    default void beforeDrawReconnect() throws IOException, InterruptedException { }

    /** Confirm this continuation. A metered provider may reserve a different transport ticket. */
    default UUID beforeReconnect(UUID current, boolean accepted) throws IOException, InterruptedException {
        beforeDrawReconnect();
        return current;
    }

    /** A local request for a complete research envelope. Does not grant access to tools. */
    default boolean stageReply() { return false; }

    /** A local trace update. Neither an ID nor a sequence number authorizes a retry or proves completion. */
    default void receipt(Receipt value) { }

    /** Attachment progress for this chat turn only. No file names, paths or page contents. */
    default void attachmentPage(int document, int page, int total, boolean image) { }

    /** One public, sanitized chat event for local display only. Never reply text or citation evidence. */
    default void chatActivity(String action, String detail) { }

    /** Check the originating native queue again before releasing any local follow-ups. */
    default void nativeQueue(java.util.function.BooleanSupplier clear) { }

    /** Confirmed page actions in a successful chat only. Never inferred from citations or progress. */
    default void chatOpenedPages(List<String> pages) { }

    /** Display only. These public draw events never contribute to a reply or its evidence. */
    default void searchQuery(String text) { }
    default void openedPage(String url) { }
    default void drawCommentary(String text) { }

    /** Provider's public summary, separate from answer text and from any private reasoning. */
    default void drawSummary(String text) { }

    /** One terminal draw response. A missing input or output count is -1, never an estimate. */
    record DrawUsage(long inputTokens, long outputTokens) { }
    default void drawUsage(DrawUsage usage) { }

    /** Text is provisional until COMPLETED, which requires a validated terminal result. */
    void activity(Phase phase);
}
