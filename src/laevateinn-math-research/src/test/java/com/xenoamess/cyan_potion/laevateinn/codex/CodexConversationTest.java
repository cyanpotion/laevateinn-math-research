package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Binding;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Entry;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(180)
final class CodexConversationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SETTINGS = "9".repeat(64);
    private static final String MODEL = "gpt-5.4", INSTRUCTIONS = "Synthetic chat.";
    private static final Duration WAIT = Duration.ofSeconds(30);
    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    @TempDir Path root;

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.add(JSON.readTree(exchange.getRequestBody()));
            byte[] bytes = """
                    data: {"type":"response.created","response":{"id":"resp_fixture","status":"in_progress"}}

                    data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"msg_fixture","role":"assistant","phase":"final_answer","content":[]}}

                    data: {"type":"response.output_text.delta","item_id":"msg_fixture","output_index":0,"content_index":0,"delta":"Synthetic answer."}

                    data: {"type":"response.output_item.done","output_index":0,"item":{"type":"message","id":"msg_fixture","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":"Synthetic answer."}]}}

                    data: {"type":"response.completed","response":{"id":"resp_fixture","status":"completed","output":[],"usage":{"input_tokens":11,"input_tokens_details":{"cached_tokens":2},"output_tokens":7,"output_tokens_details":{"reasoning_tokens":3},"total_tokens":18}}}

                    """.replace("fixture", "fixture" + requests.size()).getBytes(UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    @Test void verifiedPrefixExcludesUnfinishedLaterTurnsAndRejectsAnAlteredArchiveOrGrant() throws Exception {
        UUID request = UUID.randomUUID(), thread = UUID.randomUUID();
        Path state = root.resolve(request.toString()), home = state.resolve("codex-home");
        var folder = Files.createDirectories(home.resolve("sessions/2027/01/02"));
        var file = folder.resolve("rollout-2027-01-02T12-13-14-" + thread + ".jsonl");
        String saved = """
                {"type":"session_meta","payload":{"id":"%s","session_id":"%s","model_provider":"%s","history_mode":"paginated","cli_version":"%s","base_instructions":{"text":"Synthetic chat."}}}
                {"type":"event_msg","payload":{"type":"task_complete"}}
                """.formatted(thread, thread, CodexProcess.PROVIDER, CodexAppServer.REQUIRED_VERSION);
        Files.writeString(file, saved);
        var tools = List.of(Map.of("name", "research_tools", "type", "namespace"));
        var binding = CodexCheckpoint.save(home, thread, file.toString(), MODEL, SETTINGS,
                List.of(UUID.randomUUID().toString()), tools);
        Path marker = state.resolve("checkpoints").resolve(binding.digest() + ".json");
        assertFalse(Files.readString(marker).contains("Synthetic"));
        assertFalse(binding.toString().contains(request.toString()));
        var checkpoint = CodexCheckpoint.read(root, binding);
        Files.writeString(file, saved + "subsequent unacknowledged request\n");
        var copy = checkpoint.install(root, binding, Files.createDirectory(root.resolve("fresh")));
        assertEquals(saved, Files.readString(copy));
        checkpoint.verifyRole(copy, thread, INSTRUCTIONS, tools);
        assertThrows(IOException.class, () -> checkpoint.verifyRole(copy, thread, INSTRUCTIONS, List.of()));
        assertThrows(IOException.class, () -> checkpoint.verifyRole(copy, thread, "Other role", tools));
        assertThrows(IOException.class, () -> checkpoint.verifyRole(copy, UUID.randomUUID(), INSTRUCTIONS, tools));
        assertThrows(IOException.class, () -> CodexCheckpoint.read(root.resolve("other-account"), binding));
        Files.writeString(file, saved.replace("Synthetic", "Untrusted"));
        assertThrows(IOException.class, () -> checkpoint.verify(root, binding));
        Files.writeString(marker, "{}");
        assertThrows(IOException.class, () -> CodexCheckpoint.read(root, binding));
        assertThrows(IllegalArgumentException.class, () -> new Binding(request, thread, "../other", SETTINGS));
    }

    @Test void aRevokedConversationCannotReadTheQueueOrTouchNativeState() {
        var denied = new CodexConversation(root, root.resolve("never-started"),
                new Binding(UUID.randomUUID(), UUID.randomUUID(), SETTINGS, SETTINGS),
                () -> { throw new IOException("revoked"); }, text -> true);
        for (var command : List.<org.junit.jupiter.api.function.Executable>of(denied::inspect,
                () -> denied.add("Question"), () -> denied.take(new Entry("id", "Question")),
                () -> denied.revert("turn"))) {
            assertEquals("revoked", assertThrows(IOException.class, command).getMessage());
        }
        assertFalse(Files.exists(root.resolve("queues")));
    }

    @Test void resumeTotalsMustMatchTheSelectedThreadAndLastCompletedTurn() throws Exception {
        var usage = JSON.readTree("""
                {"threadId":"T","turnId":"A","tokenUsage":{"total":{"inputTokens":13}}}
                """);
        for (String scenario : List.of("valid", "new", "wrongThread", "wrongTurn", "conflict", "late")) {
            var history = new CodexThreadHistory();
            history.replied(1, scenario.equals("new") ? "thread/start" : "thread/resume",
                    JSON.readTree("{\"thread\":{\"id\":\"T\"}}"));
            if (scenario.equals("late")) history.replied(2, "turn/start", JSON.readTree("{\"turn\":{\"id\":\"B\"}}"));
            history.observe(2, "thread/tokenUsage/updated", scenario.equals("wrongThread")
                    ? JSON.readTree(usage.toString().replace("\"T\"", "\"other\"")) : usage);
            if (scenario.equals("conflict")) history.observe(3, "thread/tokenUsage/updated",
                    JSON.readTree(usage.toString().replace("13", "15")));
            var baseline = history.restoredUsage(scenario.equals("wrongTurn") ? "other" : "A");
            if (scenario.equals("valid")) assertEquals(13, baseline.path("inputTokens").intValue());
            else assertTrue(baseline.isMissingNode(), scenario);
        }
    }

    private Binding begin() throws Exception {
        var current = new AtomicReference<Binding>();
        CodexRoundProbeTest.runLocal(root.resolve(UUID.randomUUID().toString()), this::respond, server -> {
            server.startChatThread(MODEL, INSTRUCTIONS, 0, 0);
            server.injectChatHistory(List.of(new Turn("Imported question.", "Imported answer.")));
            for (var question : List.of("First question.", "Second question.")) {
                server.startTurn(question, "high");
                assertTrue(server.awaitCompletion(WAIT, ignored -> {}).successful());
                current.set(server.chatBinding(SETTINGS));
                assertNotNull(current.get());
            }
        });
        assertEquals(2, requests.size());
        return current.get();
    }

    private CodexConversation controls(Binding binding) {
        return new CodexConversation(root, Path.of(System.getProperty("laevateinn.codex.executable")),
                binding, () -> {}, text -> !text.contains("forbidden"));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void resumeAndRevertPreserveTheOriginalAndSendOnlyAnExplicitQuestion() throws Exception {
        var binding = begin();
        var history = controls(binding);
        var snapshot = history.inspect();
        assertEquals(2, snapshot.turnIds().size());
        var before = history.revert(snapshot.turnIds().getLast());
        assertEquals(snapshot.turnIds().subList(0, 1), before.turnIds());
        assertEquals(snapshot, history.inspect());
        assertEquals(2, requests.size());
        var target = root.resolve(UUID.randomUUID().toString());
        CodexRoundProbeTest.runLocal(target, this::respond, server -> {
            server.resumeChat(before.binding(), MODEL, INSTRUCTIONS, 0, 0);
            assertEquals(2, requests.size());
            server.startTurn("Replacement question.", "high");
            var completed = server.awaitCompletion(WAIT, ignored -> {});
            assertTrue(completed.successful());
            assertEquals(11, completed.inputTokens());
            assertEquals(7, completed.outputTokens());
            var next = server.chatBinding(SETTINGS);
            assertEquals(binding.thread(), next.thread());
            assertNotEquals(binding.request(), next.request());
        });
        assertEquals(3, requests.size());
        var sent = requests.getLast().path("input").toString();
        assertTrue(sent.contains("First question.") && sent.contains("Imported question."));
        assertTrue(sent.contains("Replacement question."));
        assertFalse(sent.contains("Second question."));
        assertEquals(binding.request() + " " + binding.thread() + " " + before.binding().digest(),
                Files.readString(target.resolve("resumed-from")));
        var empty = history.revert(snapshot.turnIds().getFirst());
        assertTrue(empty.turnIds().isEmpty());
        CodexRoundProbeTest.runLocal(root.resolve(UUID.randomUUID().toString()), this::respond,
                server -> server.resumeChat(empty.binding(), MODEL, INSTRUCTIONS, 0, 0));
        assertEquals(3, requests.size());
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void nativeQueuePersistsWithoutAutoDrainAndClaimsOnlyTheCheckedEntry() throws Exception {
        var binding = begin();
        var history = controls(binding);
        Entry one = history.add("Same text").queue().getFirst();
        Entry two = history.add("Same text").queue().getLast();
        assertNotEquals(one, two);
        assertEquals(List.of(one, two), controls(binding).inspect().queue());
        assertEquals(List.of(two, one), history.reorder(List.of(two.id(), one.id())).queue());
        var revised = history.update(two, "Revised");
        assertEquals("Revised", revised.queue().getFirst().text());
        assertThrows(IOException.class, () -> history.update(two, "Stale"));
        assertThrows(IOException.class, () -> history.delete(two));
        assertThrows(IOException.class, () -> history.take(two));
        assertThrows(IOException.class, () -> history.revert(revised.turnIds().getFirst()));
        assertEquals(List.of(one), history.take(revised.queue().getFirst()).queue());
        CodexRoundProbeTest.runLocal(root.resolve(UUID.randomUUID().toString()), this::respond,
                server -> server.resumeChat(binding, MODEL, INSTRUCTIONS, 0, 0));
        assertEquals(List.of(one), history.inspect().queue());
        assertEquals(2, requests.size());
        // Restarting with imported pairs can create a different native ID for the same game chat.
        var restarted = new AtomicReference<Binding>();
        CodexRoundProbeTest.runLocal(root.resolve(UUID.randomUUID().toString()), this::respond, server -> {
            server.startChatThread(MODEL, INSTRUCTIONS, 0, 0);
            server.startTurn("Explicitly started.", "high");
            assertTrue(server.awaitCompletion(WAIT, ignored -> {}).successful());
            restarted.set(server.chatBinding(SETTINGS));
        });
        var next = restarted.get();
        assertNotEquals(binding.thread(), next.thread());
        assertEquals(List.of(one), controls(next).inspect().queue());
        var branch = new Binding(binding.request(), binding.thread(), binding.digest(), "f".repeat(64));
        assertTrue(controls(branch).inspect().queue().isEmpty());
        assertTrue(controls(next).delete(one).queue().isEmpty());
        assertThrows(IOException.class, () -> history.add("forbidden"));
        assertFalse(one.toString().contains("Same"));
        assertEquals(3, requests.size());
    }

    private void readCurrentRequest(HttpExchange exchange) throws IOException {
        if (requests.size() != 1) {
            respond(exchange);
            return;
        }
        try (exchange) {
            requests.add(JSON.readTree(exchange.getRequestBody()));
            var args = JSON.createObjectNode();
            args.putArray("reads").addObject().put("path", "request.txt").putNull("offset").putNull("length");
            var call = JSON.createObjectNode().put("type", "function_call").put("namespace", "research_tools")
                    .put("id", "fc_read").put("call_id", "call_read").put("name", "read_files")
                    .put("arguments", "").put("status", "in_progress");
            CodexRoundProbeTest.stream(exchange, """
                    data: {"type":"response.created","response":{"id":"resp_read","status":"in_progress"}}

                    data: {"type":"response.output_item.added","output_index":0,"item":%s}

                    data: {"type":"response.output_item.done","output_index":0,"item":%s}

                    data: {"type":"response.completed","response":{"id":"resp_read","status":"completed","output":[],"usage":{"input_tokens":11,"input_tokens_details":{"cached_tokens":2},"output_tokens":7,"output_tokens_details":{"reasoning_tokens":3},"total_tokens":18}}}

                    """.formatted(call, call.deepCopy().put("arguments", args.toString()).put("status", "completed")));
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void coordinatorRecoveryUsesOnlyTheNewWorkspaceGrant() throws Exception {
        var current = new AtomicReference<Binding>();
        for (int i = 0; i < 2; i++) {
            try (var work = PaperWorkspace.open(Files.createDirectory(root.resolve("workspace" + i)),
                    "Approved materials " + i, "", () -> true)) {
                CodexRoundProbeTest.runLocal(root.resolve(UUID.randomUUID().toString()), this::readCurrentRequest, server -> {
                    server.enableResearchTools(work.tools());
                    if (current.get() == null) server.startCoordinatorThread(MODEL, 0, 0);
                    else server.resumeCoordinator(current.get(), MODEL, 0, 0);
                    server.startCoordinatorTurn("Synthetic instruction.", "Approved input.", "high", work.tools());
                    var completed = server.awaitCompletion(WAIT, ignored -> {});
                    assertTrue(completed.successful());
                    int posts = current.get() == null ? 1 : 2;
                    assertEquals(posts * 11L, completed.inputTokens());
                    assertEquals(posts * 7L, completed.outputTokens());
                    current.set(server.coordinatorBinding(SETTINGS));
                    assertNotNull(current.get());
                });
            }
        }
        assertEquals(3, requests.size());
        var calls = requests.getLast().path("input").valueStream()
                .filter(row -> "function_call_output".equals(row.path("type").textValue())).toList();
        assertEquals(1, calls.size());
        assertEquals("call_read", calls.getFirst().path("call_id").textValue());
        assertEquals(List.of("Approved materials 1"), JSON.readerForListOf(String.class)
                .readValue(calls.getFirst().path("output").textValue()));
        assertFalse(requests.getFirst().path("tools").isEmpty());
        assertEquals(requests.getFirst().path("tools"), requests.getLast().path("tools"));
        assertEquals(2, controls(current.get()).inspect().turnIds().size());
    }
}
