package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Control;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Posts;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Request;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ResponsesResearchStallTest {
    private static final Control READY = new Control(() -> true, () -> Duration.ofMinutes(8));
    private static final String SEARCH = """
            data: {"type":"response.web_search_call.searching","item_id":"search"}

            """;
    private static final String COMPLETE = """
            data: {"type":"response.completed","response":{"status":"completed","output":[
            data: {"type":"web_search_call","status":"completed","action":{"type":"search","sources":[{"type":"url","url":"https://math.example.test/tree"}]}},
            data: {"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"Answer"}]}]}}

            """;
    private final LinkedBlockingQueue<HttpExchange> posts = new LinkedBlockingQueue<>();
    private HttpServer server;
    private Advisor advisor;
    private ResponsesResearchProvider provider;

    @BeforeEach void start(@TempDir Path home) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                byte[] body = """
                        {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list","supported_reasoning_levels":["high"]}]}
                        """.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.createContext("/v1/responses", posts::add);
        server.start();
        advisor = SyntheticAdvisor.open(home, home.resolve("profile"), server.getAddress().getPort());
        var owner = advisor.addAccount("合成测试");
        advisor.login(owner);
        advisor.selectAccount(owner);
        provider = new ResponsesResearchProvider(advisor, owner);
    }

    @AfterEach void stop() {
        if (advisor != null) advisor.close();
        if (server != null) server.stop(0);
    }

    private Session open() {
        return provider.open(new Request(UUID.randomUUID(), new Message("Search", "Trees"), "gpt-6-astra",
                "high", true, false));
    }

    private HttpExchange headers() throws Exception {
        var exchange = posts.poll(10, TimeUnit.SECONDS);
        assertNotNull(exchange);
        exchange.getRequestBody().readAllBytes();
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        exchange.getResponseBody().flush();
        return exchange;
    }

    private static void emit(HttpExchange exchange, String data) throws IOException {
        exchange.getResponseBody().write(data.getBytes(UTF_8));
        exchange.getResponseBody().flush();
    }

    @Test @Timeout(30)
    void cancellationWhileWaitingForAdmissionDoesNotReplayOrCancelTheNextRequest() throws Exception {
        try (var workers = Executors.newVirtualThreadPerTaskExecutor(); var first = open(); var next = open()) {
            var cancelled = workers.submit(() -> assertThrows(InterruptedException.class, () -> first.execute(READY)));
            try (var silent = headers()) {
                first.close();
                cancelled.get(5, TimeUnit.SECONDS);
                var answer = workers.submit(() -> next.execute(READY));
                try (var live = headers()) {
                    emit(live, COMPLETE);
                }
                assertEquals("Answer", answer.get(5, TimeUnit.SECONDS).text());
                assertTrue(posts.isEmpty());
            }
        }
    }

    private static final class Reconnect implements Posts {
        final UUID id = UUID.randomUUID();
        final AtomicReference<Boolean> admission = new AtomicReference<>();
        final Control control = new Control(() -> true, () -> Duration.ofMinutes(8), this);

        @Override public UUID reconnect(boolean accepted) {
            assertTrue(admission.compareAndSet(null, accepted));
            return id;
        }
        @Override public void beforeTool(long inputTokens, long outputTokens) { fail("unexpected tool"); }
        @Override public UUID next() { return fail("unexpected tool continuation"); }
    }

    // Use the production 300 second interval and the real recovery path, without a subscription.
    @Test @Timeout(390)
    @EnabledIfSystemProperty(named = "laevateinn.test.responsesStall", matches = "true")
    void onlySilentStreamsReconnectAndEachRetainsItsOwnAdmissionState() throws Exception {
        var quietGrant = new Reconnect();
        var searchGrant = new Reconnect();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor(); var unknown = open(); var admitted = open();
             var active = open()) {
            var first = workers.submit(() -> unknown.execute(quietGrant.control));
            try (var quiet = headers()) {
                var second = workers.submit(() -> admitted.execute(searchGrant.control));
                try (var interrupted = headers()) {
                    emit(interrupted, SEARCH);
                    var answer = workers.submit(() -> active.execute(READY));
                    try (var working = headers()) {
                        long start = System.nanoTime();
                        while (posts.size() < 2) {
                            assertFalse(answer.isDone() || first.isDone() || second.isDone());
                            assertTrue(System.nanoTime() - start < Duration.ofSeconds(345).toNanos());
                            emit(working, SEARCH);
                            Thread.sleep(Duration.ofSeconds(15));
                        }
                        assertTrue(System.nanoTime() - start >= Duration.ofSeconds(290).toNanos());
                        assertEquals(Boolean.FALSE, quietGrant.admission.get());
                        assertEquals(Boolean.TRUE, searchGrant.admission.get());
                        try (var retry = headers(); var other = headers()) {
                            assertEquals(Set.of(quietGrant.id.toString(), searchGrant.id.toString()),
                                    Set.of(retry.getRequestHeaders().getFirst("X-Client-Request-Id"),
                                            other.getRequestHeaders().getFirst("X-Client-Request-Id")));
                            emit(retry, COMPLETE);
                            emit(other, COMPLETE);
                        }
                        emit(working, COMPLETE);
                    }
                    assertEquals("Answer", first.get(5, TimeUnit.SECONDS).text());
                    assertEquals("Answer", second.get(5, TimeUnit.SECONDS).text());
                    assertEquals("Answer", answer.get(5, TimeUnit.SECONDS).text());
                    assertTrue(posts.isEmpty());
                }
            }
        }
    }
}
