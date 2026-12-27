package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Only synthetic registrations and a loopback models/Responses endpoint. */
@Timeout(20)
class AdvisorUsageWindowsTest {
    private final AtomicInteger received = new AtomicInteger();
    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final java.util.concurrent.ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private HttpServer server;
    private ResponsesClient client;
    private ChatGptAccounts accounts;
    private AdvisorService.Registered first;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        accounts = SyntheticAccounts.open(home);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(workers);
        client = LoopbackResponses.open(server.getAddress().getPort());
        first = register("A");
        server.start();
    }

    private AdvisorService.Registered register(String alias) throws Exception {
        var id = accounts.add(alias);
        accounts.login(id);
        accounts.select(id);
        return new AdvisorService.Registered(accounts, id, client);
    }

    @AfterEach void close() {
        release.countDown();
        if (client != null) client.close();
        if (server != null) server.stop(0);
        workers.shutdownNow();
    }

    private void respond(HttpExchange exchange, String used, int status) throws IOException {
        try (exchange) {
            exchange.getRequestBody().readAllBytes();
            var headers = exchange.getResponseHeaders();
            headers.set("x-ratelimit-remaining-requests", "0");
            if (used != null) {
                headers.set("x-codex-primary-used-percent", used);
                headers.set("x-codex-primary-window-minutes", "300");
                headers.set("x-codex-primary-reset-at", Long.toString(Instant.now().plusSeconds(300).getEpochSecond()));
            }
            String reply = status == 429 ? """
                    {"error":{"code":"subscription_sharing_usage_limit_exceeded"}}
                    """ : exchange.getRequestURI().getPath().endsWith("/models") ? """
                    {"models":[{"slug":"chosen","display_name":"Chosen","visibility":"list"}]}
                    """ : """
                    data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"message","status":"completed","role":"assistant","content":[{"type":"output_text","text":"ok"}]}]}}

                    """;
            byte[] body = reply.getBytes(UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    @Test void catalogReplyAndRoundObserveOnlyTheReturnedWindowsWithoutAdditionalRequests() throws Exception {
        server.createContext("/v1/", exchange ->
                respond(exchange, Integer.toString(received.incrementAndGet() * 20), 200));
        assertEquals("chosen", first.models().getFirst().slug());
        var models = accounts.profiles().getFirst().windows().orElseThrow();
        assertEquals("ok", first.reply("chosen", "high", "rules", "input", false, ignored -> {}));
        var reply = accounts.profiles().getFirst().windows().orElseThrow();
        var progress = new ArrayList<ResponsesClient.Progress>();
        assertEquals("ok", first.round("chosen", "high", "rules", "input", false, ignored -> {}, progress::add)
                .text());
        var round = accounts.profiles().getFirst().windows().orElseThrow();
        Instant now = Instant.now();
        assertTrue(models.summary(now).orElseThrow().contains("80%"));
        assertTrue(reply.summary(now).orElseThrow().contains("60%"));
        assertTrue(round.summary(now).orElseThrow().contains("40%"));
        assertEquals(List.of(ResponsesClient.Progress.SENDING, ResponsesClient.Progress.ACCEPTED), progress);
        assertFalse(accounts.profiles().getFirst().usageLimited());
        assertEquals(3, received.get());
    }

    @Test void unrelatedOrMalformedHeadersAndObserverErrorsCannotReplaceResults() throws Exception {
        server.createContext("/v1/", exchange -> {
            int n = received.incrementAndGet();
            respond(exchange, n == 1 ? null : n == 2 ? "bad" : "50", n == 4 ? 429 : 200);
        });
        assertEquals(1, first.models().size());
        assertEquals("ok", first.reply("chosen", "high", "rules", "input", false, ignored -> {}));
        assertTrue(accounts.profiles().getFirst().windows().isEmpty());
        var observed = new AtomicInteger();
        assertEquals(1, client.models("fixture", windows -> {
            observed.incrementAndGet();
            throw new IllegalStateException();
        }).size());
        assertEquals(1, observed.get());
        var error = assertThrows(ResponsesClient.Failure.class, first::models);
        assertEquals(ResponsesClient.Kind.USAGE_LIMIT, error.kind());
        assertEquals(429, error.status());
        assertTrue(accounts.profiles().getFirst().windows().isPresent());
        assertEquals(4, received.get());
    }

    @Test void delayedReplyNeverMovesToAnotherRegistrationOrAnEqualReplacementLogin() throws Exception {
        server.createContext("/v1/", exchange -> {
            int n = received.incrementAndGet();
            if (n == 1) {
                entered.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("Fixture timed out");
                } catch (InterruptedException interrupted) {
                    throw new IOException(interrupted);
                }
            }
            respond(exchange, n == 1 ? "85" : "20", 200);
        });
        var original = first.account().orElseThrow();
        var delayed = workers.submit(() -> first.reply("chosen", "high", "rules", "old", false, ignored -> {}));
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        var second = register("B");
        assertEquals(1, second.models().size());
        var replacement = accounts.login(first.owner());
        assertEquals(original, replacement);
        assertNotSame(original, replacement);
        accounts.select(first.owner());
        release.countDown();
        assertEquals("ok", delayed.get(5, TimeUnit.SECONDS));
        assertTrue(accounts.profiles().getFirst().windows().isEmpty());
        var other = accounts.profiles().getLast().windows().orElseThrow();
        assertTrue(other.summary(Instant.now()).orElseThrow().contains("80%"));
        assertEquals(2, received.get());
    }
}
