package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Delivery;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.RoundFailure;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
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
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class AdvisorDeadlineTest {
    private static final String MODELS = """
            {"models":[{"slug":"review","display_name":"Review","visibility":"list","supported_reasoning_levels":["high"]}]}
            """;
    private static final Message MESSAGE = new Message("PRIVATE instructions", "PRIVATE input");
    private static final Advisor.Choice CHOICE = new Advisor.Choice("review", "high");
    private static final String PREVIEW = "data: {\"type\":\"response.output_text.delta\",\"delta\":\"片段\"}\n\n";
    private static final String END = "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\","
            + "\"usage\":{\"input_tokens\":13,\"output_tokens\":5},\"output\":[{\"type\":\"message\","
            + "\"role\":\"assistant\",\"status\":\"completed\",\"content\":[{\"type\":\"output_text\","
            + "\"text\":\"结果\"}]}]}}\n\n";
    private static final Duration SHORT = Duration.ofSeconds(1);

    private final ExecutorService handlers = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicInteger sent = new AtomicInteger();
    private final CountDownLatch arrived = new CountDownLatch(1);
    private final CountDownLatch resume = new CountDownLatch(1);
    private final CountDownLatch finished = new CountDownLatch(1);
    private final CountDownLatch preview = new CountDownLatch(1);
    private final AtomicReference<Thread> reader = new AtomicReference<>();
    private final Queue<String> fragments = new ConcurrentLinkedQueue<>();
    private volatile String prefix;
    private HttpServer server;
    private Advisor advisor;
    private UUID owner;

    @BeforeEach void start(@TempDir Path home) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(handlers);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                byte[] bytes = MODELS.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.createContext("/v1/responses", this::respond);
        server.start();
        advisor = SyntheticAdvisor.open(home, home.resolve("profile"), server.getAddress().getPort());
        owner = advisor.addAccount("合成测试");
        advisor.login(owner);
        advisor.selectAccount(owner);
    }

    // Pause only the first request. Further requests can complete over the same shared client.
    private void respond(HttpExchange exchange) throws IOException {
        boolean first = sent.incrementAndGet() == 1;
        try (exchange) {
            exchange.getRequestBody().readAllBytes();
            if (first) {
                if (prefix != null) {
                    exchange.sendResponseHeaders(200, 0);
                    exchange.getResponseBody().write(prefix.getBytes(UTF_8));
                    exchange.getResponseBody().flush();
                }
                arrived.countDown();
                if (!resume.await(12, TimeUnit.SECONDS)) return;
            }
            if (!first || prefix == null) exchange.sendResponseHeaders(200, 0);
            if (first) exchange.getResponseBody().write(PREVIEW.replace("片段", "迟到").getBytes(UTF_8));
            exchange.getResponseBody().write(END.getBytes(UTF_8));
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } finally {
            if (first) finished.countDown();
        }
    }

    @AfterEach void close() {
        resume.countDown();
        if (advisor != null) advisor.close();
        server.stop(0);
        handlers.close();
    }

    private Advisor.MeteredRound send(Duration remaining) throws Exception {
        return advisor.executeMeteredRound(owner, MESSAGE, false, text -> {
            reader.set(Thread.currentThread());
            fragments.add(text);
            preview.countDown();
        }, CHOICE, remaining);
    }

    private void assertExpired(Delivery expected) throws Exception {
        long start = System.nanoTime();
        RoundFailure timeout = assertThrows(RoundFailure.class, () -> send(SHORT));
        assertTrue(System.nanoTime() - start < SHORT.plusSeconds(4).toNanos());
        assertEquals(expected, timeout.delivery());
        assertEquals(Advisor.Diagnostic.DEADLINE, timeout.diagnostic());
        assertFalse(timeout.usageLimited());
        assertEquals(-1, timeout.inputTokens());
        assertEquals(-1, timeout.outputTokens());
        assertTrue(timeout.getMessage().contains("超时"));
        assertFalse(timeout.getMessage().contains("PRIVATE"));
        assertFalse(timeout.getMessage().contains(owner.toString()));
        assertNull(timeout.getCause());
        assertFalse(Thread.currentThread().isInterrupted());
        assertEquals(0, arrived.getCount());
        if (reader.get() != null) assertTrue(reader.get().join(Duration.ofSeconds(1)));
        resume.countDown();
        assertTrue(finished.await(3, TimeUnit.SECONDS));
        assertFalse(fragments.contains("迟到"));
        assertEquals(1, sent.get());
    }

    @Test void invalidOrAlreadySpentBudgetNeverSends() {
        for (var duration : new Duration[]{null, Duration.ZERO, Duration.ofSeconds(-1), Duration.ofNanos(1)}) {
            var error = assertThrows(RoundFailure.class, () -> send(duration));
            assertEquals(Delivery.REJECTED, error.delivery());
            assertEquals(Advisor.Diagnostic.DEADLINE, error.diagnostic());
        }
        assertEquals(0, sent.get());
    }

    @Test void anAlreadyCancelledCallerCannotLaunchAWorker() {
        Thread.currentThread().interrupt();
        try {
            var stopped = assertThrows(RoundFailure.class, () -> send(SHORT));
            assertEquals(Delivery.REJECTED, stopped.delivery());
            assertEquals(Advisor.Diagnostic.CANCELLED, stopped.diagnostic());
        } finally {
            assertTrue(Thread.interrupted());
        }
        assertEquals(0, sent.get());
    }

    @Test void missingHeadersLeaveTheTurnUnresolvedAndTheNextExplicitCallIsIndependent() throws Exception {
        assertExpired(Delivery.UNKNOWN);
        assertTrue(fragments.isEmpty());
        var next = send(Duration.ofSeconds(5));
        assertEquals("结果", next.text());
        assertEquals(13, next.inputTokens());
        assertEquals(5, next.outputTokens());
        assertEquals(2, sent.get());
    }

    @Test void headersAndHeartbeatsAreNotAnAcknowledgement() throws Exception {
        prefix = ": keep-alive\n\n";
        assertExpired(Delivery.UNKNOWN);
        assertTrue(fragments.isEmpty());
    }

    @Test void previewThenStalledStreamConsumesOneTurnAndCannotDeliverLateDeltas() throws Exception {
        prefix = PREVIEW;
        assertExpired(Delivery.ACCEPTED);
        assertEquals(1, fragments.size());
        assertEquals("片段", fragments.element());
    }

    @Test void verifiedCompletionDoesNotWaitForTheConnectionToClose() throws Exception {
        prefix = END;
        assertEquals(new Advisor.MeteredRound("结果", 13, 5), send(Duration.ofSeconds(4)));
        assertEquals(1, sent.get());
        assertEquals(1, finished.getCount());
        resume.countDown();
        assertTrue(finished.await(3, TimeUnit.SECONDS));
        assertFalse(fragments.contains("迟到"));
    }

    @Test void previewThatConsumesAnInterruptCannotResumeTheStalledRead() {
        prefix = PREVIEW;
        long start = System.nanoTime();
        var timeout = assertThrows(RoundFailure.class, () -> advisor.executeMeteredRound(
                owner, MESSAGE, false, text -> {
                    try {
                        resume.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException consumed) {
                        fragments.add(text);
                    }
                }, CHOICE, SHORT));
        assertTrue(System.nanoTime() - start < SHORT.plusSeconds(4).toNanos());
        assertEquals(Delivery.ACCEPTED, timeout.delivery());
        assertEquals("片段", fragments.element());
        assertEquals(1, sent.get());
    }

    @Test void externalInterruptBeforeHeadersCancelsTheSinglePendingExchange() throws Exception {
        var pending = new FutureTask<>(() -> assertThrows(InterruptedException.class,
                () -> send(Duration.ofSeconds(15))));
        var caller = Thread.startVirtualThread(pending);
        assertTrue(arrived.await(5, TimeUnit.SECONDS));
        caller.interrupt();
        pending.get(3, TimeUnit.SECONDS);
        assertEquals(1, sent.get());
        assertTrue(fragments.isEmpty());
    }

    @Test void cancellationAfterPreviewRetainsAcceptanceAndDoesNotStopAnotherPaper() throws Exception {
        prefix = PREVIEW;
        var pending = new FutureTask<>(() -> {
            var error = assertThrows(RoundFailure.class, () -> send(Duration.ofSeconds(15)));
            assertTrue(Thread.currentThread().isInterrupted());
            return error;
        });
        var caller = Thread.startVirtualThread(pending);
        assertTrue(preview.await(5, TimeUnit.SECONDS));
        caller.interrupt();
        assertEquals(Delivery.ACCEPTED, pending.get(3, TimeUnit.SECONDS).delivery());
        assertTrue(reader.get().join(Duration.ofSeconds(1)));
        assertEquals("结果", send(Duration.ofSeconds(5)).text());
        assertEquals(2, sent.get());
        assertEquals(List.of("片段", "结果"), List.copyOf(fragments));
    }
}
