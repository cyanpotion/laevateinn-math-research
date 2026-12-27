package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Native app-server with a synthetic Responses endpoint. URLs are data and are never fetched. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
final class CodexWebSearchProbeTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String INSTRUCTIONS = "Check the synthetic references.";
    private static final String INPUT = "Compare HTTP specifications.";
    private static final String ANSWER = "Comparison complete.";
    private static final String OPENED = "https://www.rfc-editor.org/rfc/rfc9110.html";
    private static final String FOUND = "https://www.rfc-editor.org/rfc/rfc9112.html";
    private static final String QUERY = "https://www.rfc-editor.org/rfc/rfc9111.html";

    private record Call(String status, Map<String, ?> action) {}
    private static final Call SEARCH = new Call("completed", Map.of("type", "search", "query", QUERY,
            "queries", List.of(QUERY), "sources", List.of(Map.of("type", "url", "url", QUERY))));
    private static final Call OPEN = new Call("completed", Map.of("type", "open_page", "url", OPENED));
    private static final Call FIND = new Call("completed", Map.of("type", "find_in_page", "url", FOUND,
            "pattern", "HTTP"));

    @Test void confirmedPageActionsReachTheFinalAnswer(@TempDir Path root) throws Exception {
        var result = run(root, true, SEARCH, OPEN, FIND);
        assertTrue(result.successful());
        assertEquals(ANSWER, result.text());
        assertEquals(List.of(OPENED, FOUND), result.searchSources());
        assertEquals(11, result.inputTokens());
        assertEquals(7, result.outputTokens());
    }

    @Test void aUrlInTheQueryDoesNotProveThatCodexOpenedIt(@TempDir Path root) throws Exception {
        // 0.180.0 drops action.sources when converting a search into an app-server event.
        var result = run(root, true, SEARCH);
        assertTrue(result.successful());
        assertEquals(ANSWER, result.text());
        assertTrue(result.searchSources().isEmpty());
    }

    @Test void aFailedPageCanStillEmitItemCompletedButCannotSupplyASource(@TempDir Path root) throws Exception {
        // The rawResponseItem/completed event retains the status omitted from item/completed.
        var result = run(root, true, new Call("failed", OPEN.action()), FIND);
        assertTrue(result.successful());
        assertEquals(List.of(FOUND), result.searchSources());
    }

    @Test void disconnectAfterTheLastItemDiscardsThePreviewAndSources(@TempDir Path root) throws Exception {
        var result = run(root, false, OPEN);
        assertFalse(result.successful());
        assertEquals("failed", result.status());
        assertTrue(result.acceptedBeforeFailure());
        assertEquals("", result.text());
        assertTrue(result.searchSources().isEmpty());
    }

    private static CodexAppServer.Completion run(Path root, boolean terminal, Call... calls) throws Exception {
        var requests = new ConcurrentLinkedQueue<JsonNode>();
        var completion = new AtomicReference<CodexAppServer.Completion>();
        String response = response(terminal, calls);
        CodexRoundProbeTest.runLocal(root, true, exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                CodexRoundProbeTest.stream(exchange, response);
            }
        }, server -> {
            server.startRoundThread("gpt-5.4", INSTRUCTIONS);
            server.startTurn(INPUT, "high");
            var preview = new StringBuilder();
            var expected = new ArrayList<>(List.of(Phase.CONNECTED, Phase.ACCEPTED));
            for (var call : calls) {
                expected.add(Phase.SEARCHING);
                if (call.status().equals("completed")) expected.add(Phase.SEARCHED);
            }
            var phases = new ArrayList<Phase>();
            completion.set(server.awaitCompletion(Duration.ofSeconds(15), new ResponseActivity() {
                @Override public void activity(Phase phase) { phases.add(phase); }
                @Override public void accept(String delta) {
                    assertEquals(expected, phases);
                    preview.append(delta);
                }
            }));
            assertEquals(expected, phases);
            assertEquals(ANSWER, preview.toString());
        });
        assertEquals(1, requests.size());
        CodexRoundProbeTest.checkRequest(root, requests.remove(), true, INSTRUCTIONS, INPUT);
        return completion.get();
    }

    private static String response(boolean terminal, Call[] calls) throws IOException {
        var stream = new StringBuilder();
        var output = new ArrayList<Object>();
        event(stream, Map.of("type", "response.created", "response", Map.of("id", "resp_test", "status", "in_progress")));
        for (int i = 0; i < calls.length; i++) {
            String id = "ws_" + i;
            event(stream, Map.of("type", "response.output_item.added", "output_index", i,
                    "item", Map.of("type", "web_search_call", "id", id, "status", "in_progress")));
            for (String phase : List.of("in_progress", "searching", calls[i].status())) {
                event(stream, Map.of("type", "response.web_search_call." + phase, "output_index", i, "item_id", id));
            }
            var item = Map.of("type", "web_search_call", "id", id, "status", calls[i].status(),
                    "action", calls[i].action());
            event(stream, Map.of("type", "response.output_item.done", "output_index", i, "item", item));
            output.add(item);
        }
        var message = JSON.createObjectNode().put("type", "message").put("id", "msg_test")
                .put("role", "assistant").put("phase", "final_answer");
        var content = message.putArray("content");
        event(stream, Map.of("type", "response.output_item.added", "output_index", calls.length, "item", message));
        event(stream, Map.of("type", "response.output_text.delta", "item_id", "msg_test",
                "output_index", calls.length, "content_index", 0, "delta", ANSWER));
        content.addObject().put("type", "output_text").put("text", ANSWER);
        event(stream, Map.of("type", "response.output_item.done", "output_index", calls.length, "item", message));
        output.add(message);
        if (terminal) {
            var usage = Map.of("input_tokens", 11, "input_tokens_details", Map.of("cached_tokens", 2),
                    "output_tokens", 7, "output_tokens_details", Map.of("reasoning_tokens", 3), "total_tokens", 18);
            event(stream, Map.of("type", "response.completed", "response", Map.of("id", "resp_test",
                    "status", "completed", "output", output, "usage", usage)));
        }
        return stream.toString();
    }

    private static void event(StringBuilder stream, Map<String, ?> data) throws IOException {
        stream.append("data: ").append(JSON.writeValueAsString(data)).append("\n\n");
    }
}
