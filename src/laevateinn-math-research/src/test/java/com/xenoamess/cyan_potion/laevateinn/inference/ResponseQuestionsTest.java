package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Card;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Status;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Kind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.laevateinn.inference.ResponseTransport.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class ResponseQuestionsTest {
    private static final String ASK = """
            {"questions":[
              {"id":"first","header":"Choose","question":"Which?","options":[{"label":"A","description":"Alpha"}]},
              {"id":"second","header":"Next","question":"What next?","options":[{"label":"B","description":"Beta"}]}
            ]}
            """;
    private static final String ASYNC = "{\"questions\":[{\"title\":\"What next?\",\"options\":[\"A\",\"B\"]}]}";
    private static final String FINAL = """
            {"type":"message","role":"assistant","status":"completed","phase":"final_answer","content":[{"type":"output_text","text":"done"}]}""";
    private static final String PRIVATE = "private-marker";
    private final ConcurrentLinkedQueue<String> replies = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<JsonNode> requests = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<String> ids = new ConcurrentLinkedQueue<>();
    private final List<Card> cards = new ArrayList<>();
    private final List<String> confirmed = new ArrayList<>();
    private final List<String> previews = new ArrayList<>();
    private final AtomicBoolean authorized = new AtomicBoolean(true);
    private Consumer<Card> display = card -> {};
    private int status = 200;
    private HttpServer server;
    private ResponsesClient client;
    private final ResponseActivity listener = new ResponseActivity() {
        @Override public ResponseQuestions.Channel questions() {
            return new ResponseQuestions.Channel(card -> {
                cards.add(card);
                card.onConfirmation(confirmed::add);
                display.accept(card);
            }, text -> !text.contains(PRIVATE), () -> {
                if (!authorized.get()) throw new CancellationException();
            }, "Feature unavailable");
        }
        @Override public void accept(String text) { previews.add(text); }
        @Override public void activity(Phase phase) {}
    };

    @BeforeEach void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                ids.add(exchange.getRequestHeaders().getFirst("X-Client-Request-Id"));
                requests.add(JSON.readTree(exchange.getRequestBody()));
                String reply = replies.poll();
                if (reply == null) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                var bytes = reply.getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", status == 200 ? "text/event-stream" : "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        client = LoopbackResponses.open(server.getAddress().getPort());
    }

    @AfterEach void stop() {
        client.close();
        server.stop(0);
    }

    private static ObjectNode call(String name, String args) {
        return JSON.createObjectNode().put("type", "function_call").put("id", "item")
                .put("call_id", "call").put("status", "completed").put("name", name).put("arguments", args);
    }

    private static ObjectNode ask() {
        return call("request_user_input", ASK).put("namespace", "message_user");
    }

    private static String complete(Object... items) {
        var response = JSON.createObjectNode().put("status", "completed").put("id", "resp_test");
        var output = response.putArray("output");
        for (var item : items) {
            try {
                output.add(item instanceof JsonNode value ? value : JSON.readTree(item.toString()));
            } catch (IOException invalid) { throw new AssertionError(invalid); }
        }
        return "data: {\"type\":\"response.completed\",\"response\":" + response + "}\n\n";
    }

    private ResponsesClient.Result chat() throws Exception {
        return client.respondChat("synthetic", "model", "high", "rules", List.of(), "prompt", false,
                listener, null, () -> {});
    }

    @Test void twoAnswersAreConfirmedOnlyOnceAfterReconnect() throws Exception {
        var reasoning = JSON.createObjectNode().put("type", "reasoning").put("id", "reason")
                .put("encrypted_content", "opaque").put("content", PRIVATE);
        replies.add(complete(reasoning, ask()));
        replies.add("data: {\"type\":\"response.output_text.delta\",\"delta\":\"unfinished\"}\n\n");
        replies.add(complete(FINAL));
        display = card -> {
            assertFalse(card.submit(List.of("A")));
            assertFalse(card.submit(List.of("A", PRIVATE)));
            assertTrue(card.submit(List.of("A", "自由回答")));
            assertEquals(Status.SENDING, card.status());
            assertFalse(card.submit(List.of("A", "duplicate")));
            assertTrue(confirmed.isEmpty());
        };
        var result = chat();
        assertEquals("done", result.text());
        assertEquals(2, result.requests());
        assertEquals(3, requests.size());
        assertEquals(1, cards.size());
        assertEquals(Status.SENT, cards.getFirst().status());
        assertEquals(List.of("> Which?\n\nA\n\n> What next?\n\n自由回答"), confirmed);
        assertFalse(requests.toString().contains(PRIVATE));
        assertFalse(previews.toString().contains("opaque"));
        assertNotEquals(ids.remove(), ids.peek());
        assertEquals(ids.remove(), ids.remove());
        assertFalse(requests.remove().path("parallel_tool_calls").asBoolean(true));
        for (var request : requests) {
            assertEquals("opaque", request.at("/input/1/encrypted_content").textValue());
            assertEquals("function_call_output", request.at("/input/3/type").textValue());
            var value = JSON.readTree(request.at("/input/3/output").textValue());
            assertEquals("A", value.at("/answers/first/answers/0").textValue());
            assertEquals("自由回答", value.at("/answers/second/answers/0").textValue());
        }
    }

    @Test void skipAndLateAnswerNeverCreateAnExtraRequest() throws Exception {
        var later = call("request_user_input_async", ASYNC).put("call_id", "next");
        replies.add(complete(ask()));
        replies.add(complete(later));
        replies.add(complete(FINAL));
        display = card -> { if (!card.async()) assertTrue(card.submit(List.of())); };
        assertEquals("done", chat().text());
        assertEquals(3, requests.size());
        requests.remove();
        assertEquals("{\"answers\":{}}", requests.remove().at("/input/2/output").textValue());
        assertEquals(Status.DISMISSED, cards.getFirst().status());
        assertEquals(Status.EXPIRED, cards.getLast().status());
        assertFalse(cards.getLast().submit(List.of("Too late")));
        assertTrue(confirmed.isEmpty());
    }

    @Test void asyncAnswerIsNewUserInputOnlyOnAnExistingContinuation() throws Exception {
        replies.add(complete(call("request_user_input_async", ASYNC)));
        replies.add(complete(FINAL));
        display = card -> assertTrue(card.submit(List.of("Free answer")));
        assertEquals("done", chat().text());
        assertEquals(2, requests.size());
        requests.remove();
        var request = requests.remove();
        assertEquals("{\"accepted\":true}", request.at("/input/2/output").textValue());
        assertEquals("user", request.at("/input/3/role").textValue());
        var answer = JSON.readTree(request.at("/input/3/content").textValue().lines().toList().get(1)).get(0);
        assertEquals("[\"request_user_input_async\",\"call\",0]", answer.path("questionItemId").textValue());
        assertEquals("Free answer", answer.path("answer").textValue());
        assertEquals(1, confirmed.size());
    }

    @Test void sameIdCannotAskTwice() {
        replies.add(complete(ask()));
        replies.add(complete(ask()));
        display = card -> assertTrue(card.submit(List.of("A", "B")));
        assertEquals(Kind.TOOL, assertThrows(Failure.class, this::chat).kind());
        assertEquals(1, cards.size());
        assertEquals(2, requests.size());
    }

    @Test void revokingWhileWaitingEndsTheCardAndNeverSends() throws Exception {
        replies.add(complete(ask()));
        var waiting = new LinkedBlockingQueue<Card>();
        display = waiting::add;
        var call = new java.util.concurrent.FutureTask<>(this::chat);
        Thread.startVirtualThread(call);
        var card = waiting.poll(4, TimeUnit.SECONDS);
        assertNotNull(card);
        authorized.set(false);
        assertInstanceOf(CancellationException.class, assertThrows(java.util.concurrent.ExecutionException.class,
                () -> call.get(3, TimeUnit.SECONDS)).getCause());
        assertEquals(Status.EXPIRED, card.status());
        assertFalse(card.submit(List.of("A", "B")));
        assertEquals(1, requests.size());
    }

    @Test void revokingAfterSubmitPreventsDispatchAndConfirmation() {
        replies.add(complete(ask()));
        display = card -> {
            assertTrue(card.submit(List.of("A", "B")));
            authorized.set(false);
        };
        assertThrows(CancellationException.class, this::chat);
        assertEquals(Status.EXPIRED, cards.getFirst().status());
        assertTrue(confirmed.isEmpty());
        assertEquals(1, requests.size());
    }

    @Test void truncatedQuestionsCannotBeDisplayedOrBecomeRecoveryText() throws Exception {
        replies.add("data: {\"type\":\"response.output_item.done\",\"output_index\":0,\"item\":" + ask() + "}\n\n");
        replies.add(complete(FINAL));
        assertEquals("done", chat().text());
        assertTrue(cards.isEmpty());
        assertEquals(2, requests.size());
        assertEquals(requests.remove().path("input"), requests.remove().path("input"));
    }

    @Test void invalidMixedPrivateOrUnapprovedCallsStayIsolated() throws Exception {
        var unknown = JSON.createObjectNode().put("type", "new_output");
        for (String bad : List.of(complete(ask().put("namespace", "other")), complete(ask().put("status", "pending")),
                complete(ask().put("arguments", ASK.replace("second", "first"))),
                complete(ask().put("arguments", ASK.replace("Which?", PRIVATE))),
                complete(ask().put("arguments", ASK.replace("\"questions\":", "\"extra\":1,\"questions\":"))),
                complete(ask(), ask().put("call_id", "second")), complete(ask(), unknown, FINAL),
                complete(call("exec_command", "{}")), complete(call("send_message_to_user_async", "{}")),
                complete(call("request_user_input_async", "{\"questions\":[{\"title\":\"A?\",\"options\":[]}]}")))) {
            replies.add(bad);
            assertThrows(Failure.class, this::chat);
        }
        replies.add(complete(ask()));
        assertThrows(Failure.class, () -> client.respondOnce("synthetic", "model", "high", "rules",
                "question", false, listener, null));
        assertFalse(requests.stream().toList().getLast().has("tools"));
        assertTrue(cards.isEmpty());
    }

    @Test void refusalUnknownOutputAndHiddenContentStopWithoutReplaying() throws Exception {
        replies.add(complete("{\"type\":\"refusal\"}", FINAL));
        assertEquals(Kind.RESTRICTED, assertThrows(Failure.class, this::chat).kind());
        replies.add(complete("{\"type\":\"future_tool\"}", FINAL));
        var unknown = assertThrows(Failure.class, this::chat);
        assertEquals(Kind.UNSUPPORTED, unknown.kind());
        assertEquals("unknown_output_item", unknown.code());
        var hidden = (ObjectNode) JSON.readTree(FINAL.replace("done", PRIVATE));
        hidden.putObject("moderation").putObject("display").put("mode", "hide");
        replies.add("data: {\"type\":\"response.output_item.done\",\"output_index\":0,\"item\":" + hidden
                + "}\n\n" + complete(hidden));
        assertEquals(Kind.RESTRICTED, assertThrows(Failure.class, this::chat).kind());
        assertTrue(previews.isEmpty());
        assertEquals(3, requests.size());
        assertTrue(cards.isEmpty());
    }

    @Test void outOfBandSnapshotNeverSuppliesTheAnswerOrPreview() throws Exception {
        var notice = (ObjectNode) JSON.readTree(FINAL.replace("done", PRIVATE));
        notice.put("delivery", "async");
        replies.add("data: {\"type\":\"response.output_item.done\",\"output_index\":0,\"item\":" + notice
                + "}\n\n" + complete(notice, FINAL));
        assertEquals("done", chat().text());
        assertEquals(List.of("done"), previews);
        replies.add(complete(notice));
        assertEquals(Kind.INCOMPLETE, assertThrows(Failure.class, this::chat).kind());
    }

    @ParameterizedTest
    @CsvSource({"400,unsupported_parameter,tools,UNSUPPORTED", "422,unsupported_value,tools,FAILED",
            "400,subscription_sharing_route_not_supported,route,UNSUPPORTED",
            "400,subscription_sharing_unsupported_capability,features,UNSUPPORTED",
            "400,unsupported_parameter,reasoning.effort,MODEL", "403,unknown,p,RESTRICTED",
            "401,unknown,p,AUTHORIZATION", "429,unknown,p,RATE_LIMIT", "418,unknown,p,FAILED"})
    void unsupportedDoesNotDowngradeSilently(int http, String code, String param, Kind expected) {
        status = http;
        replies.add("{\"error\":{\"code\":\"" + code + "\",\"param\":\"" + param + "\",\"message\":\"" + PRIVATE + "\"}}");
        Failure failure = assertThrows(Failure.class, this::chat);
        assertEquals(expected, failure.kind());
        assertEquals(http, failure.status());
        assertFalse(failure.toString().contains(PRIVATE));
        assertEquals(1, requests.size());
        if (expected == Kind.UNSUPPORTED || failure.unsupportedParameter()) {
            assertEquals(1, cards.size());
            assertEquals("Feature unavailable", cards.getFirst().notice());
        } else assertTrue(cards.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"refusal", "content_policy_violation", "usage_limit_exceeded",
            "gateway_spend_limit_exceeded", "project_spend_limit_exceeded", "invalid_token"})
    void terminalErrorsNeverAuthorizeAPost(String code) {
        replies.add("data: {\"type\":\"response.failed\",\"response\":{\"status\":\"failed\",\"error\":{\"code\":\""
                + code + "\",\"message\":\"" + PRIVATE + "\"}}}\n\n");
        assertThrows(Failure.class, this::chat);
        assertEquals(1, requests.size());
        assertTrue(cards.isEmpty());
    }
}
