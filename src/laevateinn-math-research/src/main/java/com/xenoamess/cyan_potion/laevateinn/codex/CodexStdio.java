package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Reason;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Stage;
import com.xenoamess.cyan_potion.laevateinn.codexaudit.NativeToolProtocol;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;

/** Serialize writes, then route replies by request ID independently of the event stream. */
final class CodexStdio implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final ObjectReader STANDARD = JSON.reader(), RESEARCH = ResearchTools.stageReader(JSON);
    // Replies and notifications are consumed on separate threads. Retain their original wire order.
    record Frame(long sequence, JsonNode body, CodexThreadHistory.Notice history) {
        Frame(long sequence, JsonNode body) { this(sequence, body, null); }

        @Override public String toString() { return "Codex frame " + sequence; }
    }

    private static final Frame EOF = new Frame(0, null);
    static final String RATE_LIMITS = "account/rateLimits/updated";
    static final String THREAD_STATUS = "thread/status/changed";
    static final String RAW_COMPLETED = "rawResponse/completed";
    private static final Set<String> EVENTS = Set.of("item/started", "item/agentMessage/delta", "item/completed",
            "turn/started", "turn/completed", "error", THREAD_STATUS, RAW_COMPLETED,
            CodexMcp.PROGRESS, CodexMcp.OAUTH, CodexMcp.STARTUP, CodexMcp.STREAM, "thread/tokenUsage/updated",
            CodexDrawSummaries.PART, CodexDrawSummaries.DELTA);

    // A terminal event may be consumed before the sender resumes. Publish a matching
    // receipt or explicit refusal on the reader thread, before it queues any later notifications.
    static final class Reply {
        private final LinkedBlockingQueue<Frame> receiver = new LinkedBlockingQueue<>(1);
        private String method;
        private volatile Frame result;
        private CodexRpcError error;
        private volatile long refusedAt;

        Frame result() { return result; }
        long refusedAt() { return refusedAt; }
    }

    final CodexThreadHistory history = new CodexThreadHistory();
    private final Map<Integer, Reply> pending = new HashMap<>();
    static final int EVENT_CAPACITY = 8192;
    private final LinkedBlockingQueue<Frame> events = new LinkedBlockingQueue<>(EVENT_CAPACITY);
    final CodexRealtime.Control remote = new CodexRealtime.Control();
    volatile CodexRealtime realtime;
    private final BufferedWriter output;
    private final Process process;
    private final long requestTimeout;
    private final LongSupplier progressClock;
    private volatile TurnProgress progress;
    private final Object shutdown = new Object();
    private volatile Reason disconnected;
    final CodexDeviceLogin.Pending deviceLogin = new CodexDeviceLogin.Pending();
    private volatile boolean watchRateLimits;
    private volatile boolean nativeAccountChanged;
    private volatile boolean chatCitations;
    volatile boolean approvalRequests;
    volatile boolean agentWait;
    private volatile CodexResearchTools researchTools;
    private volatile ObjectReader reader = STANDARD;
    private int nextId;

    CodexStdio(Process process) {
        this(process, Duration.ofSeconds(30));
    }

    CodexStdio(Process process, Duration timeout) {
        this(process, timeout, System::nanoTime);
    }

    CodexStdio(Process process, Duration timeout, LongSupplier progressClock) {
        requestTimeout = timeout.toNanos();
        this.progressClock = progressClock;
        this.process = process;
        output = process.outputWriter(StandardCharsets.UTF_8);
        Thread.startVirtualThread(() -> read(process.inputReader(StandardCharsets.UTF_8)));
    }

    void enableChatCitations() { chatCitations = true; }

    void enableStageReply() { reader = RESEARCH; }

    void enableResearchTools(CodexResearchTools tools) {
        if (tools.proofInventory()) enableStageReply();
        researchTools = tools;
    }

    private boolean rawEvent(JsonNode message) {
        var item = message.path("params").path("item");
        return "web_search_call".equals(item.path("type").textValue())
                || chatCitations && "message".equals(item.path("type").textValue())
                && "assistant".equals(item.path("role").textValue());
    }

    boolean nativeAccountChanged() { return nativeAccountChanged; }

    void enableRateLimits() {
        watchRateLimits = true;
    }

    boolean connected() {
        return disconnected == null && process.isAlive() && !history.retired();
    }

    void requireConnected() throws CodexExchangeException {
        if (connected()) return;
        // If shutdown already started, its recorded cause takes precedence over our own process cleanup.
        var reason = disconnected;
        throw new CodexExchangeException(Stage.COMPLETION, reason == null ? Reason.PROCESS_EXITED : reason);
    }

    // This optional 0.180.0 notification has only a rateLimits payload and an optional envelope timestamp.
    private boolean rateUpdate(String method, JsonNode message) {
        if (!watchRateLimits || nativeAccountChanged || !RATE_LIMITS.equals(method)) return false;
        var params = message.path("params");
        return (message.size() == 2 || message.size() == 3 && message.path("emittedAtMs").isIntegralNumber())
                && params.size() == 1 && params.path("rateLimits").isObject();
    }

    private void read(BufferedReader input) {
        Reason reason = Reason.DISCONNECTED;
        try (input) {
            String line;
            long sequence = 0;
            while ((line = input.readLine()) != null && disconnected == null) {
                JsonNode message = reader.readTree(line);
                if (!message.isObject() || (!message.has("id") && !message.path("method").isTextual())) {
                    reason = Reason.MALFORMED;
                    break;
                }
                String method = message.path("method").asText();
                if (message.has("id") && message.has("method") && !NativeToolProtocol.validId(message.path("id"))) {
                    // These two startup requests have an explicit invalid-ID reply and never mutate the turn.
                    if (CodexServiceActivity.handles(method, true)) {
                        send(CodexServiceActivity.unavailable(method, message.get("id")));
                        continue;
                    }
                    reason = Reason.MALFORMED;
                    break;
                }
                if (CodexServiceActivity.handles(method, message.has("id"))) {
                    var params = message.path("params");
                    if (!message.has("id") && deviceLogin.handle(method, params)) continue;
                    if (message.has("id")) send(CodexServiceActivity.unavailable(method, message.get("id")));
                    if (CodexServiceActivity.identityChanged(method, params)) nativeAccountChanged = true;
                    var notice = CodexServiceActivity.project(method, params);
                    if (notice != null && !events.offer(new Frame(++sequence, notice))) {
                        reason = Reason.OVERFLOW;
                        break;
                    }
                    continue;
                }
                // An opted-in function call must be checked against the acknowledged turn by its
                // consumer. Never wait for a tool here, or interrupt and steer replies will deadlock.
                if (message.has("id") && CodexMcp.REQUEST.equals(method) && !message.at("/params/turnId").isTextual()) {
                    // Startup can be waiting on us before any turn exists. No player grant can apply.
                    CodexMcp.cancel(this, message.get("id"));
                } else if (message.has("id") && (CodexMcp.REQUEST.equals(method) || CodexQuestions.request(method)
                        || approvalRequests && CodexApprovalRequest.handles(method)
                        || researchTools != null && CodexResearchTools.CALL.equals(method))) {
                    if (!events.offer(new Frame(++sequence, message))) {
                        reason = Reason.OVERFLOW;
                        break;
                    }
                } else if (message.has("id")) {
                    if (message.has("method")) {
                        decline(message.get("id"), method);
                    } else if (!dispatch(new Frame(++sequence, message))) {
                        reason = Reason.MISMATCH;
                        break;
                    }
                } else if ("remoteControl/status/changed".equals(method)) {
                    remote.observe(++sequence, message.path("params"));
                } else if (realtime != null && realtime.observe(method, message.path("params"))) {
                    // The dedicated realtime consumer owns this thread's notifications.
                } else {
                    var notice = history.observe(sequence + 1, method, message.path("params"));
                    if (notice == null && !EVENTS.contains(method) && !rateUpdate(method, message)
                            && !CodexToolActivity.subscribed(method) && !CodexPlans.subscribed(method)
                            && !CodexExtensions.subscribed(method, message) && !CodexQuestions.RESOLVED.equals(method)
                            && !("rawResponseItem/completed".equals(method) && rawEvent(message))) continue;
                    // Keep titles, file paths, snippets and suggestions out of the event queue.
                    var body = notice == null ? message : JSON.createObjectNode().put("method", method);
                    if (!events.offer(new Frame(++sequence, body, notice))) {
                        reason = Reason.OVERFLOW;
                        break;
                    }
                }
            }
        } catch (JsonProcessingException invalid) {
            reason = Reason.MALFORMED;
        } catch (IOException | RuntimeException ignored) {
            // Do not propagate untrusted frames, server diagnostics, or credentials to client logs.
        } finally {
            close(reason);
        }
    }

    private boolean dispatch(Frame frame) {
        JsonNode id = frame.body().path("id");
        if (!id.isIntegralNumber() || !id.canConvertToInt()) return false;
        synchronized (shutdown) {
            var reply = pending.remove(id.intValue());
            if (reply == null) return false;
            if (!frame.body().has("error") && frame.body().path("result").isObject()) {
                reply.result = new Frame(frame.sequence(), frame.body().get("result"));
            } else if (!frame.body().has("result")) {
                var error = frame.body().path("error");
                if (error.path("code").isIntegralNumber() && error.path("message").isTextual()) {
                    reply.error = CodexRpcError.classify(reply.method, error);
                    if (reply.error.refused()) reply.refusedAt = frame.sequence();
                }
            }
            history.replied(id.intValue(), reply.method, reply.result == null ? null : reply.result.body());
            // The sender needs only a wake-up. Do not retain the peer's error message or data on the receipt.
            return reply.receiver.offer(new Frame(frame.sequence(), null));
        }
    }

    private void decline(JsonNode id, String method) throws IOException {
        send(NativeToolProtocol.decline(id, method));
    }

    void send(Map<String, ?> frame) throws IOException {
        send(frame, System.nanoTime() + requestTimeout);
    }

    void send(Map<String, ?> frame, long deadline) throws IOException {
        long now = System.nanoTime();
        long writeDeadline = now + Math.min(requestTimeout, deadline - now);
        // Native pipe writes may block even after the caller is interrupted.
        var write = new FutureTask<Void>(() -> {
            synchronized (output) {
                if (disconnected != null) throw new CodexExchangeException(Stage.WRITE, disconnected);
                String line = JSON.writeValueAsString(frame);
                if (writeDeadline - System.nanoTime() <= 0) throw new TimeoutException();
                output.write(line);
                output.write('\n');
                output.flush();
            }
            return null;
        });
        Thread.startVirtualThread(write);
        try {
            write.get(writeDeadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            close();
            throw new InterruptedIOException("Codex send interrupted");
        } catch (ExecutionException | TimeoutException failure) {
            if (disconnected != null) throw new CodexExchangeException(Stage.WRITE, disconnected);
            Reason reason = failure instanceof TimeoutException || failure.getCause() instanceof TimeoutException
                    ? Reason.DEADLINE : Reason.WRITE_FAILED;
            close(reason);
            throw new CodexExchangeException(Stage.WRITE, disconnected);
        }
    }

    JsonNode request(String method, Map<String, ?> params) throws IOException {
        return requestFrame(method, params).body();
    }

    Frame requestFrame(String method, Map<String, ?> params) throws IOException {
        return requestFrame(method, params, new Reply());
    }

    Frame requestFrame(String method, Map<String, ?> params, Reply receipt) throws IOException {
        synchronized (this) {
            int id = ++nextId;
            var request = params == null ? Map.of("id", id, "method", method)
                    : Map.of("id", id, "method", method, "params", params);
            synchronized (shutdown) {
                if (disconnected != null) throw new CodexExchangeException(Stage.WRITE, disconnected);
                history.sending(id, method, params);
                receipt.method = method;
                pending.put(id, receipt);
            }
            send(request);
        }
        // A slow write has its own deadline. Start the reply wait after flushing and releasing
        // the writer so that a concurrent interrupt need not wait for a steer acknowledgement.
        receive(receipt.receiver, requestTimeout, Stage.REPLY);
        if (receipt.error != null) throw new CodexExchangeException(receipt.error);
        if (receipt.result == null) {
            close(Reason.MALFORMED);
            throw new CodexExchangeException(Stage.REPLY, Reason.MALFORMED);
        }
        if ("turn/start".equals(method) && params.get("threadId") instanceof String thread) {
            String turn = receipt.result.body().at("/turn/id").textValue();
            if (turn != null && !turn.isBlank()) progress = new TurnProgress(thread, turn, receipt.result.sequence());
        }
        return receipt.result;
    }

    // User deliberation is not network silence. Preserve the caller's own deadline.
    void questionPending(JsonNode id, boolean waiting) {
        var current = progress;
        if (current == null) return;
        if (waiting) current.questions.add(id);
        else if (current.questions.remove(id)) current.lastProgress = progressClock.getAsLong();
    }

    Frame event(long nanos) throws IOException {
        var current = progress;
        if (current == null || nanos <= 0) return receive(events, nanos, Stage.COMPLETION);
        var frame = receive(events, Math.min(nanos, current.remaining()), Stage.COMPLETION);
        current.observe(frame);
        return frame;
    }

    // Only the single event consumer advances this clock. Silence can span the native provider's
    // initial stream and five reconnects (300 seconds each), plus a local RPC interval for backoff.
    // This is independent of delivery, the caller's deadline and the time spent executing a tool.
    private final class TurnProgress {
        private static final long STREAM_WAITS = Duration.ofMinutes(5).multipliedBy(1 + 5).toNanos();
        private final String thread, turn;
        private final long acknowledgement;
        private final Set<String> seen = new HashSet<>();
        private final Set<JsonNode> questions = java.util.concurrent.ConcurrentHashMap.newKeySet();
        private volatile long lastProgress = progressClock.getAsLong();
        private long outputTokens;
        private String sleepId;
        private long sleepUntil;
        private boolean tool;
        private int buffered = -1;

        TurnProgress(String thread, String turn, long acknowledgement) {
            this.thread = thread;
            this.turn = turn;
            this.acknowledgement = acknowledgement;
        }

        long remaining() {
            if (!questions.isEmpty()) return Long.MAX_VALUE;
            long now = progressClock.getAsLong();
            if (tool) {
                // The consumer returns here only after handling the local call.
                tool = false;
                lastProgress = now;
            }
            // A native clock.sleep can outlast the stream idle timer. The caller's deadline,
            // process liveness checks and interrupt handling are still in force.
            long reference = sleepId != null && sleepUntil - lastProgress > 0 ? sleepUntil : lastProgress;
            long left = STREAM_WAITS + requestTimeout - (now - reference);
            if (left > 0) return left;
            // A terminal or a genuine update can already be waiting behind unrelated notifications.
            // Drain just this snapshot so a continuous heartbeat cannot keep extending the wait.
            if (buffered < 0) buffered = events.size();
            return buffered-- > 0 ? 1 : 0;
        }

        void observe(Frame frame) {
            var params = frame.body().path("params");
            if (frame.sequence() <= acknowledgement || !thread.equals(params.path("threadId").textValue())) return;
            String method = frame.body().path("method").asText();
            if ("turn/completed".equals(method) && turn.equals(params.at("/turn/id").textValue())) {
                progress = null;
                return;
            }
            if ("turn/started".equals(method)) {
                if (turn.equals(params.at("/turn/id").textValue())
                        && "inProgress".equals(params.at("/turn/status").textValue()) && seen.add(method)) renew();
                return;
            }
            if (!turn.equals(params.path("turnId").textValue())) return;
            boolean advanced = switch (method) {
                case "item/agentMessage/delta", CodexDrawSummaries.DELTA, CodexPlans.DELTA ->
                        params.path("delta").isTextual() && !params.path("delta").textValue().isBlank();
                case RAW_COMPLETED -> first(method, params.path("responseId"));
                case "item/started", "item/completed", "rawResponseItem/completed" ->
                        first(method, params.at("/item/id"));
                case CodexResearchTools.CALL -> {
                    tool = first(method, params.path("callId"));
                    yield tool;
                }
                case "thread/tokenUsage/updated" -> {
                    var count = params.at("/tokenUsage/total/outputTokens");
                    if (!count.isIntegralNumber() || !count.canConvertToLong() || count.longValue() <= outputTokens)
                        yield false;
                    outputTokens = count.longValue();
                    yield true;
                }
                default -> false;
            };
            if (sleepId != null && "error".equals(method) && params.path("willRetry").booleanValue()) {
                // A retry can interrupt a long wait without item/completed. Only the transition
                // out of that wait resets idle time, never a repeated retry notification.
                sleepId = null;
                renew();
            }
            if (advanced) {
                renew();
                if ("item/started".equals(method)) {
                    long millis = CodexExtensions.waitMillis(params.path("item"), thread, agentWait);
                    if (millis > 0 && !seen.contains("item/completed/" + params.at("/item/id").textValue())) {
                        sleepId = params.at("/item/id").textValue();
                        sleepUntil = lastProgress + TimeUnit.MILLISECONDS.toNanos(millis);
                    }
                } else if ("item/completed".equals(method) && sleepId != null
                        && sleepId.equals(params.at("/item/id").textValue())) {
                    sleepId = null;
                }
            }
        }

        private void renew() {
            lastProgress = progressClock.getAsLong();
            buffered = -1;
        }

        private boolean first(String method, JsonNode id) {
            return id.isTextual() && !id.textValue().isBlank() && seen.add(method + "/" + id.textValue());
        }
    }

    private Frame receive(LinkedBlockingQueue<Frame> queue, long nanos, Stage stage) throws IOException {
        try {
            if (disconnected != null && queue.isEmpty()) throw new CodexExchangeException(stage, disconnected);
            // A descendant can inherit stdout after the owned server exits. Check liveness
            // between waits without requiring a healthy but quiet stream to emit a heartbeat.
            long deadline = System.nanoTime() + nanos;
            Frame frame = null;
            while (nanos > 0) {
                long interval = requestTimeout > 0 ? Math.min(nanos, requestTimeout) : nanos;
                frame = queue.poll(interval, TimeUnit.NANOSECONDS);
                if (frame != null || !process.isAlive()) break;
                nanos = deadline - System.nanoTime();
                var current = progress;
                if (queue == events && current != null) nanos = Math.min(nanos, current.remaining());
            }
            if (frame == EOF) throw new CodexExchangeException(stage, disconnected);
            if (frame == null) {
                close(process.isAlive() ? Reason.DEADLINE : Reason.PROCESS_EXITED);
                throw new CodexExchangeException(stage, disconnected);
            }
            return frame;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            close();
            throw new InterruptedIOException("Codex wait interrupted");
        }
    }

    @Override
    public void close() {
        close(Reason.CLOSED);
    }

    private void close(Reason reason) {
        // Do not wait for a request that is blocked writing to the child.
        synchronized (shutdown) {
            if (disconnected != null) return;
            // EOF alone cannot prove an exit. Check before stop() can terminate a live child.
            disconnected = (reason == Reason.DISCONNECTED || reason == Reason.WRITE_FAILED) && !process.isAlive()
                    ? Reason.PROCESS_EXITED : reason;
            deviceLogin.close();
            if (realtime != null) realtime.disconnected();
            if (reason != Reason.CLOSED) history.disconnected();
            if (researchTools != null) researchTools.cancel();
            pending.values().forEach(reply -> reply.receiver.offer(EOF));
            pending.clear();
            if (reason == Reason.CLOSED) events.clear();
            events.offer(EOF);
            CodexProcess.stop(process, () -> {
                try {
                    output.close();
                } catch (IOException ignored) {
                    // Already disconnected.
                }
            });
        }
    }
}
