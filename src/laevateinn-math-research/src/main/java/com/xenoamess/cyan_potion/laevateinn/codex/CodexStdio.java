package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Serial requests, with an independent event stream so cancellation works while awaiting completion. */
final class CodexStdio implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JsonNode EOF = MissingNode.getInstance();
    private static final Set<String> EVENTS = Set.of("item/agentMessage/delta", "item/completed", "turn/completed", "error");

    private final LinkedBlockingQueue<JsonNode> replies = new LinkedBlockingQueue<>(2);
    private final LinkedBlockingQueue<JsonNode> events = new LinkedBlockingQueue<>(8192);
    private final BufferedWriter output;
    private final Process process;
    private final Object shutdown = new Object();
    private int nextId;

    CodexStdio(Process process) {
        this.process = process;
        output = process.outputWriter(StandardCharsets.UTF_8);
        Thread.startVirtualThread(() -> read(process.inputReader(StandardCharsets.UTF_8)));
    }

    private void read(BufferedReader input) {
        try (input) {
            String line;
            while ((line = input.readLine()) != null) {
                JsonNode message = JSON.readTree(line);
                String method = message.path("method").asText();
                if (message.has("id")) {
                    if (message.has("method")) {
                        decline(message.get("id"), method);
                    } else {
                        replies.add(message);
                    }
                } else if (EVENTS.contains(method)) {
                    events.add(message);
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Do not propagate untrusted frames, server diagnostics, or credentials to client logs.
        } finally {
            replies.offer(EOF);
            events.offer(EOF);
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
        synchronized (output) {
            output.write(JSON.writeValueAsString(frame));
            output.write('\n');
            output.flush();
        }
    }

    synchronized JsonNode request(String method, Map<String, ?> params) throws IOException {
        int id = ++nextId;
        send(Map.of("id", id, "method", method, "params", params));
        JsonNode reply = receive(replies, Duration.ofSeconds(30).toNanos());
        if (!reply.path("id").isIntegralNumber() || reply.path("id").asLong() != id
                || reply.has("error") || !reply.path("result").isObject()) {
            throw new IOException("Codex rejected " + method + " (" + reply.path("error").path("code").asInt() + ")");
        }
        return reply.get("result");
    }

    JsonNode event(long nanos) throws IOException {
        return receive(events, nanos);
    }

    private JsonNode receive(LinkedBlockingQueue<JsonNode> queue, long nanos) throws IOException {
        try {
            JsonNode frame = nanos > 0 ? queue.poll(nanos, TimeUnit.NANOSECONDS) : null;
            if (frame == null || frame == EOF) {
                close();
                throw new IOException(frame == null ? "Codex timed out" : "Codex disconnected");
            }
            return frame;
        } catch (InterruptedException interrupted) {
            close();
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Codex wait interrupted");
        }
    }

    @Override
    public void close() {
        // request() can be blocked on the reply queue. Never wait for its monitor to cancel.
        synchronized (shutdown) {
            if (!process.isAlive()) return;
            var children = new HashSet<ProcessHandle>();
            collectChildren(children);
            boolean interrupted = Thread.interrupted();
            try {
                // EOF lets app-server flush and release its local SQLite files. A busy pipe
                // writer must not prevent the timeout from enforcing process termination.
                Thread.startVirtualThread(() -> {
                    try {
                        output.close();
                    } catch (IOException ignored) {
                        // Already disconnected.
                    }
                });
                try {
                    process.waitFor(Duration.ofSeconds(1));
                } catch (InterruptedException stop) {
                    interrupted = true;
                }
                if (process.isAlive()) collectChildren(children);
                children.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
                if (process.isAlive()) process.destroyForcibly();
                // Destruction on Windows is asynchronous. Wait before allowing the caller to
                // reclaim this session's directories, even when closing from a cancelled task.
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                while (process.isAlive() || children.stream().anyMatch(ProcessHandle::isAlive)) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) throw new IllegalStateException("Codex shutdown timed out");
                    try {
                        if (process.isAlive()) process.waitFor(remaining, TimeUnit.NANOSECONDS);
                        else Thread.sleep(10);
                    } catch (InterruptedException stop) {
                        interrupted = true;
                    }
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    private void collectChildren(Set<ProcessHandle> children) {
        try (var owned = process.descendants()) {
            owned.forEach(children::add);
        } catch (UnsupportedOperationException ignored) {
            // Process implementations with no OS handle only provide the parent lifetime.
        }
    }
}
