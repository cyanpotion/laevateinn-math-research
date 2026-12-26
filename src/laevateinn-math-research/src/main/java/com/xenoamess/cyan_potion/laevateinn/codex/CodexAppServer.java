package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * One isolated, text-only Codex conversation. Use a trusted native executable and a dedicated
 * application-owned state root per registration. Close before switching accounts or refreshing
 * a token. Thread history persists under the state root to permit resumption.
 */
public final class CodexAppServer implements AutoCloseable {
    /** Exact stable Codex release validated against the app-server protocol and sandbox settings. */
    public static final String REQUIRED_VERSION = "0.180.0";
    private static final String NAME = "Mathematical Days with Dr. Lævateinn";
    private final CodexStdio rpc;
    private final Path work;
    private String userAgent;
    private String threadId;
    private volatile String turnId;

    CodexAppServer(CodexStdio rpc, Path work) {
        this.rpc = rpc;
        this.work = work;
    }

    /** Verify the local handshake and configuration using a placeholder, without requesting inference. */
    public static String probe(Path executable, Path stateRoot) throws IOException {
        try (var server = open(executable, stateRoot, "unused-initialize-probe")) {
            return server.userAgent;
        }
    }

    /** Start with an app-authorized ChatGPT plan token. No Codex account or API key fallback. */
    public static CodexAppServer open(Path executable, Path stateRoot, String accessToken) throws IOException {
        var builder = CodexProcess.prepare(executable, stateRoot, accessToken);
        CodexProcess.checkVersion(builder);
        var rpc = new CodexStdio(builder.start());
        try {
            var server = new CodexAppServer(rpc, builder.directory().toPath());
            String version = Objects.requireNonNullElse(CodexAppServer.class.getPackage().getImplementationVersion(),
                    "0.167.3-SNAPSHOT");
            JsonNode result = rpc.request("initialize", Map.of("clientInfo",
                    Map.of("name", NAME, "title", NAME, "version", version)));
            server.userAgent = required(result, "userAgent");
            verifyUserAgent(server.userAgent);
            if (!Path.of(required(result, "codexHome")).equals(Path.of(builder.environment().get("CODEX_HOME")))) {
                throw new IOException("Codex used a different home");
            }
            rpc.send(Map.of("method", "initialized"));
            CodexProcess.verify(rpc.request("config/read", Map.of("includeLayers", false)).path("config"));
            return server;
        } catch (IOException | RuntimeException failure) {
            rpc.close();
            throw failure;
        }
    }

    static void verifyUserAgent(String userAgent) throws IOException {
        if (!userAgent.startsWith(NAME + "/" + REQUIRED_VERSION + " ")) {
            throw new IOException("Expected Codex app-server " + REQUIRED_VERSION);
        }
    }

    /** Start a thread for the explicitly selected model and return its persistent ID. */
    public String startThread(String model) throws IOException {
        return thread(null, model);
    }

    /** Resume only an application-owned thread previously saved under this registration. */
    public String resumeThread(String id, String model) throws IOException {
        return thread(Objects.requireNonNull(id), model);
    }

    private synchronized String thread(String resumeId, String model) throws IOException {
        if (threadId != null) {
            throw new IllegalStateException("A conversation is already open");
        }
        var params = new HashMap<String, Object>(Map.of("model", model, "modelProvider", CodexProcess.PROVIDER,
                "approvalPolicy", "never", "sandbox", "read-only", "cwd", work.toString()));
        if (resumeId != null) {
            params.put("threadId", resumeId);
            params.put("excludeTurns", true);
        }
        JsonNode result = rpc.request(resumeId == null ? "thread/start" : "thread/resume", params);
        String id = required(result.path("thread"), "id");
        JsonNode sandbox = result.path("sandbox");
        if ((resumeId != null && !resumeId.equals(id)) || !model.equals(required(result, "model"))
                || !CodexProcess.PROVIDER.equals(required(result, "modelProvider"))
                || !work.equals(Path.of(required(result, "cwd"))) || !"never".equals(required(result, "approvalPolicy"))
                || !"readOnly".equals(required(sandbox, "type")) || sandbox.path("networkAccess").asBoolean(false)) {
            close();
            throw new IOException("Codex changed the requested thread, model, or sandbox");
        }
        threadId = id;
        return id;
    }

