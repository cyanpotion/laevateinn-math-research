package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.util.Matrix;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLSession;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

public final class PublicPreprintTest {
    private static final String ID = "2401.12345";
    private static final String URL = "https://arxiv.org/abs/" + ID;
    private static final String TEXT = "Every tree is connected.";
    private static final String DOI = "https://doi.org/10.48550/arXiv." + ID;
    private static final Duration TIMEOUT = Duration.ofSeconds(2);
    private static final HttpHeaders PDF = HttpHeaders.of(Map.of("Content-Type", List.of("application/pdf")),
            (_, _) -> true);
    private static final String PIN = ID + "v2";
    private static final String ABS = URL + "v2";
    private static final String PAGE = """
            <html><head><title>[2401.12345v2] Every tree is connected.</title>
            <meta property="og:url" content="https://arxiv.org/abs/2401.12345v2" />
            <meta name="citation_title" content="Every tree is connected." />
            <meta name="citation_arxiv_id" content="2401.12345" />
            <meta name="citation_pdf_url" content="https://arxiv.org/pdf/2401.12345" /></head>
            <body><a href="/pdf/2401.12345v2" class="abs-button download-pdf">View PDF</a></body></html>
            """;
    private static final HttpHeaders HTML = HttpHeaders.of(Map.of("Content-Type", List.of("text/html; charset=utf-8")),
            (_, _) -> true);

    /** Synthetic article and first-page margin stamp. The test never opens a remote document. */
    public static byte[] stamped(String version, String text) throws IOException {
        return document(text, "arXiv:" + version + "  [math.CO]  1 Jan 2024");
    }

    private static byte[] document(String text, String... stamps) throws IOException {
        return document(text, false, stamps);
    }

    private static byte[] document(String text, boolean invisible, String... stamps) throws IOException {
        try (var document = new PDDocument()) {
            var page = new PDPage();
            document.addPage(page);
            try (var stream = new PDPageContentStream(document, page)) {
                var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
                stream.beginText();
                stream.setFont(font, 12);
                stream.newLineAtOffset(75, 710);
                for (String line : text.lines().toList()) {
                    stream.showText(line);
                    stream.newLineAtOffset(0, -18);
                }
                stream.endText();
                for (String stamp : stamps) {
                    stream.beginText();
                    stream.setFont(font, 18);
                    if (invisible) stream.setRenderingMode(RenderingMode.NEITHER);
                    stream.setTextMatrix(Matrix.getRotateInstance(Math.PI / 2, 25, 200));
                    stream.showText(stamp);
                    stream.endText();
                }
            }
            var output = new ByteArrayOutputStream();
            document.save(output);
            return output.toByteArray();
        }
    }

    private record Reply(HttpRequest request, URI uri, int statusCode, HttpHeaders headers, byte[] body)
            implements HttpResponse<byte[]>, HttpResponse.ResponseInfo {
        @Override public Optional<HttpResponse<byte[]>> previousResponse() { return Optional.empty(); }
        @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
        @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
    }

    @Test void hostileOrAmbiguousInputNeverReachesTransport() throws Exception {
        assertFalse(PublicPreprint.supports(null));
        for (String origin : List.of("", " " + URL, URL + "\n", URL + "#page=2", URL + "?credential=private",
                URL + "v0", URL + "v01", URL + "v1.pdf", URL + "/../pdf", URL.replace("https:", "http:"),
                URL.replace("arxiv.org", "arxiv.org."), URL.replace("arxiv.org", "arxiv.org.private.invalid"),
                URL.replace("arxiv.org", "127.0.0.1"), URL.replace("arxiv.org", "localhost"),
                URL.replace("arxiv.org", "arxiv.org:443"), URL.replace("arxiv.org", "user@arxiv.org"),
                URL.replace("arxiv.org", "arxiv.org@127.0.0.1"), URL.replace("arxiv.org", "arx\u0456v.org"),
                URL.replace("abs/", "abs%2F"), URL.replace("abs/", "abs\\"), URL.replace("12345", "12%2F45"),
                DOI + "v2", DOI + "?key=private", DOI.replace("48550", "48551"), DOI.replace("arXiv", "other"),
                "file:///private.pdf", "arXiv:private/0010001", "arXiv:math/0704001", "arXiv:math/0611000",
                "arXiv:0703.0001", "arXiv:1412.00001", "arXiv:1501.0001", "arXiv:2413.00001",
                "arXiv:2400.00001", "arXiv:2401.00000")) {
            assertFalse(PublicPreprint.supports(origin), origin);
            assertTrue(PublicPreprint.identity(origin).isEmpty());
            assertTrue(PublicPreprint.fetch(origin, () -> true, (_, _) -> fail("Unexpected request"), TIMEOUT).isEmpty());
        }
    }

