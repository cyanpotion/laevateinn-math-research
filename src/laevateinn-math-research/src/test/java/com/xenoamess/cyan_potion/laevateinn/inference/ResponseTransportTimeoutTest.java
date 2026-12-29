package com.xenoamess.cyan_potion.laevateinn.inference;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class ResponseTransportTimeoutTest {
    private final CountDownLatch stalled = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicInteger requests = new AtomicInteger();
    private HttpServer server;

    private ResponseTransport stallFirstRequest(int status) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                if (requests.incrementAndGet() > 1) {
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

    @Test void streamIdleDefaultMatchesTheBundledProvider() {
        assertEquals(Duration.ofMillis(300_000), ResponseTransport.STREAM_IDLE_TIMEOUT);
        assertEquals(Duration.ofSeconds(5), ResponseTransport.MODELS_REFRESH_TIMEOUT);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void headersAndFirstDataEventShareOneWait(boolean sendHeaders) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Thread::startVirtualThread);
        server.createContext("/responses", exchange -> {
            try (exchange) {
                boolean first = requests.incrementAndGet() == 1;
                exchange.getRequestBody().readAllBytes();
                if (first && !sendHeaders) {
                    release.await(5, TimeUnit.SECONDS);
                    return;
                }
                if (first) Thread.sleep(500);
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().flush();
                // Each half fits separately. Together they exceed the first event's allowance.
                if (first) Thread.sleep(500);
                String id = first ? "late" : "confirmed";
                String frame = """
                        data: {"type":"response.completed","response":{"id":"%s","status":"completed","output":[]}}

                        """.formatted(id);
                exchange.getResponseBody().write(frame.getBytes(UTF_8));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        var phases = new ArrayList<ResponseActivity.Phase>();
        var activity = new ResponseActivity() {
            @Override public void accept(String value) { fail("unexpected preview"); }
            @Override public void activity(Phase phase) { phases.add(phase); }
        };
        try (var transport = new ResponseTransport(base, null, Duration.ofMillis(800), Duration.ZERO)) {
            var result = transport.respond("fixture", ResponseTransport.JSON.createObjectNode(),
                    new ResponseTransport.Stream(activity, ignored -> { }), null);
            assertEquals("confirmed", result.required("id").textValue());
            assertEquals(2, requests.get());
            assertEquals(sendHeaders ? 2 : 1, Collections.frequency(phases, ResponseActivity.Phase.CONNECTED));
            assertEquals(1, Collections.frequency(phases, ResponseActivity.Phase.RETRYING));
            assertEquals(1, Collections.frequency(phases, ResponseActivity.Phase.ACCEPTED));
        }
    }

    @Test void catalogWaitForHeadersIsBounded() throws Exception {
        try (var transport = stallFirstRequest(0)) {
            assertThrows(HttpTimeoutException.class,
                    () -> transport.models("fixture", null, Duration.ofSeconds(1)));
            assertEquals(0, stalled.getCount());
            assertEquals(1, requests.get());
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
            assertEquals(1, requests.get());
            release.countDown();
            assertTrue(transport.models("fixture").path("models").isArray());
            assertEquals(2, requests.get());
        }
    }

    private ResponseTransport interruptFirstCatalog(CountDownLatch headersRead) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                boolean first = requests.incrementAndGet() == 1;
                byte[] body = (first ? "{\"models\":[\"partial\"]}" : "{\"models\":[]}").getBytes(UTF_8);
                exchange.getResponseHeaders().set("Connection", "close");
                if (first) {
                    exchange.getResponseHeaders().set("x-codex-primary-used-percent", "25");
                    exchange.getResponseHeaders().set("x-codex-primary-window-minutes", "300");
                }
                exchange.sendResponseHeaders(200, body.length + (first ? 1 : 0));
                exchange.getResponseBody().write(body);
                exchange.getResponseBody().flush();
                // Ensure this is a body failure, not HttpClient's own GET retry before headers.
                if (first) headersRead.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/");
        return new ResponseTransport(base, null, Duration.ofSeconds(5), Duration.ZERO);
    }

    @Test void interruptedCatalogCanReconnectInsideTheOriginalDeadline() throws Exception {
        var headersRead = new CountDownLatch(1);
        var checks = new AtomicInteger();
        try (var transport = interruptFirstCatalog(headersRead)) {
            var result = transport.models("fixture", ignored -> headersRead.countDown(), Duration.ofSeconds(3),
                    checks::incrementAndGet);
            assertEquals(0, headersRead.getCount());
            assertEquals(1, checks.get());
            assertTrue(result.required("models").isArray());
            assertTrue(result.required("models").isEmpty());
            assertEquals(2, requests.get());
        }
    }

    @Test void catalogRecheckCannotRestartTheOriginalDeadline() throws Exception {
        var headersRead = new CountDownLatch(1);
        var checks = new AtomicInteger();
        var deadline = Duration.ofSeconds(1);
        try (var transport = interruptFirstCatalog(headersRead)) {
            assertThrows(HttpTimeoutException.class,
                    () -> transport.models("fixture", ignored -> headersRead.countDown(), deadline, () -> {
                        checks.incrementAndGet();
                        Thread.sleep(deadline);
                    }));
            assertEquals(1, checks.get());
            assertEquals(1, requests.get());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 429})
    void completeCatalogWithMalformedJsonOrHttpErrorDoesNotReconnect(int status) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                byte[] body = "{broken}".getBytes(UTF_8);
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/");
        try (var transport = new ResponseTransport(base)) {
            var failure = assertThrows(ResponsesClient.Failure.class, () -> transport.models(
                    "fixture", null, Duration.ofSeconds(3), () -> fail("unexpected reconnect")));
            assertEquals(status, failure.status());
            assertEquals(1, requests.get());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void serviceErrorOnCatalogRechecksPermissionBeforeTheNextGet(boolean allowed) throws Exception {
        var checks = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                boolean first = requests.incrementAndGet() == 1;
                byte[] body = (first ? "{broken}" : "{\"models\":[]}").getBytes(UTF_8);
                exchange.sendResponseHeaders(first ? 503 : 200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/");
        try (var transport = new ResponseTransport(base, null, Duration.ofSeconds(3), Duration.ZERO)) {
            ResponsesClient.ReconnectCheck verify = () -> {
                checks.incrementAndGet();
                if (!allowed) throw new InterruptedException();
            };
            if (allowed) assertTrue(transport.models("fixture", null, Duration.ofSeconds(3), verify)
                    .required("models").isArray());
            else assertThrows(InterruptedException.class,
                    () -> transport.models("fixture", null, Duration.ofSeconds(3), verify));
            assertEquals(1, checks.get());
            assertEquals(allowed ? 2 : 1, requests.get());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"9223372036854775807", "Fri, 01 Jan 2100 00:00:00 GMT"})
    void retryAfterCannotExtendTheCatalogDeadline(String hint) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.getResponseHeaders().set("Retry-After", hint);
                exchange.sendResponseHeaders(503, -1);
            }
        });
        server.start();
        var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/");
        try (var transport = new ResponseTransport(base)) {
            var failure = assertThrows(ResponsesClient.Failure.class,
                    () -> transport.models("fixture", null, Duration.ofSeconds(2), () -> fail("unexpected retry")));
            assertEquals(503, failure.status());
            assertEquals(1, requests.get());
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
            assertEquals(1, requests.get());
        }
    }

    private URI stallAfterFrame(boolean heartbeat, boolean terminal) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        // A stalled peer can still be waiting when the next attempt arrives.
        server.setExecutor(Thread::startVirtualThread);
        server.createContext("/responses", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("x-request-id", "req_fixture");
                exchange.sendResponseHeaders(200, 0);
                String frame = terminal
                        ? "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\",\"output\":[]}}\n\n"
                        : "data: {\"type\":\"response.created\",\"response\":{}}\n\n";
                var body = exchange.getResponseBody();
                body.write(frame.getBytes(UTF_8));
                body.flush();
                while (!release.await(60, TimeUnit.MILLISECONDS)) {
                    if (!heartbeat) continue;
                    body.write(": private\n\n".getBytes(UTF_8));
                    body.flush();
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void completedFrameEndsTheRequestWhileHttpIsStillOpen(boolean heartbeat) throws Exception {
        var base = stallAfterFrame(heartbeat, true);
        var progress = new ArrayList<ResponsesClient.Progress>();
        var listener = new ResponseActivity() {
            @Override public void accept(String value) { fail("unexpected preview"); }
            @Override public void activity(Phase phase) {
                assertNotEquals(Phase.STALLED, phase);
                assertNotEquals(Phase.RETRYING, phase);
            }
        };
        try (var transport = new ResponseTransport(base, null, Duration.ofMillis(450))) {
            var result = transport.respond("fixture", ResponseTransport.JSON.createObjectNode(),
                    new ResponseTransport.Stream(listener, progress::add), null);
            assertEquals("completed", result.required("status").textValue());
            assertEquals(List.of(ResponsesClient.Progress.SENDING, ResponsesClient.Progress.ACCEPTED), progress);
            assertEquals(1, requests.get());
        }
    }

    @ParameterizedTest
    @CsvSource({"false,stream_silence_timeout", "true,stream_progress_timeout"})
    void eventTimeoutDistinguishesSilenceFromCommentsAfterAllReconnects(boolean heartbeat, String shape) throws Exception {
        var base = stallAfterFrame(heartbeat, false);
        var progress = new ArrayList<ResponsesClient.Progress>();
        var phases = new ArrayList<ResponseActivity.Phase>();
        var activity = new ResponseActivity() {
            @Override public void accept(String value) { fail("unexpected preview"); }
            @Override public void activity(Phase phase) { phases.add(phase); }
        };
        try (var transport = new ResponseTransport(base, null, Duration.ofMillis(450), Duration.ZERO)) {
            var failure = assertThrows(ResponsesClient.Failure.class, () -> transport.respond(
                    "fixture", ResponseTransport.JSON.createObjectNode(),
                    new ResponseTransport.Stream(activity, progress::add), null));
            assertEquals("stream_stalled", failure.code());
            assertEquals(ResponsesClient.Kind.INTERRUPTED, failure.kind());
            assertEquals(shape, failure.shape());
            assertEquals(200, failure.status());
            assertEquals("req_fixture", failure.requestId());
            assertNull(failure.getCause());
            assertEquals(Collections.nCopies(6, List.of(ResponsesClient.Progress.SENDING,
                    ResponsesClient.Progress.ACCEPTED)).stream().flatMap(List::stream).toList(), progress);
            assertEquals(6, Collections.frequency(phases, ResponseActivity.Phase.STALLED));
            assertEquals(5, Collections.frequency(phases, ResponseActivity.Phase.RETRYING));
            assertEquals(ResponseActivity.Phase.STALLED, phases.getLast());
            assertFalse(phases.contains(ResponseActivity.Phase.COMPLETED));
            assertEquals(6, requests.get());
        }
    }
}
