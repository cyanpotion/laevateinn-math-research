package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseQuestions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.*;

/** Identical prompt, model, synthetic credentials, sparse SSE and local responses on both paths. */
@Timeout(45)
final class ResponseQuestionParityTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PROMPT = "Explain how to count the edges of a finite tree. Ask which case first.";
    private static final String RULES = "Use a short explanation.";
    private static final String ANSWER = "A tree with n vertices has n − 1 edges.";
    private static final String MODEL = "gpt-5.4";
    private static final String ASK = """
            {"questions":[{"id":"case","header":"Case","question":"Which case?",
            "options":[{"label":"One vertex","description":"Start small"},{"label":"General","description":"All sizes"}]}]}
            """;
    private final String token = "synthetic-" + UUID.randomUUID();
    private final ConcurrentLinkedQueue<JsonNode> requests = new ConcurrentLinkedQueue<>();
    private final List<CodexQuestions.Card> cards = new ArrayList<>();

    private void serve(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!("Bearer " + token).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            requests.add(JSON.readTree(exchange.getRequestBody()));
            int i = requests.size();
            var item = JSON.createObjectNode().put("id", "item_" + i).put("status", "completed");
            if (i <= 3) {
                item.put("type", "function_call").put("call_id", "call_" + i);
                switch (i) {
                    case 1 -> item.put("namespace", "message_user").put("name", "request_user_input").put("arguments", ASK);
                    case 2 -> item.put("name", "request_user_input_async")
                            .put("arguments", "{\"questions\":[{\"title\":\"What next?\"}]}");
                    case 3 -> item.put("name", "send_message_to_user_async")
                            .put("arguments", "{\"message\":\"Checking the base case.\"}");
                }
            } else {
                item.put("type", "message").put("phase", "final_answer").put("role", "assistant")
                        .putArray("content").addObject().put("type", "output_text").put("text", ANSWER);
            }
            CodexRoundProbeTest.stream(exchange, """
                    data: {"type":"response.created","response":{"id":"resp_%1$d","status":"in_progress"}}

                    data: {"type":"response.output_item.done","output_index":0,"item":%2$s}

                    data: {"type":"response.completed","response":{"id":"resp_%1$d","status":"completed","output":[],"usage":{"input_tokens":9,"input_tokens_details":{"cached_tokens":1},"output_tokens":4,"output_tokens_details":{"reasoning_tokens":2},"total_tokens":13}}}

                    """.formatted(i, item));
        }
    }

    private void display(CodexQuestions.Card card) {
        cards.add(card);
        if (!card.async()) {
            assertTrue(card.submit(List.of("One vertex")));
            assertFalse(card.submit(List.of("General")));
        }
    }

    private void check() {
        assertEquals(4, requests.size());
        var first = requests.remove();
        assertTrue(first.path("input").toString().contains(PROMPT));
        for (String name : List.of("request_user_input", "request_user_input_async", "send_message_to_user_async"))
            assertTrue(first.path("tools").toString().contains(name), name);
        assertTrue(requests.remove().path("input").toString().contains("\\\"answers\\\":[\\\"One vertex\\\"]"));
        for (int i = 2; i <= 3; i++) {
            String id = "call_" + i;
            var result = requests.remove().path("input").valueStream()
                    .filter(item -> id.equals(item.path("call_id").textValue())
                            && "function_call_output".equals(item.path("type").textValue())).findFirst().orElseThrow();
            assertEquals("{\"accepted\":true}", result.path("output").textValue());
        }
        assertEquals(3, cards.size());
        assertEquals(CodexQuestions.Status.SENT, cards.getFirst().status());
        assertTrue(cards.get(1).async());
        assertEquals("What next?", cards.get(1).questions().getFirst().title());
        assertEquals(CodexQuestions.Status.EXPIRED, cards.get(1).status());
        assertFalse(cards.get(1).submit(List.of("Late")));
        assertTrue(cards.get(1).followUp(List.of("Late")).contains("call_2"));
        assertTrue(cards.getLast().questions().isEmpty());
        assertEquals("Checking the base case.", cards.getLast().notice());
    }

    @Test void direct() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", this::serve);
        server.start();
        var channel = new ResponseQuestions.Channel(this::display, text -> true, () -> {}, "Unavailable");
        var listener = new ResponseActivity() {
            @Override public ResponseQuestions.Channel questions() { return channel; }
            @Override public void accept(String text) { assertEquals(ANSWER, text); }
            @Override public void activity(Phase phase) { }
        };
        try (var client = LoopbackResponses.open(server.getAddress().getPort())) {
            var reply = client.respondChat(token, MODEL, "high", RULES, List.of(), PROMPT, false, listener, null, () -> {});
            assertEquals(ANSWER, reply.text());
            assertEquals(4, reply.requests());
            assertEquals(36, reply.inputTokens());
            assertEquals(16, reply.outputTokens());
            check();
        } finally {
            server.stop(0);
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void bundledCodex(@TempDir Path root) throws Exception {
        CodexRoundProbeTest.runLocal(root, token, this::serve, server -> {
            server.questions(this::display, CodexQuestions.Send::run);
            server.startRoundThread(MODEL, RULES);
            server.startTurn(PROMPT, "high");
            assertEquals(ANSWER, server.awaitCompletion(Duration.ofSeconds(20), ignored -> {}).text());
        });
        check();
    }
}
