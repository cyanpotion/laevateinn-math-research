package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Two native author processes. Only the loopback Responses model is scripted. */
@EnabledOnOs(OS.WINDOWS)
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class CodexCommandHistoryJourneyTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PATCH = """
            *** Begin Patch
            *** Add File: lean/Solution.lean
            +theorem synthetic (n : Nat) : n = n := by
            +  exact True.intro
            *** End Patch""";

    @ParameterizedTest @Timeout(180)
    @ValueSource(booleans = {false, true})
    @EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
    void freshAuthorReadsAllUnicodePagesAndTheEarlierLeanFailure(boolean dense, @TempDir Path home) throws Exception {
        String body = dense ? "𝔸".repeat(9993) + "🙂".repeat(6007)
                : "甲𝔸🙂乙\n".repeat(2456) + "界𝔸🙂丙\n" + "丁𝔸🙂戊\n".repeat(743);
        String expected = "exit=0\n" + body;
        var shelf = Files.createDirectory(home.resolve("researches"));
        var id = UUID.randomUUID().toString();
        var first = UUID.randomUUID();
        var note = home.resolve("research-workspaces/paper-" + id + "/sample.txt");
        String diagnostic;
        try (var work = PaperWorkspace.author(home, shelf, id, "v1", "Check the example.",
                "leanprover/lean4:v4.37.1", () -> true, null)) {
            Files.writeString(note, body);
            diagnostic = turn(home.resolve("writer"), work, first, model -> {
                String raw = model.call("run_shell", Map.of("command", "type sample.txt"));
                // The 48,007- and 64,007-byte responses both exceed the native 0.180.0 tool budget.
                assertFalse(raw.contains("tokens truncated"));
                assertTrue(raw.startsWith("exit=0\n") && raw.contains("history/commands/step-4/" + first + "/"));
                String frame = model.call("apply_patch_and_check", Map.of("patch", PATCH));
                assertTrue(frame.startsWith("patched\n"), frame);
                frame = frame.substring("patched\n".length());
                var lines = new StringBuilder();
                while (frame.startsWith("session_id=")) {
                    int newline = frame.indexOf('\n');
                    String session = frame.substring("session_id=".length(), newline);
                    lines.append(frame.substring(newline + 1));
                    frame = model.call("write_stdin", Map.of("session_id", session, "chars", "",
                            "end_input", false, "yield_time_ms", 1000));
                }
                assertTrue(frame.startsWith("exit=1\n"), frame);
                String result = "exit=1\n" + lines + frame.substring("exit=1\n".length());
                assertTrue(result.contains("Solution.lean:2:"));
                assertTrue(result.toLowerCase(Locale.ROOT).contains("type mismatch"));
                assertTrue(result.contains("True.intro"));
                return result;
            });
        }
        Files.delete(note);
        try (var work = PaperWorkspace.author(home, shelf, id, "v1", "Read the previous results.",
                "leanprover/lean4:v4.37.1", () -> true, null)) {
            var restored = turn(home.resolve("reader"), work, UUID.randomUUID(), model -> {
                var paths = model.call("list_files", Map.of()).lines()
                        .filter(path -> path.startsWith("history/commands/step-4/" + first + "/")).toList();
                assertEquals(2, paths.size());
                String error = null;
                for (String path : paths) {
                    String page = model.call("read_file", Map.of("path", path));
                    if (page.startsWith("exit=1\n")) {
                        assertNull(error);
                        error = page;
                        continue;
                    }
                    assertFalse(page.contains("tokens truncated"));
                    var cursor = java.util.regex.Pattern.compile("\\n\\[next offset=(\\d+)]$").matcher(page);
                    assertTrue(cursor.find());
                    int length = Integer.parseInt(cursor.group(1));
                    assertEquals(page.codePointCount(0, cursor.start()), length);
                    String marker = "\n[next offset=" + length + "]";
                    String tail = model.call("read_file", Map.of("path", path, "offset", length, "length", length));
                    assertFalse(tail.contains("tokens truncated"));
                    assertTrue(expected.equals(page.substring(0, page.length() - marker.length()) + tail),
                            "Reading the history in pages must restore every code point and the exit status.");
                }
                return error;
            });
            assertEquals(diagnostic, restored);
        }
    }

    @FunctionalInterface
    private interface Script {
        String run(Model model) throws Exception;
    }

    private static String turn(Path isolated, PaperWorkspace work, UUID request, Script script) throws Exception {
        String instructions = work.commandHistory(4, request);
        var model = new Model();
        CodexRoundProbeTest.runLocal(isolated, model.posts::add, server -> {
            var grant = work.tools(true, true);
            server.enableResearchTools(grant);
            server.startCoordinatorThread("gpt-6-astra", 128_000, 0);
            server.startCoordinatorTurn(instructions, "Use the current research tools.", "high", grant);
            var done = new FutureTask<>(() -> server.awaitCompletion(Duration.ofSeconds(75), _ -> {}));
            Thread.startVirtualThread(done);
            try (model) {
                var first = model.receive();
                assertFalse(first.path("input").valueStream().anyMatch(item ->
                        "function_call_output".equals(item.path("type").asText())));
                model.result = script.run(model);
                var answer = JSON.createObjectNode().put("type", "message").put("id", "msg_final")
                        .put("role", "assistant").put("phase", "final_answer");
                answer.putArray("content").addObject().put("type", "output_text").put("text", "complete");
                model.send(answer);
                var result = done.get(15, TimeUnit.SECONDS);
                assertTrue(result.successful());
                assertEquals("complete", result.text());
            } finally {
                done.cancel(true);
            }
        });
        return model.result;
    }

    /** Return exactly the tool output in the next native request, before any model processing. */
    private static final class Model implements AutoCloseable {
        final LinkedBlockingQueue<HttpExchange> posts = new LinkedBlockingQueue<>();
        private HttpExchange current;
        private int serial;
        private String result;

        JsonNode receive() throws Exception {
            current = posts.poll(30, TimeUnit.SECONDS);
            assertNotNull(current);
            return JSON.readTree(current.getRequestBody());
        }

        String call(String name, Map<String, ?> args) throws Exception {
            String id = "call_" + serial;
            send(JSON.createObjectNode().put("type", "function_call").put("namespace", "research_tools")
                    .put("id", "fc_" + serial).put("call_id", id).put("name", name)
                    .put("arguments", JSON.writeValueAsString(args)).put("status", "completed"));
            var outputs = receive().path("input").valueStream()
                    .filter(item -> "function_call_output".equals(item.path("type").asText()))
                    .filter(item -> id.equals(item.path("call_id").asText())).toList();
            assertEquals(1, outputs.size());
            return outputs.getFirst().required("output").textValue();
        }

        void send(ObjectNode item) throws Exception {
            var added = item.deepCopy();
            if (added.has("arguments")) added.put("arguments", "").put("status", "in_progress");
            else added.putArray("content");
            CodexRoundProbeTest.stream(current, """
                    data: {"type":"response.created","response":{"id":"resp_%1$d","status":"in_progress"}}

                    data: {"type":"response.output_item.added","output_index":0,"item":%2$s}

                    data: {"type":"response.output_item.done","output_index":0,"item":%3$s}

                    data: {"type":"response.completed","response":{"id":"resp_%1$d","status":"completed","output":[]}}

                    """.formatted(serial++, added, item));
            close();
        }

        @Override public void close() {
            if (current != null) current.close();
            current = null;
        }
    }
}
