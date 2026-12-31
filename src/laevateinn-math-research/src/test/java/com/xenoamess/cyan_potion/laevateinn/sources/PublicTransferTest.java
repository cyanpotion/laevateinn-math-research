package com.xenoamess.cyan_potion.laevateinn.sources;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLSession;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class PublicTransferTest {
    private static final String DOI = "10.1234/trees";
    private static final String LANDING = "https://journal.example.org/works/trees";
    private static final String FILE = "https://faculty.example.edu/~author/trees.pdf";
    private static final String TITLE = "Trees in a finite graph";
    private static final Duration TIMEOUT = Duration.ofSeconds(3);
    private static final String TAG = "\"revision-2\"";

    private record Reply(HttpRequest request, int statusCode, HttpHeaders headers, byte[] body)
            implements HttpResponse<byte[]>, HttpResponse.ResponseInfo {
        @Override public URI uri() { return request.uri(); }
        @Override public Optional<HttpResponse<byte[]>> previousResponse() { return Optional.empty(); }
        @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
        @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
    }

    private static CompletableFuture<HttpResponse<byte[]>> redirect(HttpRequest request, int status, String target) {
        var headers = HttpHeaders.of(Map.of("Location", List.of(target)), (_, _) -> true);
        return CompletableFuture.completedFuture(new Reply(request, status, headers, new byte[0]));
    }

    @Test void publicDoiFollowsJournalMetadataAndRecordsTheWholeRouteWithTheExactSnapshot() throws Exception {
        String page = "<html><head><meta name='citation_pdf_url' content='../download'></head>"
                + "<body><a href='/supplement.pdf'>Supplement</a></body></html>";
        byte[] bytes = DmtcsPdfTest.article(TITLE);
        var calls = new ArrayList<String>();
        var expected = List.of("https://doi.org/" + DOI, LANDING, "https://journal.example.org/download", FILE);
        var result = PublicPreprint.fetch("doi:" + DOI, () -> true, (request, _) -> {
            calls.add(request.uri().toString());
            assertEquals("GET", request.method());
            assertTrue(request.bodyPublisher().isEmpty());
            assertTrue(request.headers().firstValue("Cookie").isEmpty());
            assertTrue(request.headers().firstValue("Authorization").isEmpty());
            return switch (calls.size()) {
                case 1 -> redirect(request, 302, LANDING);
                case 2 -> DmtcsSourceTest.response(request, "text/html; charset=UTF-8", page.getBytes(UTF_8));
                case 3 -> redirect(request, 307, FILE);
                case 4 -> DmtcsSourceTest.response(request, "application/pdf", bytes);
                default -> fail();
            };
        }, TIMEOUT).orElseThrow();
        assertEquals(expected, calls);
        assertEquals(expected, result.receipt().route());
        assertEquals("sha256-" + SourceDesk.hash(bytes), result.version());
        assertEquals(SourceDesk.hash(page.getBytes(UTF_8)), result.receipt().abstractSha256());
        assertTrue(result.matches("https://doi.org/" + DOI));
        assertFalse(result.matches(LANDING));
        assertFalse(result.matches(FILE));
        assertFalse(result.matches(DOI + "2"));
        assertTrue(PublicPreprint.verifyCached(DOI, result.version(), 1, bytes, result.receipt()));
        assertFalse(PublicPreprint.verifyCached(DOI, result.version(), 1, bytes, null));
        assertThrows(IOException.class, () -> PublicPreprint.verify(DOI, bytes));
        bytes[0] = 0;
        assertFalse(PublicPreprint.verifyCached(DOI, result.version(), 1, bytes, result.receipt()));
        assertEquals('%', result.pdf()[0]);
    }

    @Test void followsStampedArxivPdfWithoutTakingAnOffSiteHeaderAsVersionProof() throws Exception {
        String id = "2401.12345v2";
        String origin = "arXiv:" + id;
        var pdf = PublicPreprintTest.stamped(id, TITLE);
        var file = PublicPreprint.fetch(origin, () -> true, (request, _) ->
                FILE.equals(request.uri().toString()) ? DmtcsSourceTest.response(request, "application/pdf", pdf)
                        : redirect(request, 301, FILE), TIMEOUT).orElseThrow();
        assertTrue(file.matches(origin));
        assertFalse(file.matches("arXiv:2401.12345v3"));
        assertTrue(PublicPreprint.verifyCached(origin, id, 1, pdf, file.receipt()));
        assertEquals(List.of("https://arxiv.org/pdf/" + id, FILE), file.receipt().route());
    }

    @Test void eachHopRejectsPrivateHostsCredentialsAndLoginRoutesBeforeSending() {
        for (String value : List.of("http://papers.example.com/article", "https://localhost/read",
                "https://192.168.0.1/paper", "https://[::1]/paper", "https://169.254.169.254/latest",
                "https://research.internal/a", "https://account.example.org/a", "https://user@papers.example.edu/a",
                "https://papers.example.edu/a?token=private", "https://papers.example.edu:9443/a",
                LANDING + "/%6cogin", LANDING + "/signin", LANDING + "/authenticate", LANDING + "/paywall",
                LANDING + "/signed/author.pdf", LANDING + "/%63redential/private.pdf")) {
            assertFalse(PublicPreprint.supports(value), value);
            var calls = new AtomicInteger();
            var failure = assertThrows(PublicPreprint.FetchException.class, () -> PublicPreprint.fetch(
                    LANDING, () -> true, (request, _) -> {
                        assertEquals(1, calls.incrementAndGet());
                        return redirect(request, 308, value);
                    }, TIMEOUT));
            assertEquals(PublicPreprint.Failure.HTTP_STATUS, failure.failure());
            assertFalse(failure.toString().contains(value));
            assertNull(failure.getCause());
        }
        var seen = new ArrayList<String>();
        assertThrows(IOException.class, () -> PublicPreprint.fetch(LANDING, () -> true, (request, _) -> {
            seen.add(request.uri().toString());
            return redirect(request, 303, seen.size() == 1 ? FILE : LANDING);
        }, TIMEOUT));
        assertEquals(List.of(LANDING, FILE), seen);
    }

    @Test void filtersPrivateOrSpecialAnswersEvenForNamesThatLookPublic() {
        for (String value : List.of("127.0.0.1", "10.0.0.1", "172.16.0.1", "169.254.1.1", "192.168.1.1",
                "100.100.100.200", "203.0.113.4", "::1", "::ffff:10.0.0.1", "fd00::1", "fe80::1", "2001:db8::1"))
            assertFalse(PublicAddress.publicAddress(InetAddress.ofLiteral(value)), value);
        assertTrue(PublicAddress.publicAddress(InetAddress.ofLiteral("8.8.8.8")));
        assertTrue(PublicAddress.publicAddress(InetAddress.ofLiteral("2606:4700:4700::1111")));
    }

    @Test void refusesAmbiguousOrRestrictedPagesAndDoesNotFollowScripts() {
        for (String body : List.of("<a href='first.pdf'>A</a><a href='other.pdf'>B</a>",
                "<input type='password'><a href='first.pdf'>A</a>", "<a href='https://127.0.0.1/a.pdf'>A</a>",
                "<script>window.location = 'other.pdf';</script>")) {
            var sends = new AtomicInteger();
            assertThrows(IOException.class, () -> PublicPreprint.fetch(LANDING, () -> true, (request, _) -> {
                assertEquals(1, sends.incrementAndGet());
                return DmtcsSourceTest.response(request, "text/html", ("<html><body>" + body + "</body></html>").getBytes(UTF_8));
            }, TIMEOUT));
        }
    }

    @Test void largerThanTheOldExchangeLimitIsStillParsedAndPinned() throws Exception {
        try (var doc = Loader.loadPDF(DmtcsPdfTest.article(TITLE))) {
            var stream = doc.getDocument().createCOSStream();
            try (var output = stream.createOutputStream()) {
                byte[] padding = new byte[1024 * 1024];
                for (int i = 0; i < 32; i++) output.write(padding);
            }
            doc.getDocumentCatalog().getCOSObject().setItem(COSName.getPDFName("Padding"), stream);
            var out = new ByteArrayOutputStream();
            doc.save(out);
            byte[] bytes = out.toByteArray();
            assertTrue(bytes.length > 32 << 20);
            var file = PublicPreprint.fetch(FILE, () -> true, (request, _) ->
                    DmtcsSourceTest.response(request, "application/octet-stream", bytes), TIMEOUT).orElseThrow();
            assertEquals(1, file.pages());
            assertTrue(file.matches(FILE));
            assertEquals(List.of(FILE), file.receipt().route());
            assertEquals("sha256-" + SourceDesk.hash(bytes), file.version());
        }
    }

    private static HttpResponse.BodySubscriber<byte[]> subscribe(HttpRequest request,
            HttpResponse.BodyHandler<byte[]> handler, int status, HttpHeaders headers) {
        var subscriber = handler.apply(new Reply(request, status, headers, null));
        subscriber.onSubscribe(new Flow.Subscription() {
            @Override public void request(long count) { }
            @Override public void cancel() { }
        });
        return subscriber;
    }

    @Test void eachNewBlockExtendsTheIdleDeadline() throws Exception {
        var pdf = DmtcsPdfTest.article(TITLE);
        var headers = HttpHeaders.of(Map.of("Content-Type", List.of("application/pdf")), (_, _) -> true);
        var file = PublicPreprint.fetch(FILE, () -> true, (request, handler) -> {
            var subscriber = subscribe(request, handler, 200, headers);
            Thread.startVirtualThread(() -> {
                try {
                    for (int i = 0; i < 8; i++) {
                        Thread.sleep(120);
                        subscriber.onNext(List.of(ByteBuffer.wrap(pdf, i, 1)));
                    }
                    subscriber.onNext(List.of(ByteBuffer.wrap(pdf, 8, pdf.length - 8)));
                    subscriber.onComplete();
                } catch (InterruptedException cancelled) {
                    subscriber.onError(cancelled);
                }
            });
            return subscriber.getBody().toCompletableFuture().thenApply(data -> new Reply(request, 200, headers, data));
        }, Duration.ofMillis(700)).orElseThrow();
        assertArrayEquals(pdf, file.pdf());
    }

    @Test void withoutAStrongValidatorAStalledTransferStopsAndReportsOnlyLocalMeasurements() {
        var headers = HttpHeaders.of(Map.of("Content-Type", List.of("application/pdf"),
                "Content-Length", List.of("100"), "ETag", List.of("W/\"weak\""),
                "Accept-Ranges", List.of("bytes")), (_, _) -> true);
        var calls = new AtomicInteger();
        var pending = new CompletableFuture<HttpResponse<byte[]>>();
        var failure = assertThrows(PublicPreprint.FetchException.class, () -> PublicPreprint.fetch(
                FILE, () -> true, (request, handler) -> {
                    assertEquals(1, calls.incrementAndGet());
                    var subscriber = subscribe(request, handler, 200, headers);
                    subscriber.onNext(List.of(ByteBuffer.wrap(new byte[20])));
                    return pending;
                }, Duration.ofMillis(20)));
        assertEquals(PublicPreprint.Failure.TIMEOUT, failure.failure());
        assertTrue(pending.isCancelled());
        assertEquals(20, failure.transferredBytes());
        assertTrue(failure.elapsedMillis() >= 20);
        assertFalse(failure.toString().contains(FILE));
        assertNull(failure.getCause());
    }

    @Test void resumesOnlyContiguousBytesFromTheExactSameRevision() throws Exception {
        byte[] pdf = DmtcsPdfTest.article(TITLE);
        String range = "bytes 20-" + (pdf.length - 1) + "/" + pdf.length;
        var complete = partial(pdf, TAG, range);
        assertArrayEquals(pdf, complete.pdf());
        assertThrows(IOException.class, () -> partial(pdf, "\"revision-3\"", range));
        assertThrows(IOException.class, () -> partial(pdf, TAG, range.replace("20-", "21-")));
    }

    private static PublicPreprint partial(byte[] pdf, String nextTag, String range) throws Exception {
        var calls = new AtomicInteger();
        return PublicPreprint.fetch(FILE, () -> true, (request, handler) -> {
            boolean first = calls.incrementAndGet() == 1;
            assertTrue(calls.get() <= 2);
            assertEquals(first ? Optional.empty() : Optional.of("bytes=20-"), request.headers().firstValue("Range"));
            assertEquals(first ? Optional.empty() : Optional.of(TAG), request.headers().firstValue("If-Range"));
            var headers = HttpHeaders.of(Map.of("Content-Type", List.of("application/pdf"),
                    "Content-Length", List.of(Integer.toString(first ? pdf.length : pdf.length - 20)),
                    "ETag", List.of(first ? TAG : nextTag),
                    first ? "Accept-Ranges" : "Content-Range", List.of(first ? "bytes" : range)), (_, _) -> true);
            int status = first ? 200 : 206;
            var subscriber = subscribe(request, handler, status, headers);
            if (first) {
                subscriber.onNext(List.of(ByteBuffer.wrap(pdf, 0, 20)));
                subscriber.onError(new EOFException());
            } else {
                subscriber.onNext(List.of(ByteBuffer.wrap(pdf, 20, pdf.length - 20)));
                subscriber.onComplete();
            }
            return subscriber.getBody().toCompletableFuture().thenApply(data -> new Reply(request, status, headers, data));
        }, TIMEOUT).orElseThrow();
    }
}
