package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Only the model is scripted. Codex must relay the real isolated Lean diagnostic before it can get a repair. */
@EnabledOnOs(OS.WINDOWS)
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
@EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class CodexShellJourneyTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String FILE = "lean/Solution.lean";
    private static final String STATEMENT = "theorem synthetic (n : Nat) : n = n := by\n  ";
    private static final String FIXED = STATEMENT + "rfl\n";
    private final AtomicInteger requests = new AtomicInteger();
    private volatile AssertionError failure;

    @Test @Timeout(120)
    void repairsTheSameFileAfterReceivingTheCompilerError(@TempDir Path root) throws Exception {
        Path parent = Files.createDirectory(root.resolve("workspaces"));
        try (var paper = PaperWorkspace.open(parent, "Prove n = n.", "leanprover/lean4:v4.37.1", () -> true)) {
            CodexRoundProbeTest.runLocal(root.resolve("server"), this::respond, server -> {
                server.enableResearchTools(paper.tools());
                server.startRoundThread("gpt-6-astra", "Use only the isolated proof workspace.");
                server.startTurn("Prove n = n for natural numbers and check it with Lean.", "high");
                var result = server.awaitCompletion(Duration.ofSeconds(75), _ -> {});
                if (failure != null) throw failure;
                assertTrue(result.successful());
                assertEquals("fixed", result.text());
            });
        }
        assertEquals(7, requests.get());
        try (var files = Files.list(parent)) {
            assertTrue(files.findAny().isEmpty());
        }
    }

    private ObjectNode next(int n, JsonNode request) throws IOException {
        var functions = new HashSet<String>();
        for (var tool : request.path("tools")) {
            assertEquals("namespace", tool.path("type").asText());
            if ("message_user".equals(tool.path("name").asText())) continue;
            assertEquals("research_tools", tool.path("name").asText());
            for (var function : tool.path("tools")) functions.add(function.path("name").asText());
        }
        assertTrue(functions.containsAll(Set.of("run_shell", "write_file", "read_file")));
        if (n == 1) return call(n, "run_shell", Map.of("command", "lean --version"));
        var outputs = request.path("input").valueStream()
                .filter(item -> "function_call_output".equals(item.path("type").asText()))
                .filter(item -> ("call_" + (n - 1)).equals(item.path("call_id").asText())).toList();
        assertEquals(1, outputs.size());
        String output = outputs.getFirst().path("output").asText();
        return switch (n) {
            case 2 -> {
                assertTrue(output.startsWith("exit=0\n"));
                assertTrue(output.contains("Lean (version 4.37.1,"));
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
                yield call(n, "read_file", Map.of("path", FILE));
            }
            case 7 -> {
                assertEquals(FIXED, output);
                yield answer("fixed");
            }
            default -> fail("Unexpected model request");
        };
    }

    private static ObjectNode call(int n, String name, Map<String, String> args) throws IOException {
        return JSON.createObjectNode().put("type", "function_call").put("namespace", "research_tools")
                .put("id", "fc_" + n).put("call_id", "call_" + n).put("name", name)
                .put("arguments", JSON.writeValueAsString(args)).put("status", "completed");
    }

    private static ObjectNode answer(String text) {
        var item = JSON.createObjectNode().put("type", "message").put("id", "msg_fixture")
                .put("role", "assistant").put("phase", "final_answer");
        item.putArray("content").addObject().put("type", "output_text").put("text", text);
        return item;
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            int n = requests.incrementAndGet();
            ObjectNode done;
            try {
                done = next(n, JSON.readTree(exchange.getRequestBody()));
            } catch (AssertionError | Exception error) {
                // End the native turn cleanly and propagate the assertion on the JUnit thread.
                failure = new AssertionError("Unexpected tool exchange " + n, error);
                done = answer("failed");
            }
            var added = done.deepCopy();
            if (added.has("arguments")) added.put("arguments", "").put("status", "in_progress");
            else added.putArray("content");
            byte[] stream = """
                    data: {"type":"response.created","response":{"id":"resp_%d","status":"in_progress"}}

                    data: {"type":"response.output_item.added","output_index":0,"item":%s}

                    data: {"type":"response.output_item.done","output_index":0,"item":%s}

                    data: {"type":"response.completed","response":{"id":"resp_%d","status":"completed","output":[]}}

                    """.formatted(n, added, done, n).getBytes(UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, stream.length);
            exchange.getResponseBody().write(stream);
        }
    }
}
