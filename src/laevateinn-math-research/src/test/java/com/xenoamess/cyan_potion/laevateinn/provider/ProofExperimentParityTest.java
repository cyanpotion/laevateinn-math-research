package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofExperiment;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** The model is a loopback SSE fixture. Both transports run the real author command. */
@EnabledOnOs({OS.WINDOWS, OS.LINUX})
@Timeout(90)
final class ProofExperimentParityTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TOOL = "run_experiment";
    private static final boolean WINDOWS = File.separatorChar == '\\';
    private static final String SCRIPT = WINDOWS ? "count.cmd" : "count.sh";
    private static final String SOURCE = WINDOWS
            ? "@echo off\r\necho once>>runs.txt\r\nset /a score=6*7\r\necho %score%\r\n"
            : "echo once >>runs.txt\necho $((6*7))\n";

    @ParameterizedTest
    @CsvSource({"DIRECT,script", "DIRECT,inline", "DIRECT,review",
                "CODEX,script", "CODEX,inline", "CODEX,review"})
    void onlyTheProofAuthorCanRunAndRetainTheExperiment(String route, String mode, @TempDir Path home)
            throws Exception {
        boolean nativeApp = route.equals("CODEX");
        if (nativeApp) assumeTrue(!System.getProperty("laevateinn.codex.executable", "").isBlank());
        boolean proof = !mode.equals("review");
        boolean script = mode.equals("script");
        String command = script ? (WINDOWS ? SCRIPT : "sh " + SCRIPT) : "echo once>>runs.txt&& echo inline";
        String path = script ? SCRIPT : "";
        var args = JSON.createObjectNode().put("command", command).put("source_path", path);
        var fixture = new Fixture(proof ? args : null);
        var shelf = Files.createDirectory(home.resolve("collection"));
        try (var work = PaperWorkspace.author(home, shelf, UUID.randomUUID().toString(), "v1",
                "Count the examples.", "", () -> true, null)) {
            var tools = work.tools(true, proof);
            if (script) assertEquals("saved", tools.call("setup", "write_file",
                    JSON.createObjectNode().put("path", path).put("content", SOURCE)));
            if (nativeApp) fixture.codex(home, tools);
            else fixture.direct(tools);

            assertEquals(proof ? 3 : 1, fixture.posts.size());
            for (var post : fixture.posts) verifyGrant(post, proof);
            if (!proof) {
                assertThrows(IOException.class, () -> tools.call("unauthorized", TOOL, args));
                assertTrue(work.experiments().isEmpty());
                return;
            }

            // POST 2 disconnects after the command has run. The retry must contain its original result.
            var experiments = work.experiments();
            assertEquals(1, experiments.size());
            String result = experiments.getFirst().result();
            assertEquals("exit=0\n" + (script ? "42" : "inline") + "\n", result.replace("\r\n", "\n"));
            assertEquals(new ProofExperiment(command, path, script ? SOURCE : "", result), experiments.getFirst());
            for (var post : fixture.posts.subList(1, 3)) {
                var history = post.path("input").valueStream()
                        .filter(i -> "call_count".equals(i.path("call_id").asText())).toList();
                assertEquals(List.of("function_call", "function_call_output"),
                        history.stream().map(i -> i.path("type").asText()).toList());
                assertEquals(TOOL, history.getFirst().path("name").asText());
                assertEquals(args, JSON.readTree(history.getFirst().path("arguments").asText()));
                assertEquals(result, history.getLast().path("output").textValue());
            }
            assertThrows(IOException.class, () -> tools.call("call_count", TOOL, args));
            assertEquals(List.of("once"), tools.call("check", "read_file",
                    JSON.createObjectNode().put("path", "runs.txt")).lines().toList());
            assertEquals(experiments, work.experiments());
        }
    }

    private static void verifyGrant(JsonNode post, boolean proof) {
        var namespace = post.required("tools").valueStream()
                .filter(t -> "research_tools".equals(t.path("name").asText())).findFirst().orElseThrow();
        var tools = namespace.required("tools").valueStream()
                .filter(t -> TOOL.equals(t.path("name").asText())).toList();
        assertEquals(proof ? 1 : 0, tools.size());
        if (!proof) return;
        var schema = tools.getFirst().required("parameters");
        assertEquals(Set.of("command", "source_path"),
                schema.required("required").valueStream().map(JsonNode::asText).collect(Collectors.toSet()));
        assertEquals(2, schema.required("properties").size());
        for (String field : List.of("command", "source_path"))
            assertEquals("string", schema.at("/properties/" + field + "/type").asText());
    }

    private static final class Fixture implements HttpHandler, ResponseActivity {
        private final List<JsonNode> posts = new CopyOnWriteArrayList<>();
        private final AtomicInteger retries = new AtomicInteger();
        private final JsonNode args;

        Fixture(JsonNode args) { this.args = args; }

        @Override public void accept(String text) { }
        @Override public void activity(Phase phase) { }
        @Override public UUID beforeReconnect(UUID current, boolean accepted) {
            assertTrue(accepted);
            assertEquals(1, retries.incrementAndGet());
            return UUID.randomUUID();
        }

        void direct(ResearchTools tools) throws Exception {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/responses", this);
            server.start();
            try (var client = LoopbackResponses.open(server.getAddress().getPort())) {
                var reply = client.respondWithTools("fixture", "gpt-5.4", "high", "Check.", "Count.",
                        tools, 3, this, ignored -> {}, null);
                assertEquals("complete", reply.text());
                assertEquals(args == null ? 0 : 1, retries.get());
            } finally {
                server.stop(0);
            }
        }

        void codex(Path home, ResearchTools tools) throws Exception {
            CodexRoundProbeTest.runLocal(home.resolve("native"), this, server -> {
                server.enableResearchTools(tools);
                server.startCoordinatorThread("gpt-6-astra", 128_000, 0);
                server.startCoordinatorTurn("Check.", "Count.", "high", tools);
                var reply = server.awaitCompletion(Duration.ofSeconds(60), ignored -> {});
                assertTrue(reply.successful());
                assertEquals("complete", reply.text());
            });
        }

        @Override public void handle(HttpExchange exchange) throws IOException {
            try (exchange) {
                posts.add(JSON.readTree(exchange.getRequestBody()));
                int n = posts.size();
                if (n > 3) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                String start = "data: {\"type\":\"response.created\",\"response\":{\"id\":\"resp_" + n
                        + "\",\"status\":\"in_progress\"}}\n\n";
                if (n == 2) {
                    CodexRoundProbeTest.stream(exchange, start);
                    return;
                }
                var item = JSON.createObjectNode();
                if (n == 1 && args != null) {
                    item.put("type", "function_call").put("namespace", "research_tools").put("name", TOOL)
                            .put("id", "fc_count").put("call_id", "call_count").put("status", "completed")
                            .put("arguments", args.toString());
                } else {
                    item.put("type", "message").put("id", "msg_final").put("role", "assistant")
                            .put("phase", "final_answer").put("status", "completed")
                            .putArray("content").addObject().put("type", "output_text").put("text", "complete");
                }
                var added = item.deepCopy().put("status", "in_progress");
                if (added.has("arguments")) added.put("arguments", "");
                else added.putArray("content");
                CodexRoundProbeTest.stream(exchange, start + """
                        data: {"type":"response.output_item.added","output_index":0,"item":%s}

                        data: {"type":"response.output_item.done","output_index":0,"item":%s}

                        data: {"type":"response.completed","response":{"id":"resp_%d","status":"completed","output":[%s],"usage":{"input_tokens":11,"output_tokens":7,"total_tokens":18}}}

                        """.formatted(added, item, n, item));
            }
        }
    }
}
