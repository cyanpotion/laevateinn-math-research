package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprint.Failure;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprint.FetchException;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLSession;
import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic transport only, including the cases where no HttpResponse is ever returned. */
public final class PublicPreprintFailureTest {
    private static final String ORIGIN = "arXiv:2401.12345v2";
    private static final String PRIVATE = "https://private.invalid/route?value=secret";
    private static final Duration WAIT = Duration.ofSeconds(2);
    private static final HttpHeaders PDF = headers("application/pdf");

    public static PublicPreprint.FetchException failure(PublicPreprint.Failure reason) {
        return new PublicPreprint.FetchException(reason);
    }

    private record Reply(HttpRequest request, int statusCode, HttpHeaders headers, byte[] body)
            implements HttpResponse<byte[]>, HttpResponse.ResponseInfo {
        @Override public URI uri() { return request.uri(); }
        @Override public Optional<HttpResponse<byte[]>> previousResponse() { return Optional.empty(); }
        @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
        @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
    }

    private static HttpHeaders headers(String type) {
        return HttpHeaders.of(Map.of("Content-Type", List.of(type)), (_, _) -> true);
    }

    private static FetchException expect(Failure expected, String origin, PublicPreprint.Sender sender) {
        var error = assertThrows(FetchException.class, () -> PublicPreprint.fetch(origin, () -> true, sender, WAIT));
        assertEquals(expected, error.failure());
        assertNull(error.getCause());
        assertEquals(0, error.getSuppressed().length);
        assertFalse(error.toString().contains("private"));
        assertFalse(error.toString().contains(origin));
        if (expected != Failure.DOCUMENT) assertEquals("未能取得可核对的公开原件。", error.getMessage());
        return error;
    }

    @Test void distinguishesTimeoutFromConnectionFailureEvenWhenWrapped() {
        for (Exception timeout : List.of(new HttpTimeoutException(PRIVATE), new HttpConnectTimeoutException(PRIVATE),
                new SocketTimeoutException(PRIVATE), new TimeoutException(PRIVATE))) {
            expect(Failure.TIMEOUT, ORIGIN, (_, _) -> CompletableFuture.failedFuture(
                    new CompletionException(new IOException(PRIVATE, timeout))));
        }
        expect(Failure.CONNECTION, ORIGIN, (_, _) -> CompletableFuture.failedFuture(new ConnectException(PRIVATE)));
        expect(Failure.CONNECTION, ORIGIN, (_, _) -> { throw new IllegalStateException(PRIVATE); });
        var cycle = new IOException(PRIVATE);
        cycle.initCause(new IOException(PRIVATE, cycle));
        expect(Failure.CONNECTION, ORIGIN, (_, _) -> CompletableFuture.failedFuture(cycle));
    }

    @Test void timeoutCancelsThePendingRequestAndRevocationWinsOverFailures() {
        var pending = new CompletableFuture<HttpResponse<byte[]>>();
        var timeout = assertThrows(FetchException.class, () -> PublicPreprint.fetch(
                ORIGIN, () -> true, (_, _) -> pending, Duration.ofMillis(10)));
        assertEquals(Failure.TIMEOUT, timeout.failure());
        assertTrue(pending.isCancelled());
        var active = new AtomicBoolean(true);
        assertThrows(InterruptedException.class, () -> PublicPreprint.fetch(ORIGIN, active::get, (request, handler) -> {
            active.set(false);
            handler.apply(new Reply(request, 403, PDF, null));
            return fail("Rejected headers");
        }, WAIT));
        var interruption = assertThrows(InterruptedException.class, () -> PublicPreprint.fetch(
                ORIGIN, () -> true, (_, _) -> { throw new InterruptedException(PRIVATE); }, WAIT));
        assertEquals("已取消获取公开原文。", interruption.getMessage());
        assertNull(interruption.getCause());
    }

    @Test void distinguishesHttpStatusFromBadHeadersBeforeBodySubscription() {
        for (int code : List.of(200, 302, 403, 429, 503)) {
            var expected = code == 200 ? Failure.RESPONSE_FORMAT : Failure.HTTP_STATUS;
            var invalid = headers("text/html");
            expect(expected, ORIGIN, (request, handler) -> {
                handler.apply(new Reply(request, code, invalid, null));
                return fail("Rejected headers");
            });
            expect(expected, ORIGIN, (request, handler) -> CompletableFuture.supplyAsync(() -> {
                var reply = new Reply(request, code, invalid, null);
                assertThrows(IllegalArgumentException.class, () -> handler.apply(reply));
                throw new CompletionException(new IOException(PRIVATE));
            }));
            expect(expected, ORIGIN, (request, _) -> CompletableFuture.completedFuture(
                    new Reply(request, code, invalid, PRIVATE.getBytes(UTF_8))));
        }
    }