    /** Send text with an explicit reasoning effort. The return value identifies the pending turn. */
    public synchronized String startTurn(String text, String effort) throws IOException {
        if (threadId == null || turnId != null) {
            throw new IllegalStateException("A thread with no pending turn is required");
        }
        JsonNode result = rpc.request("turn/start", Map.of("threadId", threadId, "input", input(text),
                "effort", effort, "approvalPolicy", "never",
                "sandboxPolicy", Map.of("type", "readOnly", "networkAccess", false)));
        turnId = required(result.path("turn"), "id");
        return turnId;
    }

    /** Append text to the current turn. Safe to call while another thread is waiting. */
    public synchronized void steer(String text) throws IOException {
        String active = activeTurn();
        JsonNode result = rpc.request("turn/steer", Map.of("threadId", threadId, "expectedTurnId", active,
                "input", input(text)));
        if (!active.equals(required(result, "turnId"))) {
            throw new IOException("Codex steered a different turn");
        }
    }

    /** Ask the server to stop the current turn. Await its terminal status separately. */
    public synchronized void interrupt() throws IOException {
        String active = activeTurn();
        rpc.request("turn/interrupt", Map.of("threadId", threadId, "turnId", active));
    }

    private String activeTurn() {
        String active = turnId;
        if (active == null) {
            throw new IllegalStateException("No turn in progress");
        }
        return active;
    }

    private static List<Map<String, String>> input(String text) {
        if (text.isBlank()) {
            throw new IllegalArgumentException("Empty turn input");
        }
        return List.of(Map.of("type", "text", "text", text));
    }

    /** A terminal status. Incomplete or failed responses never expose partial text as a result. */
    public record Completion(String status, String text) {
        /** True only after an acknowledged successful turn. */
        public boolean successful() {
            return "completed".equals(status);
        }
    }

    /**
     * Wait on a single consumer thread. Deltas are previews. Prefer the authoritative last agent
     * message over concatenated previews. Timing out terminates this app-server process.
     */
    public Completion awaitCompletion(Duration timeout, Consumer<String> onDelta) throws IOException {
        String active = activeTurn();
        long deadline = System.nanoTime() + timeout.toNanos();
        var preview = new StringBuilder();
        String finalMessage = null;
        while (true) {
            JsonNode event = rpc.event(deadline - System.nanoTime());
            JsonNode params = event.path("params");
            if (!threadId.equals(params.path("threadId").textValue())) {
                continue;
            }
            String method = event.path("method").textValue();
            if ("turn/completed".equals(method)) {
                JsonNode turn = params.path("turn");
                if (!active.equals(turn.path("id").textValue())) {
                    continue;
                }
                String status = required(turn, "status");
                turnId = null;
                String text = finalMessage == null ? preview.toString() : finalMessage;
                return new Completion(status, "completed".equals(status) ? text : "");
            }
            if (!active.equals(params.path("turnId").textValue())) {
                continue;
            }
            if ("item/agentMessage/delta".equals(method)) {
                String delta = params.path("delta").asText();
                preview.append(delta);
                onDelta.accept(delta);
            } else if ("agentMessage".equals(params.path("item").path("type").textValue())) {
                finalMessage = params.path("item").path("text").textValue();
            }
        }
    }

    private static String required(JsonNode node, String key) throws IOException {
        String value = node.path(key).textValue();
        if (value == null || value.isBlank()) {
            throw new IOException("Missing Codex response field " + key);
        }
        return value;
    }

    /** Stop the child process and relinquish the account session. */
    @Override
    public void close() {
        rpc.close();
    }
}
