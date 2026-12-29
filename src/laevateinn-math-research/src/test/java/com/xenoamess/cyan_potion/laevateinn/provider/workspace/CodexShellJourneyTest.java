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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Only the model is scripted. The native server calls real Windows workspace tools. */
@EnabledOnOs(OS.WINDOWS)
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class CodexShellJourneyTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String FILE = "lean/Solution.lean";
    private static final String STATEMENT = "theorem synthetic (n : Nat) : n = n := by\n  ";
    private static final String FIXED = STATEMENT + "rfl\n";
    private final AtomicInteger requests = new AtomicInteger();
    private volatile AssertionError failure;

    @Test @Timeout(120)
    @EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
    void repairsTheSameFileAfterReceivingTheCompilerError(@TempDir Path root) throws Exception {
        Path shelf = Files.createDirectory(root.resolve("researches"));
        String id = UUID.randomUUID().toString();
        try (var paper = PaperWorkspace.author(root, shelf, id, "version", "Prove n = n.",
                "leanprover/lean4:v4.37.1", () -> true, null)) {
            CodexRoundProbeTest.runLocal(root.resolve("server"), exchange -> respond(exchange, this::next), server -> {
                server.enableResearchTools(paper.tools());
                server.startRoundThread("gpt-6-astra", "Work in the paper directory.");
                server.startTurn("Prove n = n for natural numbers and check it with Lean.", "high");
                var result = server.awaitCompletion(Duration.ofSeconds(75), _ -> {});
                if (failure != null) throw failure;
                assertTrue(result.successful());
                assertEquals("fixed", result.text());
            });
        }
        assertEquals(7, requests.get());
        assertEquals(FIXED, Files.readString(root.resolve("research-workspaces/paper-" + id).resolve(FILE)));
        try (var resumed = PaperWorkspace.author(root, shelf, id, "version", "Continue.", "", () -> true, null)) {
            assertEquals(FIXED, resumed.draft().solution());
        }
    }

    @Test @Timeout(120)
    void interactiveCommandsStreamOnlyNewLinesAndCanBeStopped(@TempDir Path root) throws Exception {
        Path parent = Files.createDirectory(root.resolve("workspaces"));
        var script = new Interactive();
        try (var paper = PaperWorkspace.open(parent, "Add two numbers.", "", () -> true)) {
            CodexRoundProbeTest.runLocal(root.resolve("server"), exchange -> respond(exchange, script), server -> {
                server.enableResearchTools(paper.tools());
                server.startRoundThread("gpt-6-astra", "Use only the isolated research copy.");
                server.startTurn("Enter both numbers separately, read the sum and stop a second command.", "high");
                var result = server.awaitCompletion(Duration.ofSeconds(75), _ -> {});
                if (failure != null) throw failure;
                assertTrue(result.successful());
                assertEquals("interactive-complete", result.text());
            });
        }
        try (var files = Files.list(parent)) {
            assertTrue(files.findAny().isEmpty());
        }
    }

    @Test @Timeout(60)
    void nativeToolCanCorrectAnUnsupportedPreviewBeforeWriting(@TempDir Path root) throws Exception {
        Path copy = Files.createDirectory(root.resolve("copy"));
        String patch = "*** Begin Patch\n*** Add File: note.txt\n+approved\n*** End Patch";
        Script script = (n, request) -> switch (n) {
            case 1 -> call(n, "apply_patch", Map.of("patch", patch, "dry_run", true));
            case 2 -> {
                String output = lastOutput(n, request);
                assertTrue(output.contains("未执行") && output.contains("patch"));
                assertTrue(Files.notExists(copy.resolve("note.txt")));
                yield call(n, "apply_patch", Map.of("patch", patch));
            }
            case 3 -> {
                assertEquals("patched", lastOutput(n, request));
                yield answer(n, "complete");
            }
            default -> fail("Unexpected model request");
        };
        try (var paper = PaperWorkspace.initialize(copy, "fixture", "", () -> true, _ -> fail(), () -> {})) {
            CodexRoundProbeTest.runLocal(root.resolve("server"), exchange -> respond(exchange, script), server -> {
                server.enableResearchTools(paper.tools());
                server.startRoundThread("gpt-6-astra", "Use the workspace.");
                server.startTurn("Write a note.", "high");
                var result = server.awaitCompletion(Duration.ofSeconds(45), _ -> {});
                if (failure != null) throw failure;
                assertEquals("complete", result.text());
            });
        }
        assertEquals("approved\n", Files.readString(copy.resolve("note.txt")));
    }

    private static final class Interactive implements Script {
        // Both set /p prompts are unterminated. The final set /a value also has no newline.
        private static final String ADD = "echo ready&set /p \"lhs=left-\"&set lhs&set /p \"rhs=sum-\"&set /a lhs+rhs";
        private enum Step { READY, PROMPT, FIRST_VALUE, SUM, SECOND_COMMAND, STOPPED }
        private Step step = Step.READY;
        private String session;

        @Override public ObjectNode next(int n, JsonNode request) throws IOException {
            assertTrue(n < 20, "Interactive command did not progress");
            if (n == 1) {
                assertTrue(functions(request).containsAll(Set.of("exec_command", "write_stdin", "stop_command")));
                return call(n, "exec_command", Map.of("cmd", ADD, "yield_time_ms", 0));
            }
            var lines = lastOutput(n, request).lines().toList();
            var status = lines.getFirst();
            if (step == Step.STOPPED) {
                assertEquals("stopped", status);
                return answer(n, "interactive-complete");
            }
            if (status.equals("exit=0")) {
                assertEquals(Step.SUM, step);
                assertEquals(List.of("exit=0", "sum-42"), lines);
                step = Step.SECOND_COMMAND;
                return call(n, "exec_command", Map.of("cmd", "echo waiting&set /p pending=", "yield_time_ms", 1000));
            }
            assertTrue(status.startsWith("session_id="));
            String id = status.substring("session_id=".length());
            assertEquals(UUID.fromString(id).toString(), id);
            if (step == Step.SECOND_COMMAND) {
                assertNotEquals(session, id);
                if (lines.size() == 1) return write(n, id, "", false);
                assertEquals(List.of(status, "waiting"), lines);
                step = Step.STOPPED;
                return call(n, "stop_command", Map.of("session_id", id));
            }
            if (session == null) session = id;
            assertEquals(session, id);
            if (step == Step.PROMPT) {
                assertEquals(List.of(status), lines, "A poll must not release a partial prompt or repeat ready");
                step = Step.FIRST_VALUE;
                return write(n, id, "17\r\n", false);
            }
            if (lines.size() == 1) return write(n, id, "", false);
            if (step == Step.READY) {
                assertEquals(List.of(status, "ready"), lines);
                step = Step.PROMPT;
                return write(n, id, "", false);
            }
            assertEquals(Step.FIRST_VALUE, step);
            assertEquals(List.of(status, "left-lhs=17"), lines);
            step = Step.SUM;
            return write(n, id, "25\r\n", true);
        }

        private ObjectNode write(int n, String id, String chars, boolean end) throws IOException {
            return call(n, "write_stdin", Map.of("session_id", id, "chars", chars,
                    "end_input", chars.isEmpty() ? JSON.nullNode() : end,
                    "yield_time_ms", step == Step.PROMPT ? 100 : JSON.nullNode()));
        }
    }

    @Test @Timeout(120)
    void coordinatorKeepsHistoryButRebindsFilesAndShellToTheNewCopy(@TempDir Path root) throws Exception {
        Path parent = Files.createDirectory(root.resolve("workspaces"));
        try (var first = PaperWorkspace.open(parent, "First material", "", () -> true)) {
            Path original;
            try (var files = Files.list(parent)) {
                var copies = files.toList();
                assertEquals(1, copies.size());
                original = copies.getFirst();
            }
            // This value never appears in a prompt, a scripted answer or a successful tool result.
            Path marker = Files.writeString(original.resolve("only-first.txt"), "file-only-marker");
            Script script = (n, request) -> workspaceTurn(n, request, original.getFileName().toString());
            CodexRoundProbeTest.runLocal(root.resolve("server"), exchange -> respond(exchange, script), server -> {
                var grant = first.tools();
                server.enableResearchTools(grant);
                server.startCoordinatorThread("gpt-5.4", 128_000, 0);
                server.startCoordinatorTurn("Use the first copy.", "Write a note.", "high", grant);
                var result = server.awaitCompletion(Duration.ofSeconds(45), _ -> {});
                if (failure != null) throw failure;
                assertTrue(result.successful());
                assertEquals("first-complete", result.text());
                assertEquals("first note", Files.readString(original.resolve("note.txt")));
                assertEquals("file-only-marker", Files.readString(original.resolve("probe.txt")));

                // Keep the original alive. A missing file after cleanup would not prove isolation.
                try (var second = PaperWorkspace.open(parent, "Second material", "", () -> true)) {
                    server.startCoordinatorTurn("Use the new copy.", "Check and replace the note.", "high", second.tools());
                    var followUp = server.awaitCompletion(Duration.ofSeconds(45), _ -> {});
                    if (failure != null) throw failure;
                    assertTrue(followUp.successful());
                    assertEquals("second-complete", followUp.text());
                }
                assertEquals("first note", Files.readString(original.resolve("note.txt")));
                assertEquals("file-only-marker", Files.readString(marker));
            });
        }
        assertEquals(9, requests.get());
        try (var files = Files.list(parent)) {
            assertTrue(files.findAny().isEmpty());
        }
    }

    private static ObjectNode workspaceTurn(int n, JsonNode request, String sibling) throws IOException {
        if (n == 1) return call(n, "write_file", Map.of("path", "note.txt", "content", "first note"));
        if (n == 4) {
            // The first reply belongs to this thread. Judge access using only the new call's output.
            assertTrue(request.path("input").valueStream().anyMatch(item ->
                    "assistant".equals(item.path("role").textValue())
                            && "first-complete".equals(item.at("/content/0/text").textValue())));
            return call(n, "read_file", Map.of("path", "note.txt"));
        }
        String output = lastOutput(n, request);
        return switch (n) {
            case 2 -> {
                assertEquals("saved", output);
                yield call(n, "run_shell", Map.of("command", "type only-first.txt >probe.txt && type note.txt"));
            }
            case 3 -> {
                assertEquals("exit=0\nfirst note", output);
                yield answer(n, "first-complete");
            }
            case 5 -> {
                assertTrue(output.contains("无法访问"));
                assertFalse(output.contains("first note"));
                yield call(n, "run_shell", Map.of("command", "type ..\\" + sibling + "\\only-first.txt"));
            }
            case 6 -> {
                assertTrue(output.lines().findFirst().orElseThrow().matches("exit=[1-9][0-9]*"));
                assertFalse(output.contains("file-only-marker"));
                yield call(n, "write_file", Map.of("path", "note.txt", "content", "second note"));
            }
            case 7 -> {
                assertEquals("saved", output);
                yield call(n, "run_shell", Map.of("command", "type note.txt"));
            }
            case 8 -> {
                assertEquals("exit=0\nsecond note", output);
                yield call(n, "read_file", Map.of("path", "request.txt"));
            }
            case 9 -> {
                assertEquals("Second material", output);
                yield answer(n, "second-complete");
            }
            default -> fail("Unexpected coordinator request");
        };
    }

    private static String lastOutput(int n, JsonNode request) {
        var outputs = request.path("input").valueStream()
                .filter(item -> "function_call_output".equals(item.path("type").asText()))
                .filter(item -> ("call_" + (n - 1)).equals(item.path("call_id").asText())).toList();
        assertEquals(1, outputs.size());
        return outputs.getFirst().path("output").asText();
    }

    private static Set<String> functions(JsonNode request) {
        var functions = new HashSet<String>();
        for (var tool : request.path("tools")) {
            assertEquals("namespace", tool.path("type").asText());
            if ("message_user".equals(tool.path("name").asText())) continue;
            assertEquals("research_tools", tool.path("name").asText());
            for (var function : tool.path("tools")) functions.add(function.path("name").asText());
        }
        return functions;
    }

    private ObjectNode next(int n, JsonNode request) throws IOException {
        assertTrue(functions(request).containsAll(Set.of("run_shell", "write_file", "read_file")));
        if (n == 1) return call(n, "run_shell", Map.of("command", "lean --version"));
        String output = lastOutput(n, request);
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
                yield answer(n, "fixed");
            }
            default -> fail("Unexpected model request");
        };
    }

    private static ObjectNode call(int n, String name, Map<String, ?> args) throws IOException {
        return JSON.createObjectNode().put("type", "function_call").put("namespace", "research_tools")
                .put("id", "fc_" + n).put("call_id", "call_" + n).put("name", name)
                .put("arguments", JSON.writeValueAsString(args)).put("status", "completed");
    }

    private static ObjectNode answer(int n, String text) {
        var item = JSON.createObjectNode().put("type", "message").put("id", "msg_" + n)
                .put("role", "assistant").put("phase", "final_answer");
        item.putArray("content").addObject().put("type", "output_text").put("text", text);
        return item;
    }

    @FunctionalInterface
    private interface Script {
        ObjectNode next(int n, JsonNode request) throws IOException;
    }

    private void respond(HttpExchange exchange, Script script) throws IOException {
        try (exchange) {
            int n = requests.incrementAndGet();
            ObjectNode done;
            try {
                done = script.next(n, JSON.readTree(exchange.getRequestBody()));
            } catch (AssertionError | Exception error) {
                // End the native turn cleanly and propagate the assertion on the JUnit thread.
                failure = new AssertionError("Unexpected tool exchange " + n, error);
                done = answer(n, "failed");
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