    @Test void manualAliasesCanPreventButNeverAuthorizeADownload() throws Exception {
        for (String manual : List.of(ID, ID + "v2", "https://www.arxiv.org/abs/" + ID,
                "https://www.arxiv.org/pdf/" + ID + "v3.pdf", "https://dx.doi.org/10.48550/arXiv." + ID)) {
            assertEquals(ID, PublicPreprint.identity(manual).orElseThrow());
            assertFalse(PublicPreprint.supports(manual));
            assertTrue(PublicPreprint.fetch(manual, () -> true, (_, _) -> fail("Unexpected request"), TIMEOUT).isEmpty());
        }
    }

    @Test void aliasesProduceOneBodylessGetOnlyToTheOfficialPdfAndPinItsActualVersion() throws Exception {
        var original = stamped(ID + "v3", TEXT);
        for (String origin : List.of(URL, URL + "v3", "https://arxiv.org/pdf/" + ID + "v3.pdf",
                "arXiv:" + ID + "v3", DOI, "doi:10.48550/arXiv." + ID, "10.48550/arxiv." + ID)) {
            assertEquals(ID, PublicPreprint.identity(origin).orElseThrow());
            var count = new AtomicInteger();
            var result = PublicPreprint.fetch(origin, () -> true, (request, _) -> {
                assertEquals(1, count.incrementAndGet());
                String suffix = origin.contains("v3") ? "v3" : "";
                assertEquals(URI.create("https://arxiv.org/pdf/" + ID + suffix), request.uri());
                assertEquals("GET", request.method());
                assertTrue(request.bodyPublisher().isEmpty());
                assertEquals(Set.of("Accept", "User-Agent"), request.headers().map().keySet());
                assertEquals("application/pdf", request.headers().firstValue("Accept").orElseThrow());
                assertEquals(TIMEOUT, request.timeout().orElseThrow());
                return CompletableFuture.completedFuture(new Reply(request, request.uri(), 200, PDF, original));
            }, TIMEOUT).orElseThrow();
            assertEquals(1, count.get());
            assertEquals(ID + "v3", result.version());
            assertEquals(1, result.pages());
            assertArrayEquals(original, result.pdf());
            assertFalse(result.toString().contains(ID));
            result.pdf()[0] = 0;
            assertArrayEquals(original, result.pdf());
        }
        var copy = original.clone();
        var verified = PublicPreprint.verify(URL, copy);
        copy[0] = 0;
        assertArrayEquals(original, verified.pdf());
    }

    @Test void historicalIdentifiersHaveTheirOwnArchiveAndSequenceRules() throws Exception {
        for (String id : List.of("math/0211159", "hep-th/9901001", "0704.0001", "1412.9999", "1501.00001")) {
            String version = id + "v12";
            String origin = "https://arxiv.org/pdf/" + version;
            assertEquals(id, PublicPreprint.identity(origin).orElseThrow());
            assertEquals(version, PublicPreprint.verify(origin, stamped(version, TEXT)).version());
        }
        var old = document(TEXT, "arXiv:hep-th/9901001v2  7 Feb 1999");
        assertEquals("hep-th/9901001v2", PublicPreprint.verify("https://arxiv.org/abs/hep-th/9901001", old).version());
    }

