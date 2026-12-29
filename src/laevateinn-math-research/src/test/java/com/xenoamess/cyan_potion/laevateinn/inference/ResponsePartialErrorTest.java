package com.xenoamess.cyan_potion.laevateinn.inference;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Kind;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Progress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class ResponsePartialErrorTest {
    private static final String LIMIT = """
            {"error":{"code":"subscription_sharing_usage_limit_exceeded","param":"private","message":"private"}}
            """;

    private enum End { COMPLETE, DISCONNECT, STALL }

    private Failure post(int status, String body, End end) throws Exception {
        return post(status, body, end, 1);
    }

    private Failure post(int status, String body, End end, int attempts) throws Exception {
        var after = attempts > 1 ? "0" : "17";
        var connected = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var requests = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/responses", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("Connection", "close");
                exchange.getResponseHeaders().set("x-request-id", "req_fixture");
                exchange.getResponseHeaders().set("Retry-After", after);
                byte[] bytes = body.getBytes(UTF_8);
                exchange.sendResponseHeaders(status, bytes.length + (end == End.COMPLETE ? 0 : 1));
                exchange.getResponseBody().write(bytes);
                exchange.getResponseBody().flush();
                if (end == End.STALL) release.await(5, TimeUnit.SECONDS);
                if (end == End.DISCONNECT) connected.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        var progress = new ArrayList<Progress>();
        var phases = new ArrayList<Phase>();
        var listener = new ResponseActivity() {
            @Override public void activity(Phase phase) {
                phases.add(phase);
                if (phase == Phase.CONNECTED) connected.countDown();
            }
            @Override public void accept(String text) { fail("Unexpected output"); }
        };
        var silence = end == End.STALL ? Duration.ofMillis(400) : Duration.ofSeconds(5);
        try (var transport = new ResponseTransport(base, null, silence, Duration.ZERO)) {
            var stream = new ResponseTransport.Stream(listener, progress::add);
            var failure = assertThrows(Failure.class, () -> transport.respond(
                    "fixture", ResponseTransport.JSON.createObjectNode(), stream, null));
            assertEquals(attempts, requests.get());
            assertEquals(Collections.nCopies(attempts, Progress.SENDING), progress);
            var expected = new ArrayList<Phase>();
            for (int i = 0; i < attempts; i++) {
                if (i > 0) expected.add(Phase.RETRYING);
                expected.addAll(List.of(Phase.CONNECTING, Phase.CONNECTED));
            }
            assertEquals(expected, phases);
            assertEquals(status, failure.status());
            assertEquals("req_fixture", failure.requestId());
            assertEquals(after, failure.retryAfter());
            assertFalse(failure.toString().contains("private"));
            assertNull(failure.getCause());
            assertEquals(0, failure.getSuppressed().length);
            return failure;
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @ParameterizedTest
    @CsvSource({"400,FAILED", "401,AUTHORIZATION", "402,FAILED", "403,RESTRICTED", "404,FAILED",
            "405,FAILED", "413,INCOMPLETE", "415,FAILED", "422,FAILED", "429,RATE_LIMIT"})
    void disconnectedRejectionUsesOnlyTheStatus(int status, Kind expected) throws Exception {
        var failure = post(status, LIMIT, End.DISCONNECT);
        assertEquals(expected, failure.kind());
        assertEquals(status == 413 ? "input_too_long" : "", failure.code());
        assertEquals("", failure.param());
    }

    @Test void stalledErrorBodyCannotTurnARejectionIntoAnUnknownRequest() throws Exception {
        var failure = post(429, LIMIT, End.STALL);
        assertEquals(Kind.RATE_LIMIT, failure.kind());
        assertEquals("", failure.code());
    }

    @Test void onlyACompleteBoundedErrorCanEstablishAUsageStop() throws Exception {
        var full = LIMIT + " ".repeat(64 * 1024 - LIMIT.length());
        assertEquals(Kind.USAGE_LIMIT, post(429, full, End.COMPLETE).kind());
        var oversized = post(429, full + "!", End.COMPLETE);
        assertEquals(Kind.RATE_LIMIT, oversized.kind());
        assertEquals("", oversized.code());
        assertEquals("", oversized.param());
    }

    @ParameterizedTest
    @ValueSource(ints = {500, 502, 503, 504, 599})
    void temporaryServerErrorsStopAfterFourRetries(int status) throws Exception {
        var failure = post(status, "{\"error\":{\"code\":\"server_error\"}}", End.COMPLETE, 5);
        assertEquals(Kind.TEMPORARY, failure.kind());
        assertEquals("server_error", failure.code());
    }

    @ParameterizedTest
    @ValueSource(ints = {202, 307, 408, 500, 503})
    void ambiguousStatusDoesNotBecomeARejection(int status) throws Exception {
        var failure = post(status, LIMIT, End.DISCONNECT, status >= 500 ? 5 : 1);
        assertEquals(Kind.INTERRUPTED, failure.kind());
        assertEquals("body_interrupted", failure.code());
    }

    @Test void serviceStatusCannotOverrideVerifiedPlanOrAuthorizationErrors() throws Exception {
        assertEquals(Kind.USAGE_LIMIT, post(503, LIMIT, End.COMPLETE).kind());
        assertEquals(Kind.AUTHORIZATION, post(503,
                "{\"error\":{\"code\":\"subscription_sharing_invalid_user\"}}", End.COMPLETE).kind());
    }
}
