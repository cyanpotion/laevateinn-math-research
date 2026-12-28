package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
final class ChatCompactionTest {
    private static final Turn OLD = new Turn("甲".repeat(200), "a".repeat(40));
    private static final Turn LAST = new Turn("p".repeat(16), "q".repeat(16));
    private static final List<Turn> HISTORY = List.of(OLD, LAST);

    @ParameterizedTest
    @CsvSource({"200,0,true", "200,999,true", "500,180,true", "500,181,false", "0,0,false"})
    void preflightCountsPendingTextAndUtf8AgainstTheSmallerLimit(long window, long configured, boolean expected)
            throws Exception {
        // 160 + 8 history tokens, 6 prompt tokens and 6 instruction tokens.
        var calls = new AtomicInteger();
        var history = new ArrayList<>(HISTORY);
        var result = ChatCompaction.run(history, "current question........", "i".repeat(24), window, configured,
                text -> text.equals("short"), (instructions, batch, prompt) -> {
                    assertEquals(1, calls.incrementAndGet());
                    assertEquals(List.of(OLD), batch);
                    assertFalse(instructions.contains("current question") || prompt.contains("current question"));
                    assertFalse(instructions.contains("i".repeat(24)));
                    assertThrows(UnsupportedOperationException.class, batch::clear);
                    return "short";
                }, turns -> turns);
        assertEquals(expected ? 1 : 0, calls.get());
        assertEquals(HISTORY, history);
        assertEquals(2, result.size());
        assertSame(LAST, result.getLast());
        if (expected) {
            assertTrue(result.getFirst().question().contains("摘要"));
            assertEquals("short", result.getFirst().answer());
        } else {
            assertEquals(HISTORY, result);
        }
    }

    @ParameterizedTest
    @CsvSource({"19999,true", "20000,false"})
    void recentUserBudgetCountsOnlyQuestionsButNeverSplitsTheBoundaryPair(int newest, boolean keepMiddle)
            throws Exception {
        var first = new Turn("first", "a".repeat(4_100));
        var middle = new Turn("q", "b".repeat(800));
        var last = new Turn("z".repeat(newest * 4), "c");
        var result = ChatCompaction.run(List.of(first, middle, last), "new", "rules", 0, 21_000, text -> true,
                (instructions, batch, prompt) -> {
                    assertEquals(keepMiddle ? List.of(first) : List.of(first, middle), batch);
                    return "summary";
                }, input -> input);
        assertEquals("summary", result.getFirst().answer());
        assertEquals(keepMiddle ? List.of(middle, last) : List.of(last), result.subList(1, result.size()));
    }

    @Test void preflightRollsTheSummaryForwardWithoutReusingItForAnotherConversation() throws Exception {
        var turns = List.of(OLD, new Turn("two", "b".repeat(1000)), new Turn("three", "c".repeat(1500)), LAST);
        var batches = new ArrayList<List<Turn>>();
        var result = ChatCompaction.run(turns, "question", "instructions", 0, 380, text -> true,
                (instructions, batch, prompt) -> {
                    batches.add(batch);
                    return "batch " + batches.size();
                }, input -> input);
        assertEquals(3, batches.size());
        assertEquals(List.of(OLD), batches.getFirst());
        for (int i = 1; i < 3; i++) {
            assertEquals(2, batches.get(i).size());
            assertEquals("batch " + i, batches.get(i).getFirst().answer());
            assertSame(turns.get(i), batches.get(i).getLast());
        }
        assertEquals("batch 3", result.getFirst().answer());
        assertSame(LAST, result.getLast());
        List<Turn> other = ChatCompaction.run(List.of(LAST), "question", "instructions", 0, 380, text -> true,
                (instructions, batch, prompt) -> fail("unexpected summary"), input -> input);
        assertEquals(List.of(LAST), other);
    }

    @Test void actualOverflowShrinksTheRejectedBatchAndCoversEveryTurnBeforeOneRetry() throws Exception {
        var rejected = failure(400, "context_length_exceeded");
        var tooLarge = failure(413, "request_too_large");
        var turns = List.of(OLD, new Turn("two", OLD.answer()), new Turn("three", OLD.question()),
                new Turn("four", OLD.answer()));
        var batches = new ArrayList<List<Turn>>();
        var answers = new ArrayList<List<Turn>>();
        var response = ChatCompaction.run(turns, "new", "rules", 0, 0, text -> true,
                (instructions, batch, prompt) -> {
                    batches.add(batch);
                    if (batches.size() == 1) throw tooLarge;
                    return "covered " + batches.size();
                }, input -> {
                    answers.add(input);
                    if (answers.size() == 1) throw rejected;
                    return "answer";
                });
        assertEquals("answer", response);
        assertEquals(turns, answers.getFirst());
        assertEquals(turns, batches.getFirst());
        var processed = new ArrayList<Turn>();
        for (int i = 1; i < batches.size(); i++) {
            var batch = batches.get(i);
            if (i > 1) assertEquals("covered " + i, batch.getFirst().answer());
            processed.addAll(batch.subList(i > 1 ? 1 : 0, batch.size()));
        }
        assertEquals(turns, processed);
        assertEquals(2, answers.size());
        assertEquals(1, answers.getLast().size());
        assertEquals("covered " + batches.size(), answers.getLast().getFirst().answer());
    }

