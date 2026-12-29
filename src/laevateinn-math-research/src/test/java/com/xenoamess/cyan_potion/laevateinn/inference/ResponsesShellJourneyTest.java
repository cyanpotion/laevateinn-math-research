package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.xenoamess.cyan_potion.laevateinn.inference.ResponseTransport.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** The loopback service issues a repair only after it receives Lean's error from the real AppContainer. */
@EnabledOnOs(OS.WINDOWS)
@EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class ResponsesShellJourneyTest {
    private static final String PROMPT = "Check a proof of n = n in Lean.";
    private static final String FILE = "lean/Solution.lean";
    private static final String STATEMENT = "theorem synthetic (n : Nat) : n = n := by\n  ";
    private static final String FIXED = STATEMENT + "rfl\n";
    private final ArrayNode context = JSON.createArrayNode();
    private final List<UUID> posted = new CopyOnWriteArrayList<>();
    private volatile AssertionError serverFailure;

    @Test @Timeout(120)
    void repairsAndReadsBackTheProofInOneDelegation(@TempDir Path temp) throws Exception {
        Path parent = Files.createDirectory(temp.resolve("workspaces"));
        var reserved = new ArrayList<>(List.of(UUID.randomUUID()));
        var previews = new ArrayList<String>();
        var monitor = new ResponseActivity() {
            @Override public UUID clientRequestId() { return reserved.getFirst(); }
            @Override public void activity(Phase phase) { }
            @Override public void accept(String text) { previews.add(text); }
        };
        var progress = new ResponsesClient.RoundProgress() {
            private int metered;
            private int calls;
            @Override public void accept(ResponsesClient.Progress event) { }
            @Override public void usage(long input, long output) {
                assertEquals(++metered, input);
                assertEquals(1, output);
            }
            @Override public void beforeTool() {
                assertEquals(reserved.size(), metered);
                assertEquals(metered, ++calls);
            }
            @Override public UUID beginRequest() {
                assertEquals(reserved.size(), calls);
                UUID next = UUID.randomUUID();
                reserved.add(next);
                return next;
            }
        };
        context.addObject().put("role", "user").put("content", PROMPT);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", this::respond);
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/");
        try (var paper = PaperWorkspace.open(parent, PROMPT, "leanprover/lean4:v4.37.1", () -> true);
             var client = new ResponsesClient(base, HttpClient.Builder.NO_PROXY)) {
            var result = client.respondWithTools("fixture", "chosen", "high", "Use the isolated workspace.",
                    PROMPT, paper.tools(true), 7, monitor, progress, null);
            if (serverFailure != null) throw serverFailure;
            assertEquals("fixed", result.text());
            assertEquals(List.of("fixed"), previews);
            assertEquals(7, result.requests());
            assertEquals(7, progress.metered);
            assertEquals(6, progress.calls);
            assertEquals(28, result.inputTokens());
            assertEquals(7, result.outputTokens());
            assertEquals(FIXED, paper.draft().solution());
        } finally {
            server.stop(0);
        }
        assertEquals(7, new HashSet<>(posted).size());
        assertEquals(reserved, posted);
        try (var remaining = Files.list(parent)) {
            assertTrue(remaining.findAny().isEmpty());
        }
    }

    private ObjectNode next(int n, JsonNode body) throws IOException {
        assertTrue(body.path("stream").asBoolean());
        assertFalse(body.path("store").asBoolean(true));
        assertFalse(body.path("parallel_tool_calls").asBoolean(true));
        assertFalse(body.has("previous_response_id"));
        assertFalse(body.has("conversation"));
        assertEquals(JSON.valueToTree(List.of("reasoning.encrypted_content")), body.path("include"));
        assertEquals(1, body.path("tools").size());
        var namespace = body.at("/tools/0");
        assertEquals("namespace", namespace.path("type").textValue());
        assertEquals("research_tools", namespace.path("name").textValue());
        var names = new HashSet<String>();
        for (var tool : namespace.path("tools")) {
            assertEquals("function", tool.path("type").textValue());
            assertTrue(tool.path("strict").asBoolean());
            names.add(tool.path("name").textValue());
        }
        assertEquals(Set.of("read_file", "read_files", "write_file", "run_shell", "list_files", "search_files",
                "apply_patch", "exec_command", "write_stdin", "stop_command"), names);

        var input = body.path("input");
        assertEquals(context.size() + (n == 1 ? 0 : 1), input.size());
        for (int i = 0; i < context.size(); i++) {
            assertTrue(context.get(i).equals(input.get(i)), "Earlier context changed at item " + i);
        }
        if (n == 1) return call(n, "run_shell", Map.of("command", "lean --version"));
        var returned = input.get(context.size());
        assertEquals("function_call_output", returned.path("type").textValue());
        assertEquals("call_" + (n - 1), returned.path("call_id").textValue());
        context.add(returned);
        String output = returned.path("output").asText();
        return switch (n) {
            case 2 -> {
                assertTrue(output.startsWith("exit=0\n") && output.contains("Lean (version 4.37.1,"));
                yield call(n, "write_file", Map.of("path", FILE, "content", STATEMENT + "exact True.intro\n"));
            }
            case 3, 5 -> {
                assertEquals("saved", output);
                yield call(n, "run_shell", Map.of("command", "lean " + FILE));
            }
            case 4 -> {
                assertTrue(output.startsWith("exit=1\n"));
                assertTrue(output.contains("Solution.lean:2:"));
                assertTrue(output.toLowerCase(Locale.ROOT).contains("type mismatch"));
                assertTrue(output.contains("True.intro"));
                yield call(n, "write_file", Map.of("path", FILE, "content", FIXED));
            }
            case 6 -> {
                assertEquals("exit=0", output.strip());
                yield call(n, "read_files", Map.of("reads", List.of(
                        Map.of("path", FILE, "offset", JSON.nullNode(), "length", JSON.nullNode()),
                        Map.of("path", "request.txt", "offset", 0, "length", 5))));
            }
            case 7 -> {
                assertEquals(JSON.valueToTree(List.of(FIXED, "Check\n[next offset=5]")), JSON.readTree(output));
                yield answer("fixed");
            }
            default -> fail("Unexpected continuation");
        };
    }

    private static ObjectNode call(int n, String name, Map<String, ?> args) throws IOException {
        return JSON.createObjectNode().put("type", "function_call").put("namespace", "research_tools")
                .put("id", "fc_" + n).put("call_id", "call_" + n).put("name", name)
                .put("arguments", JSON.writeValueAsString(args)).put("status", "completed");
    }

    private static ObjectNode answer(String result) {
        var item = JSON.createObjectNode().put("type", "message").put("role", "assistant")
                .put("phase", "final_answer").put("status", "completed");
        item.putArray("content").addObject().put("type", "output_text").put("text", result);
        return item;
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            int n = posted.size() + 1;
            ObjectNode item;
            try {
                assertEquals("POST", exchange.getRequestMethod());
                posted.add(UUID.fromString(exchange.getRequestHeaders().getFirst("X-Client-Request-Id")));
                item = next(n, JSON.readTree(exchange.getRequestBody()));
            } catch (AssertionError | Exception failure) {
                serverFailure = new AssertionError("Unexpected POST " + n, failure);
                item = answer("aborted");
            }
            var response = JSON.createObjectNode().put("id", "resp_" + n).put("status", "completed");
            response.putObject("usage").put("input_tokens", n).put("output_tokens", 1).put("total_tokens", n + 1);
            var output = response.putArray("output");
            if (item.has("call_id")) {
                output.addObject().put("type", "reasoning").put("id", "rs_" + n)
                        .put("encrypted_content", "fixture_" + n).putArray("summary");
            }
            output.add(item);
            context.addAll(output);
            byte[] stream = ("""
                    data: {"type":"response.created","response":{"id":"resp_%d","status":"in_progress"}}

                    data: {"type":"response.output_item.done","output_index":%d,"item":%s}

                    data: {"type":"response.completed","response":%s}

                    """.formatted(n, output.size() - 1, item, response)).getBytes(UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, stream.length);
            exchange.getResponseBody().write(stream);
        }
    }
}
