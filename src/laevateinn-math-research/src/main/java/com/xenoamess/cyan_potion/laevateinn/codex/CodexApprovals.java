package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Card;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Guard;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Status;
import com.xenoamess.cyan_potion.laevateinn.codexaudit.NativeToolProtocol;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Player decisions are scoped to one live thread, turn, operation and RPC. No session approvals. */
public final class CodexApprovals implements AutoCloseable {
    public enum Decision { APPROVE_ONCE, DECLINE, CANCEL }
    public enum Kind { COMMAND, FILE_CHANGE, PERMISSIONS, NETWORK, WRITE_STDIN, HUMAN_COMMAND }

    /** Only an explicitly enabled chat or writer may opt in. Ordinary question listeners cannot. */
    public interface Display extends Consumer<Card> {
        default boolean enabled() { return true; }
        default void watch(Runnable stop) { }
        default void unwatch(Runnable stop) { }
    }

    /** Thread-wide capabilities are fixed at startup. Revoking the switch terminates the native child. */
    static final class Access {
        private final Runnable stop;
        private volatile Display owner;
        Access(Runnable stop) { this.stop = stop; }

        boolean open(Consumer<Card> display, Guard guard) throws IOException {
            if (!(display instanceof Display next) || guard == null || !next.enabled()) return false;
            owner = next;
            next.watch(stop);
            if (owner != next || !next.enabled()) {
                next.unwatch(stop);
                throw new IOException("Native tool authorization expired");
            }
            return true;
        }

        boolean enabled(Consumer<Card> display, Guard guard) {
            var current = owner;
            return current != null && guard != null && current.enabled()
                    && display instanceof Display next && next.enabled();
        }

        boolean verify(Consumer<Card> display, Guard guard) throws IOException {
            if (owner == null) return false;
            if (enabled(display, guard)) return true;
            stop.run();
            throw new IOException("Native tool authorization expired");
        }

        void close() {
            var current = owner;
            owner = null;
            if (current != null) current.unwatch(stop);
        }
    }

    @FunctionalInterface private interface Reply {
        void submit(Prompt prompt, Decision decision) throws IOException;
    }

    /** Sensitive details are for the local review panel alone. Never put them in history or automation. */
    public static final class Prompt {
        private final UUID id = UUID.randomUUID();
        private final Kind kind;
        private final AtomicReference<Status> status = new AtomicReference<>(Status.OPEN);
        private volatile String details;
        private volatile Reply reply;

        private Prompt(CodexApprovalRequest request, Reply reply) {
            kind = request.kind();
            details = request.details();
            this.reply = reply;
        }

        public UUID id() { return id; }
        public Kind kind() { return kind; }
        public String details() { return details; }
        public String scope() { return kind == Kind.PERMISSIONS ? "turn" : "once"; }
        public Status status() { return status.get(); }
        public boolean approvable() { return !details.isEmpty() && status() == Status.OPEN; }

        /** Submit on a worker thread. A successful return confirms only the reply write. */
        public boolean respond(Decision decision) {
            var send = reply;
            if (decision == null || send == null || decision == Decision.APPROVE_ONCE && !approvable()
                    || !status.compareAndSet(Status.OPEN, Status.SENDING)) return false;
            try {
                send.submit(this, decision);
                return status() == Status.SENT || status() == Status.DISMISSED;
            } catch (IOException | RuntimeException unavailable) {
                status.compareAndSet(Status.SENDING, Status.UNCERTAIN);
                return false;
            } finally {
                details = "";
                reply = null;
            }
        }

        private void expire() {
            details = "";
            reply = null;
            status.compareAndSet(Status.OPEN, Status.EXPIRED);
            status.compareAndSet(Status.SENDING, Status.EXPIRED);
        }

        @Override public String toString() { return "Codex approval " + kind + " " + status(); }
    }

    private final CodexStdio rpc;
    private final CodexQuestions questions;
    private final Consumer<Card> display;
    private final Guard guard;
    private final Access access;
    private final BooleanSupplier active;
    private final String thread, turn;
    private final Map<JsonNode, JsonNode> received = new ConcurrentHashMap<>();
    private final Map<JsonNode, Prompt> pending = new HashMap<>();
    private final Map<String, JsonNode> previews = new HashMap<>();
    private final CodexTurnPermissions permissions = new CodexTurnPermissions();
    private final Set<String> started = new HashSet<>(), approved = new HashSet<>(), blocked = new HashSet<>();
    private final Set<String> completed = new HashSet<>();
    private final Set<String> retired = new HashSet<>();
    private volatile boolean closed;

