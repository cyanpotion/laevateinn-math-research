package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Reason;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Stage;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Serialize writes, then route replies by request ID independently of the event stream. */
final class CodexStdio implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    // Replies and notifications are consumed on separate threads. Retain their original wire order.
    record Frame(long sequence, JsonNode body) {
        @Override public String toString() { return "Codex frame " + sequence; }
    }

    private static final Frame EOF = new Frame(0, null);
    static final String RATE_LIMITS = "account/rateLimits/updated";
    private static final Set<String> EVENTS = Set.of("item/started", "item/agentMessage/delta", "item/completed",
            "turn/completed", "error", "item/autoApprovalReview/completed", "item/commandExecution/outputDelta",
            "item/commandExecution/terminalInteraction", "item/fileChange/outputDelta", "item/fileChange/patchUpdated",
            "item/mcpToolCall/progress", "thread/tokenUsage/updated");

    private final Map<Integer, LinkedBlockingQueue<Frame>> pending = new HashMap<>();
    private final LinkedBlockingQueue<Frame> events = new LinkedBlockingQueue<>(8192);
    private final BufferedWriter output;
    private final Process process;
    private final long requestTimeout;
    private final Object shutdown = new Object();
    private volatile Reason disconnected;
    private volatile boolean watchRateLimits;
    private int nextId;

    CodexStdio(Process process) {
        this(process, Duration.ofSeconds(30));
    }

    CodexStdio(Process process, Duration timeout) {
        requestTimeout = timeout.toNanos();
        this.process = process;
        output = process.outputWriter(StandardCharsets.UTF_8);
        Thread.startVirtualThread(() -> read(process.inputReader(StandardCharsets.UTF_8)));
    }

    void enableRateLimits() {
        watchRateLimits = true;
    }

    // This optional 0.180.0 notification has only a rateLimits payload and an optional envelope timestamp.
    private boolean rateUpdate(String method, JsonNode message) {
        if (!watchRateLimits || !RATE_LIMITS.equals(method)) return false;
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
                JsonNode message = JSON.readTree(line);
                if (!message.isObject() || (!message.has("id") && !message.path("method").isTextual())) {
                    reason = Reason.MALFORMED;
                    break;
                }
                String method = message.path("method").asText();
                if (message.has("id")) {
                    if (message.has("method")) {
                        decline(message.get("id"), method);
                    } else if (!dispatch(new Frame(++sequence, message))) {
                        reason = Reason.MISMATCH;
                        break;
                    }
                } else if (EVENTS.contains(method) || rateUpdate(method, message)) {
                    if (!events.offer(new Frame(++sequence, message))) {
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
            var receiver = pending.remove(id.intValue());
            return receiver != null && receiver.offer(frame);
        }
    }

    private void decline(JsonNode id, String method) throws IOException {
        switch (method) {
            case "item/commandExecution/requestApproval", "item/fileChange/requestApproval" ->
                    send(Map.of("id", id, "result", Map.of("decision", "decline")));
            case "item/permissions/requestApproval" ->
                    send(Map.of("id", id, "result", Map.of("permissions", Map.of(), "scope", "turn")));
            default -> send(Map.of("id", id, "error", Map.of("code", -32601, "message", "Unsupported request")));
        }
    }

    void send(Map<String, ?> frame) throws IOException {
        // Native pipe writes may block even after the caller is interrupted.
        var write = new FutureTask<Void>(() -> {
            synchronized (output) {
                if (disconnected != null) throw new CodexExchangeException(Stage.WRITE, disconnected);
                output.write(JSON.writeValueAsString(frame));
                output.write('\n');
                output.flush();
            }
            return null;
        });
        Thread.startVirtualThread(write);
        try {
            write.get(requestTimeout, TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            close();
            throw new InterruptedIOException("Codex send interrupted");
        } catch (ExecutionException | TimeoutException failure) {
            if (disconnected != null) throw new CodexExchangeException(Stage.WRITE, disconnected);
            Reason reason = failure instanceof TimeoutException ? Reason.DEADLINE : Reason.WRITE_FAILED;
            close(reason);
            throw new CodexExchangeException(Stage.WRITE, reason);
        }
    }

    JsonNode request(String method, Map<String, ?> params) throws IOException {
        return requestFrame(method, params).body();
    }

    Frame requestFrame(String method, Map<String, ?> params) throws IOException {
        var receiver = new LinkedBlockingQueue<Frame>(1);
        long deadline = System.nanoTime() + requestTimeout;
        synchronized (this) {
            int id = ++nextId;
            var request = Map.of("id", id, "method", method, "params", params);
            synchronized (shutdown) {
                if (disconnected != null) throw new CodexExchangeException(Stage.WRITE, disconnected);
                pending.put(id, receiver);
            }
            send(request);
        }
        // In particular, turn/interrupt must not wait for a prior turn/steer to be acknowledged.
        Frame frame = receive(receiver, deadline - System.nanoTime(), Stage.REPLY);
        JsonNode reply = frame.body();
        JsonNode error = reply.path("error");
        if (!reply.has("result") && error.path("code").isIntegralNumber() && error.path("message").isTextual()) {
            throw new CodexExchangeException(Stage.REPLY, Reason.REJECTED);
        }
        if (reply.has("error") || !reply.path("result").isObject()) {
            close(Reason.MALFORMED);
            throw new CodexExchangeException(Stage.REPLY, Reason.MALFORMED);
        }
        return new Frame(frame.sequence(), reply.get("result"));
    }

    Frame event(long nanos) throws IOException {
        return receive(events, nanos, Stage.COMPLETION);
    }

    private Frame receive(LinkedBlockingQueue<Frame> queue, long nanos, Stage stage) throws IOException {
        try {
            if (disconnected != null && queue.isEmpty()) throw new CodexExchangeException(stage, disconnected);
            Frame frame = nanos > 0 ? queue.poll(nanos, TimeUnit.NANOSECONDS) : null;
            if (frame == EOF) throw new CodexExchangeException(stage, disconnected);
            if (frame == null) {
                close(Reason.DEADLINE);
                throw new CodexExchangeException(stage, Reason.DEADLINE);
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
            disconnected = reason;
            pending.values().forEach(receiver -> receiver.offer(EOF));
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