    @Test void aCitationFilenameOrAmbiguousWatermarkCannotAttestTheVersion() throws Exception {
        String line = "arXiv:" + ID + "v3  [math.CO]  1 Jan 2024";
        for (byte[] pdf : List.of(stamped(ID, TEXT), stamped(ID + "v0", TEXT), stamped(ID + "v2", line),
                stamped("2401.12346v3", line), document(line), document(TEXT, line, line), document(TEXT, true, line),
                stamped(ID + "v3", ""), document(TEXT, "arXiv:" + ID + "v3"),
                "%PDF-private-data".getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
            var failure = assertThrows(IOException.class, () -> PublicPreprint.verify(URL + "v3", pdf));
            assertFalse(failure.getMessage().contains("private"));
            assertNull(failure.getCause());
        }
        assertThrows(IOException.class, () -> PublicPreprint.verify(URL, document(line)));
        assertThrows(IOException.class, () -> PublicPreprint.verify(DOI, stamped("2401.12346v1", TEXT)));
    }

    private static HttpHeaders pinned(byte[] pdf) {
        return HttpHeaders.of(Map.of("Content-Type", List.of("application/pdf"),
                "Content-Length", List.of(String.valueOf(pdf.length)),
                "Content-Disposition", List.of("inline; filename=\"" + PIN + ".pdf\""),
                "Link", List.of("<https://arxiv.org/pdf/" + ID + ">; rel='canonical'")), (_, _) -> true);
    }

    private static HttpHeaders replace(HttpHeaders headers, String name, String... values) {
        var map = new HashMap<>(headers.map());
        if (values.length == 0) map.remove(name);
        else map.put(name, List.of(values));
        return HttpHeaders.of(map, (_, _) -> true);
    }

    private static PublicPreprint pinnedFetch(byte[] pdf, PublicPreprint.Sender summary) throws Exception {
        var requests = new AtomicInteger();
        return PublicPreprint.fetch(ABS, () -> true, (request, handler) -> {
            assertEquals("GET", request.method());
            assertTrue(request.bodyPublisher().isEmpty());
            assertEquals(Set.of("Accept", "User-Agent"), request.headers().map().keySet());
            assertEquals(TIMEOUT, request.timeout().orElseThrow());
            if (requests.incrementAndGet() == 1) {
                assertEquals("https://arxiv.org/pdf/" + PIN, request.uri().toString());
                return CompletableFuture.completedFuture(new Reply(request, request.uri(), 200, pinned(pdf), pdf));
            }
            assertEquals(2, requests.get());
            assertEquals(ABS, request.uri().toString());
            assertEquals("text/html", request.headers().firstValue("Accept").orElseThrow());
            return summary.send(request, handler);
        }, TIMEOUT).orElseThrow();
    }

    private static PublicPreprint.Sender summaryPage(String html) {
        return (request, _) -> CompletableFuture.completedFuture(
                new Reply(request, request.uri(), 200, HTML, html.getBytes(UTF_8)));
    }

    static PublicPreprint unstampedDownload() throws Exception {
        try (var paper = Loader.loadPDF(document("EVERY TREE\nIS CONNECTED."))) {
            try (var stream = new PDPageContentStream(paper, paper.getPage(0), PDPageContentStream.AppendMode.APPEND, true)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
                stream.newLineAtOffset(75, 550);
                stream.showText("A tree has no cycles.");
                stream.endText();
            }
            var bytes = new ByteArrayOutputStream();
            paper.save(bytes);
            return pinnedFetch(bytes.toByteArray(), summaryPage(PAGE));
        }
    }

    @Test void onlyMatchingOfficialVersionAndCompleteHeadingCanReplaceAnAbsentStamp() throws Exception {
        var fetched = unstampedDownload();
        assertEquals(PIN, fetched.version());
        assertEquals(TEXT, fetched.receipt().title());
        assertEquals(SourceDesk.hash(PAGE.getBytes(UTF_8)), fetched.receipt().abstractSha256());
        assertTrue(PublicPreprint.verifyCached(ABS, PIN, 1, fetched.pdf(), fetched.receipt()));
        assertThrows(IOException.class, () -> PublicPreprint.verify(ABS, fetched.pdf()));
        assertThrows(IOException.class, () -> PublicPreprint.verifyCached(ABS, PIN, 1, fetched.pdf(), null));
        assertFalse(PublicPreprint.verifyCached(ABS, PIN, 1, document(TEXT), fetched.receipt()));
        assertFalse(fetched.matches(URL));
        assertFalse(fetched.matches(DOI));
        assertFalse(fetched.matches(URL + "v1"));
        assertFalse(fetched.matches("https://arxiv.org/abs/2401.12346v2"));
        assertTrue(fetched.matches("https://arxiv.org/pdf/" + PIN + ".pdf"));
        var stamped = pinnedFetch(stamped(PIN, TEXT), (_, _) -> fail("Stamp is sufficient"));
        assertNull(stamped.receipt());
        for (byte[] bad : List.of(document("Every tree connected."), document(TEXT + " More."),
                document("Different title\n" + TEXT), document(TEXT + "\nMore"))) {
            assertThrows(IOException.class, () -> pinnedFetch(bad, summaryPage(PAGE)));
        }
    }

    @Test void neverConsultAnAbstractForMissingPinsConflictingMarginsOrUnverifiedHeaders() throws Exception {
        for (byte[] bad : List.of(stamped(ID + "v1", TEXT), stamped("2401.12346v2", TEXT),
                document(TEXT, "arXiv:" + PIN), document(TEXT, true, "arXiv:" + PIN),
                document(TEXT, "bad", "bad"), document(""))) {
            assertThrows(IOException.class, () -> pinnedFetch(bad, (_, _) -> fail("Cannot override a conflict")));
        }
        byte[] pdf = document(TEXT);
        var headers = pinned(pdf);
        for (String origin : List.of(URL, DOI, ABS)) {
            for (var partial : origin.equals(ABS) ? List.of(PDF, replace(headers, "Content-Length"),
                    replace(headers, "Content-Disposition"), replace(headers, "Link"),
                    replace(headers, "Content-Disposition", "inline; filename=\"" + ID + "v1.pdf\""),
                    replace(headers, "Link", "<https://arxiv.org/pdf/2401.12346>; rel='canonical'"),
                    replace(headers, "Link", "fake", headers.firstValue("Link").orElseThrow())) : List.of(headers)) {
                assertThrows(IOException.class, () -> PublicPreprint.fetch(origin, () -> true, (request, _) -> {
                    assertTrue(request.uri().getPath().startsWith("/pdf/"));
                    return CompletableFuture.completedFuture(new Reply(request, request.uri(), 200, partial, pdf));
                }, TIMEOUT));
            }
        }
    }

    @Test void rejectConflictingOrAmbiguousAbstractsRedirectsAndIncompleteResponses() throws Exception {
        var pdf = document(TEXT);
        for (String html : List.of(PAGE.replace("v2", "v1"), PAGE.replace("abs/" + PIN, "abs/" + ID),
                PAGE.replace("[" + PIN + "]", "[" + ID + "]"), PAGE.replace("citation_title", "not_title"),
                PAGE.replace("content=\"" + ID, "content=\"2401.12346"),
                PAGE.replace("https://arxiv.org/pdf/", "https://private.invalid/pdf/"),
                PAGE.replace("href=\"/pdf/" + PIN, "href=\"/pdf/" + ID + "v1"),
                PAGE.replace("</head>", "<meta name=\"citation_title\" content=\"other\"></head>"),
                PAGE.replace("</body>", "<a href=\"/pdf/" + ID + "v1\">conflict</a></body>"),
                PAGE.replace(TEXT, "Different title"), PAGE.replace(TEXT, "Every tree i\u017f connected."),
                "<!--" + PAGE + "-->", PAGE.substring(0, PAGE.indexOf("<body>")))) {
            var failure = assertThrows(IOException.class, () -> pinnedFetch(pdf, summaryPage(html)));
            assertNull(failure.getCause());
            assertFalse(failure.getMessage().contains("private"));
        }
        for (var headers : List.of(PDF, replace(HTML, "Content-Length", "9"), replace(HTML, "Content-Encoding", "gzip"),
                replace(HTML, "Location", ABS), replace(HTML, "Content-Range", "bytes 0-1/2"))) {
            assertThrows(IOException.class, () -> pinnedFetch(pdf, (request, _) -> CompletableFuture.completedFuture(
                    new Reply(request, request.uri(), 200, headers, PAGE.getBytes(UTF_8)))));
        }
        assertThrows(IOException.class, () -> pinnedFetch(pdf, (request, _) -> CompletableFuture.completedFuture(
                new Reply(request, URI.create(URL), 200, HTML, PAGE.getBytes(UTF_8)))));
        assertThrows(IOException.class, () -> pinnedFetch(pdf, (request, _) -> CompletableFuture.completedFuture(
                new Reply(request, request.uri(), 302, HTML, PAGE.getBytes(UTF_8)))));
        assertEquals(PIN, pinnedFetch(pdf, summaryPage(PAGE + " ".repeat(1 << 20))).version());
    }

    @Test void revocationAlsoCancelsTheIndependentAbstractRequest() throws Exception {
        var active = new AtomicBoolean(true);
        var waiting = new CompletableFuture<HttpResponse<byte[]>>();
        var pdf = document(TEXT);
        assertThrows(InterruptedException.class, () -> PublicPreprint.fetch(ABS, active::get, (request, _) -> {
            if (request.uri().getPath().startsWith("/pdf/")) {
                return CompletableFuture.completedFuture(new Reply(request, request.uri(), 200, pinned(pdf), pdf));
            }
            active.set(false);
            return waiting;
        }, TIMEOUT));
        assertTrue(waiting.isCancelled());
    }

    @Test void aLongDownloadMustStillPassVersionAndPageTreeChecks() throws Exception {
        try (var document = Loader.loadPDF(stamped(ID + "v1", TEXT))) {
            for (int i = 1; i < 300; i++) document.addPage(new PDPage());
            var output = new ByteArrayOutputStream();
            document.save(output);
            assertEquals(300, PublicPreprint.verify(URL, output.toByteArray()).pages());
            document.addPage(new PDPage());
            output.reset();
            document.save(output);
            byte[] original = output.toByteArray();
            var result = PublicPreprint.fetch(URL, () -> true, (request, _) -> CompletableFuture.completedFuture(
                    new Reply(request, request.uri(), 200, PDF, original)), TIMEOUT).orElseThrow();
            assertEquals(301, result.pages());
            assertEquals(ID + "v1", result.version());
            assertArrayEquals(original, result.pdf());
            assertThrows(IOException.class, () -> PublicPreprint.verify(URL + "v2", original));
            assertThrows(PaperPdf.PageLimitExceeded.class, () -> PaperPdf.validate(original));

            for (long count : new long[]{300, 302, (1L << 32) + 301}) {
                document.getPages().getCOSObject().setLong(COSName.COUNT, count);
                output.reset();
                document.save(output);
                assertThrows(IOException.class, () -> PublicPreprint.verify(URL, output.toByteArray()));
            }
        }
    }

    @Test void rejectsRedirectsNonPdfErrorsAndPartialOrOversizedReplies() throws Exception {
        var original = stamped(ID + "v1", TEXT);
        for (int status : List.of(206, 301, 302, 304, 307, 403, 404, 429, 503))
            reject(status, PDF, original, false);
        reject(200, PDF, original, true);
        reject(200, PDF, new byte[]{1, 2, 3}, false);
        for (var extra : Map.of("Content-Type", "text/html", "Content-Range", "bytes 0-1/2",
                "Content-Length", "33554433", "Content-Encoding", "gzip", "Location", "https://private.invalid").entrySet()) {
            var headers = new java.util.HashMap<>(PDF.map());
            headers.put(extra.getKey(), List.of(extra.getValue()));
            reject(200, HttpHeaders.of(headers, (_, _) -> true), original, false);
        }
        reject(200, HttpHeaders.of(Map.of("Content-Type", List.of("application/pdf"),
                "Content-Length", List.of("5")), (_, _) -> true), original, false);
    }

    private static void reject(int status, HttpHeaders headers, byte[] body, boolean moved) {
        var failure = assertThrows(IOException.class, () ->
                PublicPreprint.fetch(URL, () -> true, (request, _) -> CompletableFuture.completedFuture(
                        new Reply(request, moved ? URI.create("https://private.invalid") : request.uri(),
                                status, headers, body)), TIMEOUT));
        assertFalse(failure.getMessage().contains("private"));
        assertNull(failure.getCause());
    }

    @Test void bodyLimitAlsoAppliesWithoutADeclaredLength() throws Exception {
        var cancelled = new AtomicBoolean();
        var original = stamped(ID + "v1", TEXT);
        assertThrows(IOException.class, () -> PublicPreprint.fetch(URL, () -> true, (request, handler) -> {
            var reply = new Reply(request, request.uri(), 200, PDF, original);
            var subscriber = handler.apply(reply);
            subscriber.onSubscribe(new Flow.Subscription() {
                @Override public void request(long n) { }
                @Override public void cancel() { cancelled.set(true); }
            });
            int aboveBudget = PaperPdf.bookByteBudget() / (1 << 20) + 1;
            subscriber.onNext(Collections.nCopies(aboveBudget, ByteBuffer.allocate(1 << 20)));
            subscriber.onComplete();
            return subscriber.getBody().toCompletableFuture().thenApply(_ -> reply);
        }, TIMEOUT));
        assertTrue(cancelled.get());
    }

    @Test void revocationOrTimeoutCancelsAnUnfinishedRequestWithoutRetrying() {
        assertThrows(InterruptedException.class, () -> PublicPreprint.fetch(URL, () -> false,
                (_, _) -> fail("Revoked before submission"), TIMEOUT));
        var active = new AtomicBoolean(true);
        var waiting = new CompletableFuture<HttpResponse<byte[]>>();
        assertThrows(InterruptedException.class, () -> PublicPreprint.fetch(URL, active::get, (_, _) -> {
            active.set(false);
            return waiting;
        }, TIMEOUT));
        assertTrue(waiting.isCancelled());
        var stalled = new CompletableFuture<HttpResponse<byte[]>>();
        assertThrows(IOException.class, () ->
                PublicPreprint.fetch(URL, () -> true, (_, _) -> stalled, Duration.ofMillis(10)));
        assertTrue(stalled.isCancelled());
        var failed = CompletableFuture.<HttpResponse<byte[]>>failedFuture(new IOException("private route"));
        var error = assertThrows(IOException.class, () -> PublicPreprint.fetch(URL, () -> true, (_, _) -> failed, TIMEOUT));
        assertFalse(error.getMessage().contains("private"));
        assertNull(error.getCause());
    }
}