    @Test void anUnderestimatedPreflightOnlyCompactsTheRemainingSuffixOnRetry() throws Exception {
        var tooLarge = failure(400, "context_length_exceeded");
        var recent = new Turn("recent", "z".repeat(168));
        var calls = new AtomicInteger();
        var summaries = new ArrayList<List<Turn>>();
        var result = ChatCompaction.run(List.of(OLD, recent), "new", "rules", 0, 150, text -> true,
                (instructions, batch, prompt) -> {
                    summaries.add(batch);
                    return "summary " + summaries.size();
                }, input -> {
                    if (calls.incrementAndGet() == 1) {
                        assertSame(recent, input.getLast());
                        throw tooLarge;
                    }
                    return input;
                });
        assertEquals(2, calls.get());
        assertEquals(2, summaries.size());
        assertEquals(List.of(OLD), summaries.getFirst());
        assertEquals("summary 1", summaries.getLast().getFirst().answer());
        assertSame(recent, summaries.getLast().getLast());
        assertEquals(1, result.size());
        assertEquals("summary 2", result.getFirst().answer());
    }

    @Test void anOversizedFinalAnswerRequestIsRetriedAtMostOnceEvenForLocalInputLimits() throws Exception {
        var tooLarge = failure(0, "");
        assertEquals("input_too_long", tooLarge.code());
        var calls = new AtomicInteger();
        var stop = assertThrows(Failure.class, () -> ChatCompaction.run(HISTORY, "new", "rules", 0, 0, text -> true,
                (instructions, batch, prompt) -> "summary", input -> {
                    calls.incrementAndGet();
                    throw tooLarge;
                }));
        assertSame(tooLarge, stop);
        assertEquals(2, calls.get());
    }

    @Test void noHistoryOrAnIndivisibleTurnCannotBeDroppedToFit() throws Exception {
        var tooLarge = failure(422, "context_length_exceeded");
        for (var history : List.of(List.<Turn>of(), List.of(OLD))) {
            var calls = new AtomicInteger();
            var summaries = new AtomicInteger();
            var stop = assertThrows(Failure.class, () -> ChatCompaction.run(history, "new", "rules", 0, 0, text -> true,
                    (instructions, batch, prompt) -> {
                        summaries.incrementAndGet();
                        assertEquals(history, batch);
                        throw tooLarge;
                    }, input -> {
                        calls.incrementAndGet();
                        assertEquals(history, input);
                        throw tooLarge;
                    }));
            assertSame(tooLarge, stop);
            assertEquals(1, calls.get());
            assertEquals(history.size(), summaries.get());
        }
    }

    @ParameterizedTest
    @CsvSource({"400,max_output_tokens", "400,invalid_request_error", "403,context_length_exceeded",
            "429,context_length_exceeded", "503,context_length_exceeded", "429,rate_limit_exceeded"})
    void otherFailuresDoNotAuthorizeCompactionOrReplay(int status, String code) throws Exception {
        var failure = failure(status, code);
        var calls = new AtomicInteger();
        var stop = assertThrows(Failure.class, () -> ChatCompaction.run(HISTORY, "new", "rules", 0, 0, text -> true,
                (instructions, batch, prompt) -> fail("no extra request"), input -> {
                    calls.incrementAndGet();
                    throw failure;
                }));
        assertSame(failure, stop);
        assertEquals(1, calls.get());
    }

    @Test void unsafeEmptyOrIneffectiveSummariesNeverReachAnotherRequest() {
        for (String returned : List.of("PRIVATE", " ", "too long".repeat(500))) {
            var calls = new AtomicInteger();
            var stop = assertThrows(Advisor.Notice.class, () -> ChatCompaction.run(HISTORY, "new", "rules", 0, 100,
                    text -> !text.contains("PRIVATE"), (instructions, batch, prompt) -> {
                        calls.incrementAndGet();
                        return returned;
                    }, input -> fail("unusable summary")));
            assertEquals(1, calls.get());
            assertFalse(stop.getMessage().contains("PRIVATE"));
            assertNull(stop.getCause());
        }
    }

    @Test void refusalDuringSummaryIsNotMistakenForAnAnswerOverflow() throws Exception {
        var refusal = failure(429, "rate_limit_exceeded");
        var summaries = new AtomicInteger();
        var stop = assertThrows(Failure.class, () -> ChatCompaction.run(HISTORY, "new", "rules", 0, 100, text -> true,
                (instructions, batch, prompt) -> {
                    summaries.incrementAndGet();
                    throw refusal;
                }, input -> fail("refused")));
        assertSame(refusal, stop);
        assertEquals(1, summaries.get());
    }

    @Test void interruptionDuringCompactionStopsBeforeTheNextSend() {
        try {
            assertThrows(InterruptedException.class, () -> ChatCompaction.run(HISTORY, "new", "rules", 0, 100,
                    text -> true, (instructions, batch, prompt) -> {
                        Thread.currentThread().interrupt();
                        return "summary";
                    }, input -> fail("cancelled")));
        } finally {
            Thread.interrupted();
        }
    }

    // Use the production failure classifier with synthetic local responses, including a preflight refusal.
    private static Failure failure(int status, String code) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                byte[] bytes = ("{\"error\":{\"code\":\"" + code + "\"}}").getBytes(UTF_8);
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try (var client = LoopbackResponses.constrained(server.getAddress().getPort())) {
            String prompt = status == 0 ? "x".repeat(1024) : "prompt";
            var failure = assertThrows(Failure.class, () -> client.respondOnce("local", "model", "high",
                    "rules", List.of(), prompt, false, ignored -> { }, null));
            assertEquals(status, failure.status());
            return failure;
        } finally {
            server.stop(0);
        }
    }
}
