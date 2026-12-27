package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class ResponsesResearchProviderTest {
    private static final Control READY = new Control(() -> true, () -> Duration.ofSeconds(10));
    private static final String COMPLETE = """
            data: {"type":"response.completed","response":{"status":"completed","usage":{"input_tokens":3000000000,"output_tokens":7},"output":[
            {"type":"web_search_call","status":"completed","action":{"type":"search","sources":[{"type":"url","url":"https://math.example.test/tree"}]}},
            {"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"Answer"}]}]}}
            """.replace("\n", "") + "\n\n";
    private final AtomicInteger calls = new AtomicInteger();
    private record Post(List<String> ids, String body) {}
    private final ConcurrentLinkedQueue<Post> posts = new ConcurrentLinkedQueue<>();
    private HttpServer server;
    private Advisor advisor;
    private UUID owner;
    private ResponsesResearchProvider provider;
    private volatile int status = 200;
    private volatile String answer = COMPLETE;

    @BeforeEach void start(@TempDir Path home) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> reply(exchange, 200, """
                {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list","supported_reasoning_levels":["high"]}]}
                """));
        server.createContext("/v1/responses", exchange -> {
            calls.incrementAndGet();
            posts.add(new Post(List.copyOf(exchange.getRequestHeaders().getOrDefault("X-Client-Request-Id", List.of())),
                    new String(exchange.getRequestBody().readAllBytes(), UTF_8)));
            reply(exchange, status, answer);
        });
        server.start();
        advisor = SyntheticAdvisor.open(home, home.resolve("profile"), server.getAddress().getPort());
        owner = advisor.addAccount("合成测试");
        advisor.login(owner);
        advisor.selectAccount(owner);
        provider = new ResponsesResearchProvider(advisor, owner);
    }

    private static void reply(HttpExchange exchange, int code, String body) throws IOException {
        try (exchange) {
            byte[] bytes = body.getBytes(UTF_8);
            exchange.sendResponseHeaders(code, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    @AfterEach void stop() {
        if (advisor != null) advisor.close();
        server.stop(0);
    }

    private Session open() {
        return open(UUID.randomUUID(), "Trees");
    }

    private Session open(UUID id, String input) {
        return provider.open(new Request(id, new Message("Search", input), "gpt-6-astra", "high", true, false));
    }

    private void assertTrace(UUID id) {
        var post = posts.remove();
        assertEquals(List.of(id.toString()), post.ids());
        assertFalse(post.body().contains(id.toString()));
        assertFalse(post.body().contains(owner.toString()));
    }

    @Test void traceComesOnlyFromTheRoundEvenWhenAnEarlierStreamBreaks() throws Exception {
        var first = UUID.nameUUIDFromBytes("first round".getBytes(UTF_8));
        var second = UUID.randomUUID();
        try (var broken = open(first, "Trees\nX-Client-Request-Id: PRIVATE_FAKE");
             var fresh = open(second, "Another question")) {
            answer = """
                    data: {"type":"response.created","response":{"id":"resp_fake","status":"in_progress"}}

                    data: {"type":"response.output_text.delta","delta":"PRIVATE_FRAGMENT"}

                    """;
            var failure = assertThrows(Unavailable.class, () -> broken.execute(READY));
            assertEquals(Delivery.ACCEPTED, failure.delivery());
            assertFalse(failure.toString().contains(first.toString()));
            assertFalse(failure.toString().contains("PRIVATE"));
            assertTrace(first);
            assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class, () -> broken.execute(READY)).delivery());
            answer = COMPLETE;
            assertEquals("Answer", fresh.execute(READY).text());
            assertTrace(second);
            assertEquals(2, calls.get());
            assertTrue(posts.isEmpty());
        }
    }

    @Test void aMissingPlaceholderOrRegistrationIdCannotBeSentOrSilentlyReplaced() {
        assertThrows(NullPointerException.class, () -> open(null, "PRIVATE"));
        for (UUID id : List.of(new UUID(0, 0), UUID.fromString(owner.toString()))) {
            try (var round = open(id, UUID.randomUUID().toString())) {
                var failure = assertThrows(Unavailable.class, () -> round.execute(READY));
                assertEquals(Delivery.REJECTED, failure.delivery());
                assertFalse(failure.toString().contains(id.toString()));
            }
        }
        assertEquals(0, calls.get());
    }

    @Test void aSingleDispatchRetainsTheSearchPagesAndUsage() throws Exception {
        assertEquals("openai.responses", provider.id());
        assertEquals("Responses", provider.label());
        assertEquals(Set.of(Capability.WEB_SEARCH), provider.capabilities());
        try (var round = open()) {
            assertEquals(0, calls.get());
            assertEquals(new Result("Answer", List.of("https://math.example.test/tree"), 3_000_000_000L, 7),
                    round.execute(READY));
            assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class, () -> round.execute(READY)).delivery());
            assertEquals(1, calls.get());
        }
    }

    @Test void preservesTheAdvisorsDeliveryDecisionWithoutRetrying() {
        answer = COMPLETE.replace("web_search_call", "unverified_tool");
        assertEquals(Delivery.ACCEPTED, assertThrows(Unavailable.class, () -> open().execute(READY)).delivery());
        answer = "{}";
        status = 500;
        assertEquals(Delivery.UNKNOWN, assertThrows(Unavailable.class, () -> open().execute(READY)).delivery());
        status = 400;
        assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class, () -> open().execute(READY)).delivery());
        assertEquals(3, calls.get());
    }

    @Test void throttlingPreservesDeliveryWithoutPausingTheAccountOrRetrying() {
        status = 429;
        answer = "{}";
        var refused = assertThrows(Unavailable.class, () -> open().execute(READY));
        assertTrue(refused.rateLimited());
        assertEquals(Delivery.REJECTED, refused.delivery());
        assertFalse(advisor.usageLimited());
        assertEquals(1, calls.get());

        status = 200;
        answer = """
                data: {"type":"response.created","response":{"status":"in_progress"}}

                data: {"type":"response.failed","response":{"error":{"code":"rate_limit_exceeded","message":"PRIVATE"}}}

                """;
        var admitted = assertThrows(Unavailable.class, () -> open().execute(READY));
        assertTrue(admitted.rateLimited());
        assertEquals(Delivery.ACCEPTED, admitted.delivery());
        assertEquals(-1, admitted.inputTokens());
        assertEquals(-1, admitted.outputTokens());
        assertFalse(admitted.getMessage().contains("PRIVATE"));
        assertFalse(advisor.usageLimited());
        assertEquals(2, calls.get());
    }

    @Test void ambiguousServiceErrorsAndExplicitQuotaStopsStayDistinctFromThrottling() {
        status = 503;
        answer = "{\"error\":{\"code\":\"rate_limit_exceeded\"}}";
        var unresolved = assertThrows(Unavailable.class, () -> open().execute(READY));
        assertEquals(Delivery.UNKNOWN, unresolved.delivery());
        assertFalse(unresolved.rateLimited());
        assertFalse(advisor.usageLimited());
        assertEquals(1, calls.get());

        status = 429;
        answer = "{\"error\":{\"code\":\"subscription_sharing_usage_limit_exceeded\"}}";
        var exhausted = assertThrows(Unavailable.class, () -> open().execute(READY));
        assertEquals(Delivery.REJECTED, exhausted.delivery());
        assertFalse(exhausted.rateLimited());
        assertTrue(advisor.usageLimited());
        assertEquals(2, calls.get());
    }

    private void assertWithheld(String body, long input, long output) {
        answer = body;
        try (var session = open()) {
            var failure = assertThrows(Unavailable.class, () -> session.execute(READY));
            assertEquals(Delivery.ACCEPTED, failure.delivery());
            assertEquals(input, failure.inputTokens());
            assertEquals(output, failure.outputTokens());
            assertNull(failure.getCause());
            assertFalse(failure.getMessage().contains("PRIVATE"));
            assertFalse(failure.getMessage().contains("math.example.test"));
        }
    }

    @Test void completedButUnusableAnswersKeepOnlyThisRequestsCounts() {
        String noPage = COMPLETE.replace("https://math.example.test/tree", "file:///PRIVATE");
        assertWithheld(noPage, 3_000_000_000L, 7);
        assertWithheld(COMPLETE.replace("\"search\"", "\"open_page\"").replace("Answer", "PRIVATE"),
                3_000_000_000L, 7);
        assertWithheld(COMPLETE.replace("Answer", " ").replace("3000000000", "0"), 0, 7);
        // A zero-width space passes String.isBlank() but fails the Advisor's readability check.
        assertWithheld(COMPLETE.replace("Answer", "\u200B").replace("3000000000", "16"), 16, 7);
        assertWithheld(noPage.replace("3000000000", "12").replace("\"usage\":{", "\"usage\":{\"total_tokens\":19,"),
                12, 7);
        assertEquals(5, calls.get());
    }

    @Test void missingContradictoryOrIncompleteReceiptsCannotSupplyUsage() {
        String withheld = COMPLETE.replace("Answer", "");
        String counts = "{\"input_tokens\":3000000000,\"output_tokens\":7}";
        for (String invalid : List.of("null", "{}", "{\"input_tokens\":2}", "{\"output_tokens\":7}",
                counts.replace("3000000000", "-1"), counts.replace("3000000000", "0.5"),
                counts.replace("3000000000", "\"2\""), counts.replace("3000000000", Long.toString(Long.MAX_VALUE)),
                counts.replace("{", "{\"total_tokens\":8,"))) {
            assertWithheld(withheld.replace(counts, invalid), -1, -1);
        }
        assertWithheld(COMPLETE.replace("response.completed", "response.created"), -1, -1);
        assertWithheld(COMPLETE + COMPLETE, -1, -1);
        assertEquals(11, calls.get());
    }

    @Test void closingDuringAuthorizationCancelsOnlyThatSessionEvenIfTheCheckConsumesTheInterrupt() throws Exception {
        var reached = new CountDownLatch(1);
        var blocked = new Control(() -> {
            reached.countDown();
            try {
                new CountDownLatch(1).await(5, TimeUnit.SECONDS);
                return fail("close did not interrupt the worker");
            } catch (InterruptedException cancelled) {
                return true;
            }
        }, READY.remaining());
        var first = open();
        try (var workers = Executors.newSingleThreadExecutor()) {
            var attempt = workers.submit(() -> assertThrows(Unavailable.class, () -> first.execute(blocked)));
            assertTrue(reached.await(5, TimeUnit.SECONDS));
            assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class, () -> first.execute(READY)).delivery());
            first.close();
            assertEquals(Delivery.REJECTED, attempt.get().delivery());
            assertEquals(0, calls.get());
            first.close();
            assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class, () -> first.execute(READY)).delivery());
        }
    }

    @Test void aLateCloseAfterSuccessCannotInterruptTheWorkersNextRound() throws Exception {
        var previous = open();
        previous.execute(READY);
        try (var next = open()) {
            var control = new Control(() -> {
                CompletableFuture.runAsync(previous::close).join();
                return !Thread.currentThread().isInterrupted();
            }, READY.remaining());
            assertEquals("Answer", next.execute(control).text());
        }
        assertEquals(2, calls.get());
    }
}
