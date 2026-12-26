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
        process.destroy();
        if (process.isAlive()) {
            process.destroyForcibly();
        }
    }
}