    CodexApprovals(CodexStdio rpc, CodexQuestions questions, Access access, Consumer<Card> display, Guard guard,
                   String thread, String turn, BooleanSupplier active) {
        this.rpc = rpc;
        this.questions = questions;
        this.display = display;
        this.guard = guard;
        this.access = access;
        this.active = active;
        this.thread = thread;
        this.turn = turn;
    }

    private boolean live() {
        return !closed && rpc.connected() && !rpc.nativeAccountChanged() && access.enabled(display, guard)
                && active.getAsBoolean();
    }

    private static String target(String method, String item) {
        return switch (method) {
            case CodexApprovalRequest.FILE, CodexApprovalRequest.OLD_FILE -> "fileChange/" + item;
            case CodexApprovalRequest.PERMISSIONS -> "permissions/" + item;
            default -> "commandExecution/" + item;
        };
    }

    private static String target(JsonNode item) {
        return item.path("type").textValue() + "/" + item.path("id").textValue();
    }

    void request(JsonNode event, boolean acknowledged) throws IOException {
        var id = event.path("id");
        var params = event.path("params");
        var method = event.path("method").textValue();
        var previous = received.putIfAbsent(id, event);
        if (previous != null) {
            if (!previous.equals(event)) throw new IOException("Conflicting native approval callbacks");
            return;
        }
        if (!questions.reserveApproval(id)) throw new IOException("Reused native callback ID");
        if (!live()) throw new IOException("Native approval expired");
        if (!acknowledged || !CodexApprovalRequest.matches(method, params, thread, turn)) {
            decline(id, method);
            return;
        }
        String item = CodexApprovalRequest.item(method, params);
        String key = target(method, item);
        var request = CodexApprovalRequest.parse(method, params, previews.get(item));
        synchronized (this) {
            if (request == null || request.kind() != Kind.NETWORK && request.kind() != Kind.WRITE_STDIN)
                blocked.add(key);
        }
        if (retired.contains(key) || request == null || !CodexAppServer.visibleProgress(params)) {
            decline(id, method);
            return;
        }
        var prompt = new Prompt(request, (source, decision) -> submit(id, source, request, decision));
        synchronized (this) {
            pending.put(id, prompt);
            rpc.questionPending(id, true);
        }
        try {
            guard.checked(() -> {
                if (!live()) throw new IOException("Native approval expired");
                display.accept(Card.approval(prompt));
            });
        } catch (IOException | RuntimeException unavailable) {
            synchronized (this) {
                expire(id);
            }
            // No reply after a revoked grant, even a decline could resume model inference.
            throw new IOException("Native approval unavailable");
        }
    }

    private void decline(JsonNode id, String method) throws IOException {
        guard.checked(() -> {
            if (!live()) throw new IOException("Native approval expired");
            rpc.send(NativeToolProtocol.decline(id, method));
        });
    }

    private void submit(JsonNode id, Prompt prompt, CodexApprovalRequest request, Decision decision) throws IOException {
        try {
            guard.checked(() -> {
                synchronized (this) {
                    if (pending.get(id) != prompt || prompt.status() != Status.SENDING || !live()) {
                        prompt.expire();
                        throw new IOException("Native approval expired");
                    }
                    rpc.send(request.reply(id, decision));
                    String key = target(request.method(), request.item());
                    if (decision == Decision.APPROVE_ONCE && request.kind() == Kind.PERMISSIONS)
                        permissions.granted(received.get(id).path("params"), request.permissions());
                    if (decision == Decision.APPROVE_ONCE && (request.kind() == Kind.COMMAND
                            || request.kind() == Kind.FILE_CHANGE || request.kind() == Kind.HUMAN_COMMAND)) {
                        blocked.remove(key);
                        approved.add(key);
                    }
                    prompt.status.set(decision == Decision.APPROVE_ONCE ? Status.SENT : Status.DISMISSED);
                    pending.remove(id);
                    rpc.questionPending(id, false);
                }
            });
        } finally {
            synchronized (this) {
                // If authority expired before the write, stop the native child. A refusal could itself
                // trigger a new inference. A server-resolved callback is already retired.
                if (pending.remove(id) != null) {
                    rpc.questionPending(id, false);
                    if (rpc.connected()) {
                        prompt.expire();
                        rpc.close();
                    }
                }
            }
        }
    }

