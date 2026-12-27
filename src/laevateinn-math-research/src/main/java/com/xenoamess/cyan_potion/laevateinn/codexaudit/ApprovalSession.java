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
        UNEXPECTED_APPROVAL, UNMATCHED_RESOLUTION, CONFLICT, CAPACITY_EXCEEDED, TERMINATED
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

        /**
         * Player-facing summary of this snapshot. Only fixed labels and counts are displayed.
         * @return Chinese approval evidence, without local identifiers or native payloads
         */
        public String chinese() {
            int declined = 0, pending = 0, conflicts = 0, callbacks = 0;
            for (var entry : entries) {
                if (entry.outcome() == Outcome.CONFLICT) conflicts++;
                else if (!entry.resolved() || entry.outcome() == Outcome.PENDING) pending++;
                else if (entry.outcome() == Outcome.DECLINED) declined++;
                else callbacks++;
            }
            String status;
            if (conflicts > 0 || findings.contains(Finding.CONFLICT)
                    || findings.contains(Finding.UNEXPECTED_TOOL) || findings.contains(Finding.UNEXPECTED_APPROVAL)) {
                status = "证据冲突。请暂停使用本轮结果，核对工具活动。";
            } else if (findings.contains(Finding.TERMINATED)) {
                status = "本轮已中止，审批记录仅供复核。";
            } else if (needsReview()) {
                status = "拒绝未确认。请核对请求与回执，暂勿重试。";
            } else if (!closed) {
                status = "本轮尚未结束，等待最终核对。";
            } else if (entries.isEmpty()) {
                status = "本轮未记录审批请求。";
            } else {
                status = "已记录的请求均已拒绝，所需回执已收齐。";
            }
            var text = new StringBuilder("Codex 审批核对  ·  ").append(closed ? "已结束" : "进行中")
                    .append('\n').append(status)
                    .append("\n已登记 ").append(entries.size()).append(" 项，工具报告拒绝 ").append(declined)
                    .append(" 项，仅需回调且已确认 ").append(callbacks)
                    .append(" 项，未确认 ").append(pending).append(" 项，冲突 ").append(conflicts).append(" 项。");
            if (!findings.isEmpty()) text.append("\n另有 ").append(findings.size()).append(" 类协议异常需复核。");
            if (!reviews.isEmpty()) text.append("\n玩家选择仅供复核，没有授予执行权限。");
            return text.append("\n以上仅反映通信记录，仍须独立核对本机隔离和文件变动。").toString();
        }

        /** True for a protocol anomaly or missing denial evidence, including after disconnection. */
        public boolean needsReview() {
            return !findings.isEmpty() || entries.stream().anyMatch(e -> !e.resolved()
                    || e.outcome() == Outcome.PENDING || e.outcome() == Outcome.CONFLICT);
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
        // Callback-only requests do not require a separate tool outcome. A malformed
        // discriminator must never make an ordinary command eligible for this exception.
        if (!nonblank(item) || !integer(started)
                || (params.hasNonNull("approvalId") && !nonblank(callback))
                || ("writeStdin".equals(params.path("kind").textValue()) && !nonblank(callback))
                || (action == Action.NETWORK && !validNetwork(params.path("networkApprovalContext")))
                || (action == Action.PERMISSIONS && (!params.path("permissions").isObject()
                || !nonblank(params.path("cwd"))))) {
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

    private static boolean nonblank(JsonNode node) {
        return node.isTextual() && !node.textValue().isBlank();
    }

    private static boolean validNetwork(JsonNode context) {
        return nonblank(context.path("host")) && switch (context.path("protocol").asText("")) {
            case "http", "https", "socks5Tcp", "socks5Udp" -> true;
            default -> false;
        };
    }

    private static Action classify(String method, JsonNode params) {
        return switch (method) {
            case FILE -> Action.FILE_CHANGE;
            case PERMISSIONS -> Action.PERMISSIONS;
            case COMMAND -> {
                // Only an absent kind defaults to command. A network context cannot mask an unknown kind.
                Action kind = switch (params.has("kind") ? params.path("kind").asText("") : "command") {
                    case "command" -> Action.COMMAND;
                    case "writeStdin" -> Action.WRITE_STDIN;
                    case "humanCommand" -> Action.HUMAN_COMMAND;
                    default -> Action.UNKNOWN;
                };
                yield kind != Action.UNKNOWN && params.hasNonNull("networkApprovalContext") ? Action.NETWORK : kind;
            }
            default -> Action.UNKNOWN;
        };
    }

    /** Record a local choice once. This cannot amend a wire decision or create a reusable grant. */
    public synchronized void recordIntent(Target target, Intent intent) {
        Entry entry = entries.get(target.requestHash());
        if (closed || !findings.isEmpty() || entry == null || entry.resolved()
                || entry.outcome() == Outcome.DECLINED || !target.equals(entry.target())
                || reviews.containsKey(target)) {
            throw new IllegalStateException("Inactive, mismatched or previously reviewed approval");
        }
        reviews.put(target, new Review(target, Objects.requireNonNull(intent), System.currentTimeMillis()));
    }

    /** Observe notifications from the dedicated process already bound to this session. */
    public void observe(JsonNode notification) {
        observe(scope, notification);
    }

    /**
     * When dispatching from a queue, supply the original process's immutable scope.
     * The wire resolution itself carries only the thread and the process-local RPC identifier.
     * Late evidence can flag a conflict but cannot complete or revive a closed attempt.
     */
    public synchronized void observe(Scope origin, JsonNode notification) {
        if (!scope.equals(origin)) {
            findings.add(Finding.WRONG_SCOPE);
            return;
        }
        if (notification.has("id")) {
            return;
        }
        JsonNode params = notification.path("params");
        if (!threadId.equals(params.path("threadId").textValue())) {
            return;
        }
        switch (notification.path("method").asText("")) {
            case "thread/closed" -> {
                // Normal cleanup after turn/completed must not invalidate an already finished turn.
                if (!closed) terminate();
            }
            case "error" -> {
                if (matchesTurn(params) && !params.path("willRetry").booleanValue()) terminate();
            }
            case "item/started" -> {
                if (matchesTurn(params)) {
                    String type = params.path("item").path("type").asText("");
                    // A command or patch can start before its approval request. Never count it as a denial.
                    if (forbiddenTool(type) || (closed && ("commandExecution".equals(type)
                            || "fileChange".equals(type)))) unexpectedTool();
                }
            }
            case "item/commandExecution/outputDelta", "item/fileChange/outputDelta" -> {
                if (matchesTurn(params) && !params.path("delta").asText("").isEmpty()) unexpectedTool();
            }
            case "serverRequest/resolved" -> {
                if (!params.has("turnId") || matchesTurn(params)) {
                    resolve(params.path("requestId"));
                }
            }
            case "item/completed" -> {
                if (matchesTurn(params)) {
                    completed(params.path("item"), params.path("completedAtMs"));
                }
            }
            case "item/autoApprovalReview/completed" -> {
                if (matchesTurn(params) && "approved".equals(params.path("review").path("status").textValue())) {
                    findings.add(Finding.UNEXPECTED_APPROVAL);
                    if (closed) findings.add(Finding.AFTER_CLOSE);
                }
            }
            case "turn/completed" -> {
                JsonNode turn = params.path("turn");
                if (turnId.equals(turn.path("id").textValue())) {
                    if (!"completed".equals(turn.path("status").textValue()) || turn.hasNonNull("error")) {
                        findings.add(Finding.TERMINATED);
                    }
                    // The final summary may repeat a streamed item or disclose a previously unseen tool.
                    if (turn.path("items").isArray()) {
                        turn.path("items").forEach(item -> completed(item, null));
                    } else {
                        findings.add(Finding.MALFORMED);
                    }
                    close();
                }
            }
            default -> { /* Other notifications have no bearing on approvals. */ }
        }
    }

    private void terminate() {
        findings.add(Finding.TERMINATED);
        close();
    }

    private void unexpectedTool() {
        findings.add(Finding.UNEXPECTED_TOOL);
        if (closed) findings.add(Finding.AFTER_CLOSE);
    }

    private static boolean forbiddenTool(String type) {
        return switch (type) {
            case "mcpToolCall", "dynamicToolCall", "webSearch", "collabAgentToolCall", "subAgentActivity",
                    "imageView", "imageGeneration" -> true;
            default -> false;
        };
    }

    private void resolve(JsonNode id) {
        if (!validId(id)) {
            findings.add(Finding.MALFORMED);
            if (closed) findings.add(Finding.AFTER_CLOSE);
            return;
        }
        String key = hash(id.toString());
        Entry entry = entries.get(key);
        if (entry == null) {
            findings.add(Finding.UNMATCHED_RESOLUTION);
            if (closed) findings.add(Finding.AFTER_CLOSE);
        } else if (!closed) {
            entries.put(key, new Entry(entry.target(), entry.action(), entry.startedAtMs(),
                    entry.callbackHash(), true, entry.outcome()));
        }
    }

    private void completed(JsonNode item, JsonNode completedAt) {
        String type = item.path("type").asText("");
        Action action = switch (type) {
            case "commandExecution" -> Action.COMMAND;
            case "fileChange" -> Action.FILE_CHANGE;
            default -> Action.UNKNOWN;
        };
        if (action == Action.UNKNOWN) {
            if (forbiddenTool(type)) unexpectedTool();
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
            // A reported process exit contradicts refusal even if the repeated item still says declined.
            boolean declined = "declined".equals(item.path("status").textValue())
                    && !(action == Action.COMMAND && item.hasNonNull("exitCode"));
            if (declined && closed) continue;
            if (completedAt != null && (!integer(completedAt) || completedAt.longValue() < entry.startedAtMs())) {
                findings.add(Finding.MALFORMED);
                if (declined) continue;
            }
            if (!declined) {
                findings.add(Finding.CONFLICT);
                if (closed) findings.add(Finding.AFTER_CLOSE);
            }
            Outcome result = declined && entry.outcome() != Outcome.CONFLICT ? Outcome.DECLINED : Outcome.CONFLICT;
            row.setValue(new Entry(entry.target(), action, entry.startedAtMs(), entry.callbackHash(),
                    entry.resolved(), result));
        }
        if (!matched) unexpectedTool();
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
        // Bind the turn to this session even when the report has no request targets.
        return new Report(scope, hash(threadId), hash(sessionId + "\n" + turnId), closed,
                new ArrayList<>(entries.values()), new ArrayList<>(reviews.values()), findings);
    }

    /** Check a final audit snapshot against this attempt, including any contradictions observed since capture. */
    public synchronized boolean isCurrent(Report receipt) {
        return closed && receipt != null && !receipt.needsReview() && report().equals(receipt);
    }

    /** Revoke the local session irreversibly. Late requests continue to receive refusals. */
    @Override
    public synchronized void close() {
        closed = true;
    }
}