    @Test void truncatedOrMalformedResponsesAreNotDocumentRejections() {
        for (Exception invalid : List.of(new EOFException(PRIVATE), new ProtocolException(PRIVATE))) {
            expect(Failure.RESPONSE_FORMAT, ORIGIN, (_, _) -> CompletableFuture.failedFuture(invalid));
        }
        var headers = HttpHeaders.of(Map.of("Content-Type", List.of("application/pdf"),
                "Content-Length", List.of("12")), (_, _) -> true);
        expect(Failure.RESPONSE_FORMAT, ORIGIN, (request, _) ->
                CompletableFuture.completedFuture(new Reply(request, 200, headers, new byte[10])));
        expect(Failure.RESPONSE_FORMAT, ORIGIN, (request, handler) -> {
            handler.apply(new Reply(request, 200, headers, null));
            return CompletableFuture.failedFuture(new IOException(PRIVATE));
        });
        expect(Failure.TIMEOUT, ORIGIN, (request, handler) -> {
            handler.apply(new Reply(request, 200, headers, null));
            return CompletableFuture.failedFuture(new HttpTimeoutException(PRIVATE));
        });
    }

    @Test void invalidPaperAndWrongVersionRetainTheLocalMessage() throws Exception {
        for (var pdf : List.of(PRIVATE.getBytes(UTF_8), PublicPreprintTest.stamped("2401.12345v3", PRIVATE))) {
            var failure = expect(Failure.DOCUMENT, ORIGIN, (request, _) ->
                    CompletableFuture.completedFuture(new Reply(request, 200, PDF, pdf)));
            assertEquals("无法确认 arXiv 原文及其确切版本。", failure.getMessage());
        }
    }

    @Test void independentAbstractRequestStartsWithANewConnectionStage() throws Exception {
        byte[] unstamped = DmtcsPdfTest.article("Counting");
        var pinned = HttpHeaders.of(Map.of("Content-Type", List.of("application/pdf"),
                "Content-Length", List.of(Integer.toString(unstamped.length)),
                "Content-Disposition", List.of("inline; filename=\"2401.12345v2.pdf\""),
                "Link", List.of("<https://arxiv.org/pdf/2401.12345>; rel=\"canonical\"")), (_, _) -> true);
        for (var reason : List.of(Failure.CONNECTION, Failure.DOCUMENT)) {
            var seen = new AtomicBoolean();
            expect(reason, ORIGIN, (request, handler) -> {
                if (request.uri().getPath().startsWith("/pdf/")) {
                    var reply = new Reply(request, 200, pinned, unstamped);
                    handler.apply(reply);
                    return CompletableFuture.completedFuture(reply);
                }
                assertTrue(seen.compareAndSet(false, true));
                if (reason == Failure.CONNECTION) return CompletableFuture.failedFuture(new IOException(PRIVATE));
                return CompletableFuture.completedFuture(new Reply(request, 200, headers("text/html; charset=utf-8"),
                        ("<html><title>" + PRIVATE + "</title></html>").getBytes(UTF_8)));
            });
            assertTrue(seen.get());
        }
    }

    @Test void distinguishesJournalMetadataFromSecondResponseFailures() {
        var json = headers("application/json");
        var metadata = expect(Failure.DOCUMENT, DmtcsArticleTest.DOI, (request, _) ->
                CompletableFuture.completedFuture(new Reply(request, 200, json, PRIVATE.getBytes(UTF_8))));
        assertEquals("无法确认 DMTCS 文章、发表状态及其 HAL 版本。", metadata.getMessage());
        for (int code : List.of(200, 429)) {
            var invalid = expect(code == 200 ? Failure.DOCUMENT : Failure.HTTP_STATUS, DmtcsArticleTest.DOI,
                    (request, _) -> CompletableFuture.completedFuture(request.uri().toString().equals(DmtcsArticleTest.JSON)
                            ? new Reply(request, 200, json, DmtcsArticleTest.metadata("Counting"))
                            : new Reply(request, code, PDF, PRIVATE.getBytes(UTF_8))));
            if (code == 200) assertEquals("无法确认 DMTCS 原件的首页题名及正文。", invalid.getMessage());
        }
    }
}
