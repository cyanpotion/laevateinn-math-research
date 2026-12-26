package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Serial requests, with an independent event stream so cancellation works while awaiting completion. */
final class CodexStdio implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    // Replies and notifications are consumed on separate threads. Retain their original wire order.
    record Frame(long sequence, JsonNode body) {}

    private static final Frame EOF = new Frame(0, null);
    private static final Set<String> EVENTS = Set.of("item/agentMessage/delta", "item/completed", "turn/completed", "error");

    private final LinkedBlockingQueue<Frame> replies = new LinkedBlockingQueue<>(2);
    private final LinkedBlockingQueue<Frame> events = new LinkedBlockingQueue<>(8192);
    private final BufferedWriter output;
    private final Process process;
    private final long requestTimeout;
    private final Object shutdown = new Object();
    private volatile boolean disconnected;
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

    private void read(BufferedReader input) {
        try (input) {
            String line;
            long sequence = 0;
            while ((line = input.readLine()) != null) {
                JsonNode message = JSON.readTree(line);
                String method = message.path("method").asText();
                if (message.has("id")) {
                    if (message.has("method")) {
                        decline(message.get("id"), method);
                    } else {
                        replies.add(new Frame(++sequence, message));
                    }
                } else if (EVENTS.contains(method)) {
                    events.add(new Frame(++sequence, message));
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Do not propagate untrusted frames, server diagnostics, or credentials to client logs.
        } finally {
            close();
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
            close();
            throw new IOException("Codex write failed or timed out");
        }
    }

    JsonNode request(String method, Map<String, ?> params) throws IOException {
        return requestFrame(method, params).body();
    }

    synchronized Frame requestFrame(String method, Map<String, ?> params) throws IOException {
        int id = ++nextId;
        long deadline = System.nanoTime() + requestTimeout;
        send(Map.of("id", id, "method", method, "params", params));
        Frame frame = receive(replies, deadline - System.nanoTime());
        JsonNode reply = frame.body();
        if (!reply.path("id").isIntegralNumber() || reply.path("id").asLong() != id
                || reply.has("error") || !reply.path("result").isObject()) {
            throw new IOException("Codex rejected " + method + " (" + reply.path("error").path("code").asInt() + ")");
        }
        return new Frame(frame.sequence(), reply.get("result"));
    }

    Frame event(long nanos) throws IOException {
        return receive(events, nanos);
    }

    private Frame receive(LinkedBlockingQueue<Frame> queue, long nanos) throws IOException {
        try {
            if (disconnected && queue.isEmpty()) throw new IOException("Codex disconnected");
            Frame frame = nanos > 0 ? queue.poll(nanos, TimeUnit.NANOSECONDS) : null;
            if (frame == null || frame == EOF) {
                close();
                throw new IOException(frame == null ? "Codex timed out" : "Codex disconnected");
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
        // request() can be blocked on the reply queue. Never wait for its monitor to cancel.
        synchronized (shutdown) {
            if (disconnected) return;
            disconnected = true;
            replies.offer(EOF);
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
