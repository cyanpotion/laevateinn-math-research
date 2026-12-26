package com.xenoamess.cyan_potion.laevateinn.codexaudit;

import com.fasterxml.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** A single, deny-only native turn. No raw command, path, reason or output enters the report. */
public final class ApprovalSession implements AutoCloseable {
    private static final int MAX_REQUESTS = 1024;
    private static final String COMMAND = "item/commandExecution/requestApproval";
    private static final String FILE = "item/fileChange/requestApproval";
    private static final String PERMISSIONS = "item/permissions/requestApproval";

    /** Local opaque identifiers. Never supply account names, credentials or manuscript text. */
    public record Scope(UUID paperId, UUID registrationId, UUID attemptId) {
        public Scope {
            Objects.requireNonNull(paperId);
            Objects.requireNonNull(registrationId);
            Objects.requireNonNull(attemptId);
        }
    }

    /** Type of the requested operation, including nested callbacks on a running command. */
    public enum Action { COMMAND, WRITE_STDIN, HUMAN_COMMAND, NETWORK, FILE_CHANGE, PERMISSIONS, UNKNOWN }

    /** Local preference for review only. Every wire response remains a refusal. */
    public enum Intent { DENY, ALLOW_ONCE, ALLOW_FOR_SESSION }

    /** A request acknowledgement and an item's reported outcome are independent facts. */
    public enum Outcome { NOT_APPLICABLE, PENDING, DECLINED, CONFLICT }

    /** Conditions the game must investigate before accepting any result from the attempt. */
    public enum Finding {
        MALFORMED, UNSUPPORTED, WRONG_SCOPE, REUSED_ID, AFTER_CLOSE, UNEXPECTED_TOOL,
        UNEXPECTED_APPROVAL, UNMATCHED_RESOLUTION, CONFLICT, CAPACITY_EXCEEDED
    }

    /** Binds the review to a single local session, RPC ID, item and exact proposal. */
    public record Target(UUID sessionId, String requestHash, String itemHash, String proposalHash) {}

    /** Sanitized native callback. The callback hash distinguishes retries sharing an item. */
    public record Entry(Target target, Action action, long startedAtMs, String callbackHash,
                        boolean resolved, Outcome outcome) {}

    /** Local player decision, retained after revocation for historical review only. */
    public record Review(Target target, Intent intent, long recordedAtMs) {}

    /** Immutable evidence snapshot. A clean protocol trace alone cannot prove OS isolation. */
    public record Report(Scope scope, String threadHash, String turnHash, boolean closed,
                         List<Entry> entries, List<Review> reviews, Set<Finding> findings) {
        public Report {
            entries = List.copyOf(entries);
            reviews = List.copyOf(reviews);
            findings = Set.copyOf(findings);
        }

        /** True for a protocol anomaly or missing denial evidence, including after disconnection. */
        public boolean needsReview() {
            return !findings.isEmpty() || entries.stream().anyMatch(e -> !e.resolved() || e.outcome() == Outcome.PENDING);
        }
    }

    private final UUID sessionId = UUID.randomUUID();
    private final Scope scope;
    private final String threadId;
    private final String turnId;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Map<Target, Review> reviews = new LinkedHashMap<>();
    private final EnumSet<Finding> findings = EnumSet.noneOf(Finding.class);
    private boolean closed;

    /** Bind trusted game context and the native identifiers returned at thread and turn start. */
    public ApprovalSession(Scope scope, String threadId, String turnId) {
        this.scope = Objects.requireNonNull(scope);
        if (threadId.isBlank() || turnId.isBlank()) {
            throw new IllegalArgumentException("Missing Codex session identifier");
        }
        this.threadId = threadId;
        this.turnId = turnId;
    }

    /**
     * Consume a server request and return the JSONL reply payload. Unknown requests receive
     * method-not-found. A malformed or unmatched approval can never be approved.
     * @throws IllegalArgumentException if the request cannot be addressed safely
     * @throws IllegalStateException if the session has exhausted its bounded audit capacity
     */
    public synchronized Map<String, ?> decline(JsonNode request) {
        JsonNode id = request.path("id");
        if (!validId(id)) {
            findings.add(Finding.MALFORMED);
            close();
            throw new IllegalArgumentException("Invalid native request identifier");
        }
        String method = request.path("method").asText("");
        Map<String, ?> reply = switch (method) {
            case COMMAND, FILE -> Map.of("id", id, "result", Map.of("decision", "decline"));
            case PERMISSIONS -> Map.of("id", id, "result", Map.of("permissions", Map.of(), "scope", "turn"));
            default -> Map.of("id", id, "error", Map.of("code", -32601, "message", "Unsupported request"));
        };
        if (closed) {
            findings.add(Finding.AFTER_CLOSE);
            return reply;
        }
        JsonNode params = request.path("params");
        Action action = classify(method, params);
        if (action == Action.UNKNOWN) {
            findings.add(Finding.UNSUPPORTED);
            return reply;
        }
        if (!matchesTurn(params)) {
            findings.add(Finding.WRONG_SCOPE);
            return reply;
        }
        JsonNode item = params.path("itemId");
        JsonNode started = params.path("startedAtMs");
        JsonNode callback = params.path("approvalId");
        if (!item.isTextual() || item.textValue().isBlank() || !integer(started)
                || (params.hasNonNull("approvalId") && !callback.isTextual())
                || (action == Action.PERMISSIONS && (!params.path("permissions").isObject()
                || !params.path("cwd").isTextual()))) {
            findings.add(Finding.MALFORMED);
            return reply;
        }
        // A numeric RPC id and a string with the same digits are distinct on the wire.
        String key = hash(id.toString());
        if (entries.containsKey(key)) {
            findings.add(Finding.REUSED_ID);
            return reply;
        }
        if (entries.size() >= MAX_REQUESTS) {
            findings.add(Finding.CAPACITY_EXCEEDED);
            close();
            throw new IllegalStateException("Native approval audit capacity exceeded");
        }
        var target = new Target(sessionId, key, hash(item.textValue()), hash(method + "\n" + params));
        boolean expectsItem = action == Action.FILE_CHANGE || (action == Action.COMMAND && !callback.isTextual());
        entries.put(key, new Entry(target, action, started.longValue(),
                callback.isTextual() ? hash(callback.textValue()) : "", false,
                expectsItem ? Outcome.PENDING : Outcome.NOT_APPLICABLE));
        return reply;
    }

