package com.xenoamess.cyan_potion.laevateinn.inference;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class ResponseTransportTimeoutTest {
    private final CountDownLatch stalled = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private HttpServer server;

    private ResponseTransport stallFirstRequest(int status) throws IOException {
        var first = new AtomicBoolean(true);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                if (!first.getAndSet(false)) {
                    exchange.sendResponseHeaders(200, 0);
                    exchange.getResponseBody().write("{\"models\":[]}".getBytes(UTF_8));
                    return;
                }
                if (status != 0) {
                    exchange.sendResponseHeaders(status, 0);
                    // Even a complete JSON value is untrusted until the final chunk.
                    String reply = status == 200 ? "{\"models\":[]}" : "{\"error\":{}}";
                    exchange.getResponseBody().write(reply.getBytes(UTF_8));
                    exchange.getResponseBody().flush();
                }
                stalled.countDown();
                release.await(15, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        return new ResponseTransport(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/"));
    }

    @AfterEach void close() {
        release.countDown();
        if (server != null) server.stop(0);
    }

    @Test void catalogWaitForHeadersIsBounded() throws Exception {
        try (var transport = stallFirstRequest(0)) {
            assertThrows(HttpTimeoutException.class,
                    () -> transport.models("fixture", null, Duration.ofSeconds(1)));
            assertEquals(0, stalled.getCount());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 429})
    void deadlineAlsoBoundsSuccessAndErrorBodiesWithoutClosingTheClient(int status) throws Exception {
        try (var transport = stallFirstRequest(status)) {
            var failure = assertThrows(ResponsesClient.Failure.class,
                    () -> transport.models("fixture", null, Duration.ofSeconds(1)));
            assertEquals(status, failure.status());
            assertEquals("body_interrupted", failure.code());
            release.countDown();
            assertTrue(transport.models("fixture").path("models").isArray());
        }
    }

    @Test void cancellingACatalogReadDoesNotWaitForTheDeadline() throws Exception {
        try (var transport = stallFirstRequest(200)) {
            var read = new FutureTask<>(() -> transport.models("fixture"));
            Thread caller = Thread.startVirtualThread(read);
            assertTrue(stalled.await(3, TimeUnit.SECONDS));
            caller.interrupt();
            var failure = assertThrows(ExecutionException.class, () -> read.get(3, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, failure.getCause());
        }
    }
}
