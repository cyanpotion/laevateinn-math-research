package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

public class CodexQuestionsTest {
    public static void interact(Path root, java.util.function.Consumer<CodexQuestions.Card> listener, Runnable ui)
            throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        try (var server = wire.openTurn(root)) {
            var ready = new java.util.concurrent.CountDownLatch(1);
            server.questions(card -> { listener.accept(card); ready.countDown(); }, CodexQuestions.Send::run);
            var collect = new java.util.concurrent.FutureTask<>(() ->
                    server.awaitCompletion(Duration.ofSeconds(30), ignored -> {}));
            Thread.startVirtualThread(collect);
            wire.send(REQUEST);
            assertTrue(ready.await(5, java.util.concurrent.TimeUnit.SECONDS));
            ui.run();
            var result = wire.reply("question-1").at("/result/answers");
            assertEquals("B", result.at("/q/answers/0").asText());
            assertEquals("保持自由", result.at("/other/answers/0").asText());
            wire.send(DONE);
            assertEquals("done", collect.get().text());
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String REQUEST = """
            {"id":"question-1","method":"item/tool/requestUserInput","params":{"threadId":"T","turnId":"A","itemId":"call","isBlocking":false,"questions":[{"id":"q","question":"Which?","header":"Pick","options":[{"label":"A","description":"First"},{"label":"B","description":"Second"}]},{"id":"other","question":"What next?","isOther":true}]}}
            """;
    private static final String ASYNC = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"ask","delivery":"async","phase":"final_answer","text":"Which?","questions":[{"title":"Which?","options":["A","B"]}]}}}
            """;
    private static final String DONE = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"reply","phase":"final_answer","text":"done"}}}
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;

    @Test void twoAnswersByIdOnlyOnce(@TempDir Path root) throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        try (var server = wire.openTurn(root)) {
            var count = new AtomicInteger();
            server.questions(card -> {
                count.incrementAndGet();
                assertFalse(card.async());
                assertFalse(card.blocking());
                assertFalse(card.submit(List.of("X", "text")));
                assertFalse(card.submit(List.of("A")));
                assertTrue(card.submit(List.of("B", "下一步")));
                assertFalse(card.submit(List.of("A", "again")));
            }, CodexQuestions.Send::run);
            wire.send(REQUEST + REQUEST + DONE);
            assertEquals("done", server.awaitCompletion(Duration.ofSeconds(5), ignored -> {}).text());
            var answers = wire.reply("question-1").at("/result/answers");
            assertEquals("B", answers.at("/q/answers/0").asText());
            assertEquals("下一步", answers.at("/other/answers/0").asText());
            assertEquals(1, count.get());
        }
    }

    @Test void independentSteerAndRealFinal(@TempDir Path root) throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        try (var server = wire.openTurn(root)) {
            var count = new AtomicInteger();
            server.questions(card -> {
                count.incrementAndGet();
                assertTrue(card.async());
                assertTrue(card.submit(List.of("Other")));
            }, CodexQuestions.Send::run);
            wire.send(ASYNC.replace("item/completed", "item/started") + ASYNC + ASYNC + """
                    {"id":4,"result":{"turnId":"A"}}
                    """ + DONE);
            assertEquals("done", server.awaitCompletion(Duration.ofSeconds(5), ignored -> {}).text());
            assertEquals(1, count.get());
            var send = wire.sent(4);
            assertEquals("turn/steer", send.path("method").asText());
            assertEquals("A", send.at("/params/expectedTurnId").asText());
            String envelope = send.at("/params/input/0/text").asText();
            var answer = JSON.readTree(envelope.lines().toList().get(1)).get(0);
            assertEquals("[\"request_user_input_async\",\"ask\",0]", answer.path("questionItemId").asText());
            assertEquals("Other", answer.path("answer").asText());
        }
    }

    @Test void expiredAndUnrelatedCardsNeverAnswer(@TempDir Path root) throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        try (var server = wire.openTurn(root)) {
            var cards = new ConcurrentLinkedQueue<CodexQuestions.Card>();
            server.questions(cards::add, CodexQuestions.Send::run);
            wire.send(REQUEST.replace("question-1", "wrong").replace("\"A\",\"itemId\"", "\"Z\",\"itemId\"")
                    + REQUEST + """
                    {"method":"serverRequest/resolved","params":{"threadId":"T","requestId":"question-1"}}
                    """ + ASYNC + DONE.substring(DONE.indexOf("{\"method\":\"turn/completed")));
            assertFalse(server.awaitCompletion(Duration.ofSeconds(5), ignored -> {}).successful());
            assertTrue(wire.reply("wrong").at("/result/answers").isEmpty());
            assertEquals(2, cards.size());
            for (var card : cards) {
                assertEquals(CodexQuestions.Status.EXPIRED, card.status());
                assertFalse(card.submit(List.of()));
            }
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void actualCliAsksAndContinues(@TempDir Path root) throws Exception {
        var requests = new ConcurrentLinkedQueue<String>();
        var cards = new ConcurrentLinkedQueue<CodexQuestions.Card>();
        CodexRoundProbeTest.runLocal(root, exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()).toString());
                int index = requests.size();
                var item = JSON.createObjectNode();
                if (index <= 2) {
                    String args = index == 1
                            ? "{\"questions\":[{\"id\":\"color\",\"header\":\"Test\",\"question\":\"Which?\",\"options\":[{\"label\":\"Mint\",\"description\":\"Green\"},{\"label\":\"Sand\",\"description\":\"Warm\"}]}]}"
                            : "{\"questions\":[{\"title\":\"Next?\",\"options\":[\"A\",\"B\"]}]}";
                    item.put("type","function_call").put("call_id","call_result_" + index)
                            .put("name", index == 1 ? "request_user_input" : "request_user_input_async")
                            .put("arguments",args);
                } else {
                    item.put("type","message").put("id","done").put("role","assistant").put("phase","final_answer");
                    item.putArray("content").addObject().put("type","output_text").put("text","done");
                }
                CodexRoundProbeTest.stream(exchange, """
                        data: {"type":"response.created","response":{"id":"resp_%d","status":"in_progress"}}

                        data: {"type":"response.output_item.done","output_index":0,"item":%s}

                        data: {"type":"response.completed","response":{"id":"resp_%d","status":"completed","output":[],"usage":{"input_tokens":11,"input_tokens_details":{"cached_tokens":2},"output_tokens":7,"output_tokens_details":{"reasoning_tokens":3},"total_tokens":18}}}

                        """.formatted(index, item, index));
            }
        }, server -> {
            server.questions(card -> {
                cards.add(card);
                if (!card.async()) assertTrue(card.submit(List.of("Mint")));
            }, CodexQuestions.Send::run);
            server.startRoundThread("gpt-5.4", "Local question test.");
            server.startTurn("Ask me.", "high");
            assertEquals("done", server.awaitCompletion(Duration.ofSeconds(15), ignored -> {}).text());
        });
        assertEquals(3, requests.size());
        assertTrue(requests.remove().contains("request_user_input_async"));
        assertTrue(requests.remove().contains("\\\"answers\\\":[\\\"Mint\\\"]"));
        assertTrue(requests.remove().contains("accepted"));
        assertEquals(2, cards.size());
        var rpc = cards.remove();
        assertFalse(rpc.async());
        assertFalse(rpc.blocking()); // The native Default and Plan modes set this differently.
        assertTrue(cards.remove().async());
    }
}
