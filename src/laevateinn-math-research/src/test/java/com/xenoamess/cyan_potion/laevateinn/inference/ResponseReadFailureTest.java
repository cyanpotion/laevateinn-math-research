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
import java.nio.channels.AsynchronousCloseException;
import java.nio.channels.ClosedChannelException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class ResponseReadFailureTest {
    @Test void arbitraryExceptionTextCannotIdentifyAReadFailure() {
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

    @Test void socketDiagnosticsMatchOnlyCompleteLocalMessages() {
        for (String reset : List.of("Connection reset", "Connection reset by peer")) {
            var wrapped = new IOException("private", new SocketException(reset));
            assertEquals("stream_read_reset", ResponseTransport.readShape(wrapped));
            assertEquals("headers_io", ResponseTransport.headersFailure(wrapped).shape());
            assertEquals("stream_read_io", ResponseTransport.readShape(new IOException(reset)));
            assertEquals("stream_read_socket", ResponseTransport.readShape(new SocketException(reset + ": private")));
        }
        for (String closed : List.of("Socket closed", "Socket is closed")) {
            assertEquals("stream_read_closed", ResponseTransport.readShape(new SocketException(closed)));
            assertEquals("stream_read_socket", ResponseTransport.readShape(new SocketException("private " + closed)));
        }
        assertEquals("stream_read_socket", ResponseTransport.readShape(new SocketException()));
        assertEquals("stream_read_socket", ResponseTransport.readShape(new SocketException() {
            @Override public String getMessage() { throw new AssertionError("unexpected diagnostic read"); }
        }));
    }

    @Test void genericSocketWrappersDoNotHideTheUnderlyingReadFailure() {
        for (var closed : List.of(new ClosedChannelException(), new AsynchronousCloseException())) {
            assertEquals("stream_read_closed", ResponseTransport.readShape(new IOException("private", closed)));
        }
        var timeout = new SocketException("private");
        timeout.initCause(new SocketTimeoutException("private"));
        assertEquals("stream_read_timeout", ResponseTransport.readShape(timeout));
        var reset = new SocketException();
        reset.initCause(new SocketException("Connection reset"));
        assertEquals("stream_read_reset", ResponseTransport.readShape(reset));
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
            @Override public UUID beginRequest() { return fail("reconnect is not a tool continuation"); }
        };
        try (var transport = new ResponseTransport(base, null, Duration.ofSeconds(5),
                Duration.ofSeconds(5), Duration.ZERO)) {
            var stream = new ResponseTransport.Stream(ignored -> { }, observer);
            var request = new FutureTask<>(() -> transport.respond(
                    "fixture", ResponseTransport.JSON.createObjectNode(), stream, null));
            Thread caller = Thread.startVirtualThread(request);
            assertTrue(received.await(3, TimeUnit.SECONDS));
            if (cancelled) caller.interrupt();
            var error = assertThrows(ExecutionException.class, () -> request.get(3, TimeUnit.SECONDS));
            int attempts = cancelled ? 1 : 6;
            assertEquals(attempts, requests.get());
            assertEquals(Collections.nCopies(attempts, Progress.SENDING), progress);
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
        var accepted = new Semaphore(0);
        var progress = new ArrayList<Progress>();
        var requests = new AtomicInteger();
        var stream = new ResponseTransport.Stream(ignored -> { }, event -> {
            progress.add(event);
            if (event == Progress.ACCEPTED) accepted.release();
        });
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/responses", exchange -> {
            try (exchange) {
                int attempt = requests.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                var bytes = "data: {\"type\":\"response.created\",\"response\":{}}\n\n".getBytes(UTF_8);
                exchange.getResponseHeaders().set("Connection", "close");
                exchange.getResponseHeaders().set("x-request-id", "req_" + attempt);
                exchange.sendResponseHeaders(200, bytes.length + 1);
                exchange.getResponseBody().write(bytes);
                exchange.getResponseBody().flush();
                accepted.tryAcquire(3, TimeUnit.SECONDS);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        try (var transport = new ResponseTransport(base, null, Duration.ofSeconds(5),
                Duration.ofSeconds(5), Duration.ZERO)) {
            var failure = assertThrows(Failure.class, () -> transport.respond(
                    "fixture", ResponseTransport.JSON.createObjectNode(), stream, null));
            assertEquals(6, requests.get());
            assertEquals(Collections.nCopies(6, List.of(Progress.SENDING, Progress.ACCEPTED))
                    .stream().flatMap(List::stream).toList(), progress);
            assertEquals(ResponsesClient.Kind.INTERRUPTED, failure.kind());
            assertEquals("body_interrupted", failure.code());
            assertEquals("stream_read_eof", failure.shape());
            assertEquals(200, failure.status());
            assertEquals("req_6", failure.requestId());
            assertNull(failure.getCause());
            assertEquals(0, failure.getSuppressed().length);
        } finally {
            server.stop(0);
        }
    }
}