    synchronized void resolved(JsonNode params) {
        if (!thread.equals(params.path("threadId").textValue())
                || params.has("turnId") && !turn.equals(params.path("turnId").textValue())) return;
        expire(params.path("requestId"));
    }

    private void expire(JsonNode id) {
        var prompt = pending.remove(id);
        if (prompt != null) {
            prompt.expire();
            rpc.questionPending(id, false);
        }
    }

    synchronized void retry() {
        Set.copyOf(pending.keySet()).forEach(this::expire);
        previews.clear();
        started.clear();
        approved.clear();
    }

    void preview(String id, JsonNode changes) {
        if (!rpc.approvalRequests || id == null || id.isBlank()) return;
        Set<JsonNode> stale = replacePreview(id, changes);
        // The player guard can take the account lock. Never acquire it while holding the reply monitor.
        try {
            for (var key : stale) decline(key, CodexApprovalRequest.FILE);
        } catch (IOException | RuntimeException failed) {
            rpc.close();
        }
    }

    private synchronized Set<JsonNode> replacePreview(String id, JsonNode changes) {
        var previous = previews.put(id, changes);
        if (permissions.covers(changes)) started.add("fileChange/" + id);
        else started.remove("fileChange/" + id);
        if (previous == null || previous.equals(changes)) return Set.of();
        approved.remove("fileChange/" + id);
        var stale = new HashSet<JsonNode>();
        for (var key : Set.copyOf(pending.keySet())) {
            var event = received.get(key);
            if (CodexApprovalRequest.FILE.equals(event.path("method").textValue())
                    && id.equals(event.at("/params/itemId").textValue())) {
                // A changed proposal requires a new request and a fresh player decision.
                expire(key);
                stale.add(key);
            }
        }
        return stale;
    }

    void start(JsonNode item) {
        if (!rpc.approvalRequests) return;
        if ("fileChange".equals(item.path("type").textValue())) preview(item.path("id").textValue(), item.path("changes"));
        else if (item.path("command").isTextual() && !item.path("command").textValue().isBlank()
                && item.path("cwd").isTextual() && !item.path("cwd").textValue().isBlank()) started.add(target(item));
    }

    synchronized boolean permits(String type, String id) {
        if (!rpc.approvalRequests || id == null || id.isBlank() || !live()) return false;
        String key = type + "/" + id;
        // Under "untrusted" the stock client can execute a trusted read without a callback.
        // Any actual approval request supersedes that path until a fresh affirmative response.
        return !blocked.contains(key) && (approved.contains(key) || started.contains(key));
    }

    synchronized boolean permits(JsonNode item) {
        String type = item.path("type").textValue();
        String id = item.path("id").textValue();
        if (!permits(type, id)) return false;
        if (!"fileChange".equals(type) || !item.hasNonNull("changes")) return true;
        // A reported move has both a source and a destination. Check both against the turn grant.
        var preview = previews.get(id);
        return approved.contains(target(item)) && (preview == null || preview.equals(item.path("changes")))
                || permissions.covers(item.path("changes"));
    }

    synchronized boolean completed(JsonNode item) {
        String type = item.path("type").asText("");
        if (!rpc.approvalRequests || !("fileChange".equals(type) || "commandExecution".equals(type))) return false;
        String key = target(item);
        if (NativeToolProtocol.declined(item)) blocked.add(key);
        if (retired.add(key)) {
            for (var id : Set.copyOf(pending.keySet())) {
                var event = received.get(id);
                String method = event.path("method").textValue();
                if (key.equals(target(method, CodexApprovalRequest.item(method, event.path("params"))))) expire(id);
            }
        }
        return ("completed".equals(item.path("status").textValue()) || NativeToolProtocol.executionResult(item))
                && permits(type, item.path("id").textValue()) && completed.add(target(item));
    }

    @Override public synchronized void close() {
        closed = true;
        rpc.approvalRequests = false;
        retry();
        received.clear();
    }
}
