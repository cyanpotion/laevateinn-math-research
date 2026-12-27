package com.xenoamess.cyan_potion.laevateinn.inference;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Progress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class ResponseReadFailureTest {
    @Test void onlyTheExceptionTypeCanIdentifyAReadFailure() {
        String privateText = "private timeout EOF socket";
        assertEquals("stream_read_timeout", ResponseTransport.readShape(new HttpTimeoutException(privateText)));
        assertEquals("stream_read_timeout", ResponseTransport.readShape(
                new IOException(privateText, new SocketTimeoutException(privateText))));
        assertEquals("stream_read_eof", ResponseTransport.readShape(
                new IOException(privateText, new IOException(new EOFException(privateText)))));
        assertEquals("stream_read_socket", ResponseTransport.readShape(new SocketException(privateText)));
        var unknown = new IOException(privateText);
        unknown.initCause(new IOException(unknown));
        assertEquals("stream_read_io", ResponseTransport.readShape(unknown));
        assertEquals("headers_io", ResponseTransport.headersFailure(unknown).shape());
        var failure = ResponseTransport.headersFailure(new IOException(privateText,
                new HttpTimeoutException(privateText)));
        assertEquals("headers_timeout", failure.shape());
        assertNull(failure.getCause());
        assertFalse(failure.toString().contains(privateText));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aRoundBeforeHeadersDistinguishesCancellationFromDisconnect(boolean cancelled) throws Exception {
        var requests = new AtomicInteger();
        var received = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/responses", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                received.countDown();
                if (cancelled) release.await(8, TimeUnit.SECONDS);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        var progress = new ArrayList<Progress>();
        var observer = new ResponsesClient.RoundProgress() {
            @Override public void accept(Progress event) { progress.add(event); }
            @Override public void usage(long input, long output) { fail("unexpected usage"); }
        };
        try (var client = new ResponsesClient(base)) {
            var request = new FutureTask<>(() -> client.respondRound(
                    "fixture", "fixture", "high", "rules", "private", true, ignored -> { }, observer));
            Thread caller = Thread.startVirtualThread(request);
            assertTrue(received.await(3, TimeUnit.SECONDS));
            if (cancelled) caller.interrupt();
            var error = assertThrows(ExecutionException.class, () -> request.get(3, TimeUnit.SECONDS));
            assertEquals(1, requests.get());
            assertEquals(List.of(Progress.SENDING), progress);
            if (cancelled) {
                assertInstanceOf(InterruptedException.class, error.getCause());
                return;
            }
            var failure = assertInstanceOf(Failure.class, error.getCause());
            assertEquals(ResponsesClient.Kind.INTERRUPTED, failure.kind());
            assertEquals("headers_interrupted", failure.code());
            assertEquals("headers_io", failure.shape());
            assertEquals(0, failure.status());
            assertEquals("", failure.requestId());
            assertEquals("", failure.param());
            assertEquals("", failure.retryAfter());
            assertNull(failure.getCause());
            assertEquals(0, failure.getSuppressed().length);
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test void truncatedHttpBodyPreservesTheAcceptedTurnAndOriginalRecoveryCode() throws Exception {
        var accepted = new CountDownLatch(1);
        var progress = new ArrayList<Progress>();
        var stream = new ResponseTransport.Stream(ignored -> { }, event -> {
            progress.add(event);
            if (event == Progress.ACCEPTED) accepted.countDown();
        });
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/responses", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                var bytes = "data: {\"type\":\"response.created\",\"response\":{}}\n\n".getBytes(UTF_8);
                exchange.getResponseHeaders().set("Connection", "close");
                exchange.getResponseHeaders().set("x-request-id", "fixture");
                exchange.sendResponseHeaders(200, bytes.length + 1);
                exchange.getResponseBody().write(bytes);
                exchange.getResponseBody().flush();
                accepted.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        try (var transport = new ResponseTransport(base)) {
            var failure = assertThrows(Failure.class, () -> transport.respond(
                    "fixture", ResponseTransport.JSON.createObjectNode(), stream, null));
            assertEquals(List.of(Progress.SENDING, Progress.ACCEPTED), progress);
            assertEquals(ResponsesClient.Kind.INTERRUPTED, failure.kind());
            assertEquals("body_interrupted", failure.code());
            assertEquals("stream_read_eof", failure.shape());
            assertEquals(200, failure.status());
            assertEquals("fixture", failure.requestId());
            assertNull(failure.getCause());
            assertEquals(0, failure.getSuppressed().length);
        } finally {
            server.stop(0);
        }
    }
}