    private static Action classify(String method, JsonNode params) {
        return switch (method) {
            case FILE -> Action.FILE_CHANGE;
            case PERMISSIONS -> Action.PERMISSIONS;
            case COMMAND -> params.hasNonNull("networkApprovalContext") ? Action.NETWORK
                    : switch (params.path("kind").asText("command")) {
                        case "command" -> Action.COMMAND;
                        case "writeStdin" -> Action.WRITE_STDIN;
                        case "humanCommand" -> Action.HUMAN_COMMAND;
                        default -> Action.UNKNOWN;
                    };
            default -> Action.UNKNOWN;
        };
    }

    /** Record a local choice once. This cannot amend a wire decision or create a reusable grant. */
    public synchronized void recordIntent(Target target, Intent intent) {
        Entry entry = entries.get(target.requestHash());
        if (closed || !findings.isEmpty() || entry == null || !target.equals(entry.target())
                || reviews.containsKey(target)) {
            throw new IllegalStateException("Inactive, mismatched or previously reviewed approval");
        }
        reviews.put(target, new Review(target, Objects.requireNonNull(intent), System.currentTimeMillis()));
    }

    /** Observe native evidence only. Notifications never create authorizations. */
    public synchronized void observe(JsonNode notification) {
        if (closed || notification.has("id")) {
            return;
        }
        JsonNode params = notification.path("params");
        if (!threadId.equals(params.path("threadId").textValue())) {
            return;
        }
        switch (notification.path("method").asText("")) {
            case "serverRequest/resolved" -> resolve(params.path("requestId"));
            case "item/completed" -> {
                if (matchesTurn(params)) {
                    completed(params.path("item"));
                }
            }
            case "item/autoApprovalReview/completed" -> {
                if (matchesTurn(params) && "approved".equals(params.path("review").path("status").textValue())) {
                    findings.add(Finding.UNEXPECTED_APPROVAL);
                }
            }
            case "turn/completed" -> {
                JsonNode turn = params.path("turn");
                if (turnId.equals(turn.path("id").textValue())) {
                    // The final summary may repeat a streamed item or disclose a previously unseen tool.
                    if (turn.path("items").isArray()) {
                        turn.path("items").forEach(this::completed);
                    } else {
                        findings.add(Finding.MALFORMED);
                    }
                    close();
                }
            }
            default -> { /* Other notifications have no bearing on approvals. */ }
        }
    }

    private void resolve(JsonNode id) {
        if (!validId(id)) {
            findings.add(Finding.MALFORMED);
            return;
        }
        String key = hash(id.toString());
        Entry entry = entries.get(key);
        if (entry == null) {
            findings.add(Finding.UNMATCHED_RESOLUTION);
        } else {
            entries.put(key, new Entry(entry.target(), entry.action(), entry.startedAtMs(),
                    entry.callbackHash(), true, entry.outcome()));
        }
    }

    private void completed(JsonNode item) {
        Action action = switch (item.path("type").asText("")) {
            case "commandExecution" -> Action.COMMAND;
            case "fileChange" -> Action.FILE_CHANGE;
            case "mcpToolCall", "dynamicToolCall", "webSearch" -> {
                findings.add(Finding.UNEXPECTED_TOOL);
                yield Action.UNKNOWN;
            }
            default -> Action.UNKNOWN;
        };
        if (action == Action.UNKNOWN) {
            return;
        }
        if (!item.path("id").isTextual()) {
            findings.add(Finding.MALFORMED);
            return;
        }
        String itemHash = hash(item.path("id").textValue());
        boolean matched = false;
        for (var row : entries.entrySet()) {
            Entry entry = row.getValue();
            if (entry.action() != action || !entry.target().itemHash().equals(itemHash)
                    || entry.outcome() == Outcome.NOT_APPLICABLE) {
                continue;
            }
            matched = true;
            boolean declined = "declined".equals(item.path("status").textValue());
            if (!declined) {
                findings.add(Finding.CONFLICT);
            }
            Outcome result = declined && entry.outcome() != Outcome.CONFLICT ? Outcome.DECLINED : Outcome.CONFLICT;
            row.setValue(new Entry(entry.target(), action, entry.startedAtMs(), entry.callbackHash(),
                    entry.resolved(), result));
        }
        if (!matched) {
            findings.add(Finding.UNEXPECTED_TOOL);
        }
    }

    private boolean matchesTurn(JsonNode params) {
        return threadId.equals(params.path("threadId").textValue())
                && turnId.equals(params.path("turnId").textValue());
    }

    private static boolean validId(JsonNode id) {
        return id.isTextual() || integer(id);
    }

    private static boolean integer(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToLong();
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    /** Take a detached snapshot suitable for local review, without exposing native identifiers. */
    public synchronized Report report() {
        return new Report(scope, hash(threadId), hash(turnId), closed, new ArrayList<>(entries.values()),
                new ArrayList<>(reviews.values()), findings);
    }

    /** Revoke the local session irreversibly. Late requests continue to receive refusals. */
    @Override
    public synchronized void close() {
        closed = true;
    }
}
