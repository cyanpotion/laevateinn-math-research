package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.pdfbox.util.Matrix;
import org.apache.pdfbox.util.Vector;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.parser.ParserDelegator;
import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.Serial;
import java.io.StringReader;
import java.io.Writer;
import java.net.ProtocolException;
import java.net.ProxySelector;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** Anonymous access to selected public originals. No registration or citation verdict. */
public final class PublicPreprint {
    private static final int PDF_LIMIT = 32 << 20;
    private static final int ABSTRACT_LIMIT = 1 << 20;
    private static final Duration TIMEOUT = Duration.ofSeconds(45);
    private static final String UNAVAILABLE = "未能取得可核对的公开原件。";
    private static final String INVALID = "无法确认 arXiv 原文及其确切版本。";
    private static final String CANCELLED = "已取消获取公开原文。";

    public enum Failure { TIMEOUT, CONNECTION, HTTP_STATUS, RESPONSE_FORMAT, DOCUMENT }

    /** Only a fixed classification and local message cross the download boundary. */
    public static final class FetchException extends IOException {
        @Serial private static final long serialVersionUID = 1L;
        private final Failure failure;

        FetchException(Failure failure) {
            this(failure, failure == Failure.DOCUMENT ? INVALID : UNAVAILABLE);
        }

        private FetchException(Failure failure, String message) {
            super(message, null);
            this.failure = failure;
        }

        public Failure failure() { return failure; }
    }

    // https://info.arxiv.org/help/arxiv_identifier.html and https://info.arxiv.org/help/doi.html
    private static final Pattern ORIGIN = Pattern.compile(
            "(?:(?i:https://arxiv\\.org)/(?<path>abs|pdf)/|(?i:arxiv:) ?"
            + "|(?<doi>(?i:(?:https://doi\\.org/|doi: ?)?10\\.48550/arxiv\\.)))"
            + "(?<id>(?:(?<archive>[a-z-]+)/)?(?<month>[0-9]{4})(?<number>\\.?[0-9]{3,5}))"
            + "(?<version>v[1-9][0-9]{0,8})?(?<extension>\\.pdf)?");
    // Never turn arbitrary text supplied as a legacy archive name into a remote path.
    private static final Set<String> ARCHIVES = Set.of("acc-phys", "adap-org", "alg-geom", "ao-sci", "astro-ph",
            "atom-ph", "bayes-an", "chao-dyn", "chem-ph", "cmp-lg", "comp-gas", "cond-mat", "cs", "dg-ga",
            "funct-an", "gr-qc", "hep-ex", "hep-lat", "hep-ph", "hep-th", "math", "math-ph", "mtrl-th",
            "nlin", "nucl-ex", "nucl-th", "patt-sol", "physics", "plasm-ph", "q-alg", "q-bio", "quant-ph",
            "solv-int", "supr-con");
    private record Target(String id, String suffix) {
        String version() { return id + suffix; }
        URI uri() { return URI.create("https://arxiv.org/pdf/" + version()); }
        URI summary() { return URI.create("https://arxiv.org/abs/" + version()); }
    }

    private static Optional<Target> target(String origin) {
        if (origin == null || origin.length() > 180) return Optional.empty();
        var match = ORIGIN.matcher(origin);
        if (!match.matches() || match.group("extension") != null && !"pdf".equals(match.group("path"))
                || match.group("doi") != null && match.group("version") != null) return Optional.empty();
        int month = Integer.parseInt(match.group("month"));
        if (month % 100 < 1 || month % 100 > 12) return Optional.empty();
        String archive = match.group("archive");
        String number = match.group("number");
        if (archive == null) {
            if (month < 704 || !number.startsWith(".") || number.length() != (month < 1501 ? 5 : 6)
                    || Integer.parseInt(number.substring(1)) == 0) return Optional.empty();
        } else if (!ARCHIVES.contains(archive) || month > 703 && month < 9107
                || number.length() != 3 || "000".equals(number)) return Optional.empty();
        var suffix = match.group("version");
        return Optional.of(new Target(match.group("id"), suffix == null ? "" : suffix));
    }

    /** Recognition only. This never opens a connection. */
    public static boolean supports(String origin) {
        return target(origin).isPresent() || DmtcsArticle.parse(origin).isPresent();
    }

    public static String provider(String origin) {
        if (target(origin).isPresent()) return "arXiv";
        return DmtcsArticle.parse(origin).isPresent() ? "DMTCS" : "";
    }

    /** Aliases and different revisions of one paper share an identity for local removal decisions. */
    static Optional<String> identity(String origin) {
        if (origin == null || origin.length() > 180) return Optional.empty();
        // Older manual registrations can veto a download without authorizing any additional routes.
        String local = origin.replaceFirst("(?i)^https://www\\.arxiv\\.org/", "https://arxiv.org/")
                .replaceFirst("(?i)^https://dx\\.doi\\.org/", "https://doi.org/");
        return target(local).or(() -> target("arXiv:" + local)).map(Target::id)
                .or(() -> DmtcsArticle.parse(local).map(article -> "dmtcs." + article.id()));
    }

    private final String version;
    private final byte[] pdf;
    private final int pages;
    private final Receipt receipt;

    private PublicPreprint(Inspection checked, Receipt receipt) {
        this.version = checked.version;
        this.pdf = checked.pdf;
        this.pages = checked.pages;
        this.receipt = receipt;
    }

    Receipt receipt() { return receipt; }

    boolean matches(String origin) {
        if (DmtcsArticle.parse(origin).isPresent())
            return receipt != null && receipt.matches(origin, version, SourceDesk.hash(pdf));
        return target(origin).filter(t -> t.suffix.isEmpty() ? receipt == null && version.startsWith(t.id + "v")
                : version.equals(t.version())).isPresent();
    }

    /** Only fixed official routes can issue a receipt binding PDF bytes to their public metadata. */
    record Receipt(String version, String title, String pdfSha256, String abstractSha256) {
        boolean matches(String origin, String registered, String digest) {
            return version.equals(registered) && pdfSha256.equals(digest) && !title.isBlank()
                    && abstractSha256.matches("[0-9a-f]{64}")
                    && (target(origin).filter(t -> !t.suffix.isEmpty() && t.version().equals(version)).isPresent()
                    || DmtcsArticle.parse(origin).filter(article -> article.acceptsVersion(version)).isPresent());
        }
    }

    /** Full identifier including the actual version, even for a DOI or unversioned citation. */
    public String version() { return version; }
    public int pages() { return pages; }
    public byte[] pdf() { return pdf.clone(); }
    @Override public String toString() { return "PublicPreprint[local PDF]"; }

    // arxiv.org/robots.txt asks general clients to space requests by 15 seconds across workers.
    private static final ReentrantLock ACCESS = new ReentrantLock();
    private static long nextAccess = System.nanoTime();

    /** Only the identifier enters the fixed PDF and abstract URLs. A null proxy selects a direct connection. */
    public static Optional<PublicPreprint> fetch(String origin, ProxySelector proxy, BooleanSupplier active)
            throws IOException, InterruptedException {
        if (!supports(origin)) return Optional.empty();
        check(active);
        while (!ACCESS.tryLock(200, TimeUnit.MILLISECONDS)) check(active);
        try {
            check(active);
            var tls = SSLContext.getInstance("TLS");
            tls.init(new KeyManager[0], null, null);
            var client = HttpClient.newBuilder().sslContext(tls).connectTimeout(Duration.ofSeconds(8))
                    .proxy(proxy == null ? HttpClient.Builder.NO_PROXY : proxy)
                    .followRedirects(HttpClient.Redirect.NEVER).build();
            try {
                return fetch(origin, active, (request, handler) -> {
                    long wait;
                    while ((wait = nextAccess - System.nanoTime()) > 0) {
                        check(active);
                        TimeUnit.NANOSECONDS.sleep(Math.min(wait, TimeUnit.MILLISECONDS.toNanos(200)));
                    }
                    check(active);
                    nextAccess = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                    return client.sendAsync(request, handler);
                }, TIMEOUT);
            } finally {
                client.shutdownNow();
            }
        } catch (GeneralSecurityException | RuntimeException failure) {
            check(active);
            throw new FetchException(transportFailure(failure, Failure.CONNECTION));
        } finally {
            ACCESS.unlock();
        }
    }

    @FunctionalInterface
    interface Sender {
        CompletableFuture<HttpResponse<byte[]>> send(HttpRequest request, HttpResponse.BodyHandler<byte[]> handler)
                throws InterruptedException;
    }

    private static void check(BooleanSupplier active) throws InterruptedException {
        if (Thread.currentThread().isInterrupted() || !active.getAsBoolean()) throw new InterruptedException(CANCELLED);
    }

    @FunctionalInterface
    private interface DocumentCheck<T> {
        T verify() throws IOException;
    }

    private static <T> T document(String message, DocumentCheck<T> check) throws IOException {
        try {
            return check.verify();
        } catch (InterruptedIOException cancelled) {
            throw new InterruptedIOException(CANCELLED);
        } catch (IOException | RuntimeException invalid) {
            throw new FetchException(Failure.DOCUMENT, message);
        }
    }

    static Optional<PublicPreprint> fetch(String origin, BooleanSupplier active, Sender sender, Duration timeout)
            throws IOException, InterruptedException {
        var journal = DmtcsArticle.parse(origin);
        if (journal.isPresent()) {
            var article = journal.get();
            try {
                var record = get(article.metadataUri(), Media.JSON, active, sender, timeout);
                var info = document("无法确认 DMTCS 文章、发表状态及其 HAL 版本。", () -> article.read(record.body()));
                var response = get(article.pdfUri(), Media.PDF, active, sender, timeout);
                int pages = document("无法确认 DMTCS 原件的首页题名及正文。",
                        () -> DmtcsPdf.verify(info.title(), response.body()));
                var receipt = new Receipt(info.version(), info.title(), SourceDesk.hash(response.body()),
                        SourceDesk.hash(record.body()));
                return Optional.of(new PublicPreprint(new Inspection(info.version(), response.body().clone(),
                        pages, info.title()), receipt));
            } finally {
                check(active);
            }
        }
        var target = target(origin);
        if (target.isEmpty()) return Optional.empty();
        var expected = target.get();
        var response = get(expected.uri(), Media.PDF, active, sender, timeout);
        try {
            boolean pinned = pinnedResponse(expected, response.headers());
            var checked = document(INVALID, () -> inspect(expected, response.body(), pinned));
            if (checked.heading == null) return Optional.of(new PublicPreprint(checked, null));
            var summary = get(expected.summary(), Media.HTML, active, sender, timeout);
            String title = document(INVALID, () -> AbstractPage.confirm(expected, checked.heading, summary.body()));
            var receipt = new Receipt(expected.version(), title,
                    SourceDesk.hash(checked.pdf), SourceDesk.hash(summary.body()));
            return Optional.of(new PublicPreprint(checked, receipt));
        } finally {
            check(active);
        }
    }

    private enum Media {
        PDF("application/pdf", PDF_LIMIT), HTML("text/html", ABSTRACT_LIMIT), JSON("application/json", ABSTRACT_LIMIT);

        final String accept;
        final int limit;

        Media(String accept, int limit) {
            this.accept = accept;
            this.limit = limit;
        }

        boolean matches(String type) {
            if (this == HTML) return "text/html; charset=utf-8".equalsIgnoreCase(type);
            return accept.equalsIgnoreCase(type)
                    || this == JSON && type.matches("(?i)application/json; *charset=utf-8");
        }
    }

    private static Failure transportFailure(Throwable failure, Failure stage) {
        if (stage == Failure.HTTP_STATUS) return stage;
        var seen = new IdentityHashMap<Throwable, Boolean>();
        for (var cause = failure; cause != null && seen.put(cause, true) == null; cause = cause.getCause()) {
            if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException
                    || cause instanceof TimeoutException) return Failure.TIMEOUT;
            if (cause instanceof EOFException || cause instanceof ProtocolException) stage = Failure.RESPONSE_FORMAT;
        }
        return stage;
    }

    private static HttpResponse<byte[]> get(URI uri, Media media, BooleanSupplier active,
                                            Sender sender, Duration timeout) throws IOException, InterruptedException {
        var builder = HttpRequest.newBuilder(uri).timeout(timeout).header("Accept", media.accept)
                .header("User-Agent", "Laevateinn/1.0 (citation lookup)");
        if (media == Media.JSON) builder.header("Accept-Encoding", "identity");
        var request = builder.GET().build();
        int limit = media.limit;
        var limited = HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), limit);
        check(active);
        HttpResponse<byte[]> response;
        // A body handler may fail on a different thread before sendAsync yields any response.
        // Once headers arrive, a failed or truncated body belongs to the response stage.
        var stage = new AtomicReference<>(Failure.CONNECTION);
        try {
            var future = sender.send(request, info -> {
                int status = info.statusCode();
                stage.set(status == 200 ? Failure.RESPONSE_FORMAT : Failure.HTTP_STATUS);
                if (!accept(status, info.headers(), media)) throw new IllegalArgumentException();
                return limited.apply(info);
            });
            try {
                long deadline = System.nanoTime() + timeout.toNanos();
                while (true) {
                    check(active);
                    long left = deadline - System.nanoTime();
                    if (left <= 0) throw new FetchException(Failure.TIMEOUT);
                    try {
                        response = future.get(Math.min(left, TimeUnit.MILLISECONDS.toNanos(200)), TimeUnit.NANOSECONDS);
                        break;
                    } catch (TimeoutException waiting) {
                        // Check revocation even if the server stops sending the response body.
                    }
                }
            } finally {
                if (!future.isDone()) future.cancel(true);
            }
            check(active);
            stage.set(Failure.RESPONSE_FORMAT);
            if (response.statusCode() != 200) throw new FetchException(Failure.HTTP_STATUS);
            if (!uri.equals(response.uri()) || response.previousResponse().isPresent()
                    || !accept(response.statusCode(), response.headers(), media)
                    || response.body().length > limit
                    || response.headers().firstValueAsLong("Content-Length").orElse(response.body().length)
                    != response.body().length) throw new FetchException(Failure.RESPONSE_FORMAT);
        } catch (InterruptedException cancelled) {
            throw new InterruptedException(CANCELLED);
        } catch (ExecutionException | RuntimeException failure) {
            check(active);
            throw new FetchException(transportFailure(failure, stage.get()));
        }
        return response;
    }

    private static boolean accept(int status, HttpHeaders headers, Media media) {
        var types = headers.allValues("Content-Type");
        var sizes = headers.allValues("Content-Length");
        return status == 200 && types.size() == 1 && media.matches(types.getFirst())
                && headers.allValues("Content-Encoding").isEmpty() && headers.allValues("Content-Range").isEmpty()
                && headers.allValues("Location").isEmpty() && (sizes.isEmpty() || sizes.size() == 1
                && sizes.getFirst().matches("[1-9][0-9]{0,7}") && Integer.parseInt(sizes.getFirst()) <= media.limit);
    }

    // A filename alone cannot establish the version. A missing, malformed or duplicate header
    // disables only the alternate check. The ordinary stamped path needs no extra request.
    private static boolean pinnedResponse(Target expected, HttpHeaders headers) {
        String canonical = "<https://arxiv.org/pdf/" + expected.id + ">; rel=";
        var links = headers.allValues("Link");
        return !expected.suffix.isEmpty() && headers.firstValue("Content-Length").isPresent()
                && headers.allValues("Content-Disposition").equals(List.of("inline; filename=\"" + expected.version() + ".pdf\""))
                && (links.equals(List.of(canonical + "'canonical'")) || links.equals(List.of(canonical + "\"canonical\"")));
    }

    /** Read only arXiv metadata. No scripts, links, images or styles are executed or fetched. */
    private static final class AbstractPage extends HTMLEditorKit.ParserCallback {
        private final Map<String, String> fields = new HashMap<>();
        private final String download;
        private boolean inTitle, linked, conflict;

        AbstractPage(Target expected) { download = expected.uri().getPath(); }

        @Override public void handleStartTag(HTML.Tag tag, MutableAttributeSet attributes, int position) {
            if (tag == HTML.Tag.TITLE) inTitle = true;
            if (tag != HTML.Tag.A) return;
            String href = String.valueOf(attributes.getAttribute(HTML.Attribute.HREF));
            String style = String.valueOf(attributes.getAttribute(HTML.Attribute.CLASS));
            if (href.startsWith("/pdf/") || style.contains("download-pdf") || style.equals("mobile-submission-download")) {
                if (href.equals(download)) linked = true;
                else conflict = true;
            }
        }

        @Override public void handleEndTag(HTML.Tag tag, int position) {
            if (tag == HTML.Tag.TITLE) inTitle = false;
        }

        @Override public void handleText(char[] data, int position) {
            if (inTitle && fields.put("title", new String(data)) != null) conflict = true;
        }

        @Override public void handleSimpleTag(HTML.Tag tag, MutableAttributeSet attributes, int position) {
            if (tag != HTML.Tag.META) return;
            String key = "og:url".equals(attributes.getAttribute("property")) ? "og:url"
                    : String.valueOf(attributes.getAttribute(HTML.Attribute.NAME));
            if (!Set.of("citation_arxiv_id", "citation_pdf_url", "citation_title", "og:url").contains(key)) return;
            Object value = attributes.getAttribute(HTML.Attribute.CONTENT);
            if (!(value instanceof String text) || fields.put(key, text) != null) conflict = true;
        }

        static String confirm(Target expected, String heading, byte[] html) throws IOException {
            var page = new AbstractPage(expected);
            try {
                var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(html));
                new ParserDelegator().parse(new StringReader(text.toString()), page, true);
            } catch (IOException | RuntimeException | StackOverflowError invalid) {
                throw new IOException(INVALID);
            }
            var fields = page.fields;
            String title = fields.get("citation_title");
            if (page.conflict || !page.linked || title == null || title.isBlank()
                    || !expected.summary().toString().equals(fields.get("og:url"))
                    || !expected.id.equals(fields.get("citation_arxiv_id"))
                    || !("https://arxiv.org/pdf/" + expected.id).equals(fields.get("citation_pdf_url"))
                    || !("[" + expected.version() + "] " + title).equals(fields.get("title"))
                    || !sameTitle(title, heading)) throw new IOException(INVALID);
            return title;
        }
    }

    private static boolean sameTitle(String title, String heading) {
        return heading != null && normalizeTitle(title).equals(normalizeTitle(heading));
    }

    private static String normalizeTitle(String value) {
        char[] text = value.strip().replaceAll("\\s++", " ").toCharArray();
        for (int i = 0; i < text.length; i++) {
            if (text[i] >= 'A' && text[i] <= 'Z') text[i] += 'a' - 'A';
        }
        return new String(text);
    }

    /** Raw bytes have no trusted HTTP context and must contain an unambiguous visible stamp. */
    public static PublicPreprint verify(String origin, byte[] pdf) throws IOException {
        var expected = target(origin).orElseThrow(() -> new IOException(INVALID));
        return new PublicPreprint(inspect(expected, pdf, false), null);
    }

    /** Recheck a managed snapshot with its persisted receipt. Never mints a fresh download. */
    static boolean verifyCached(String origin, String version, int pages, byte[] pdf, Receipt receipt) throws IOException {
        if (DmtcsArticle.parse(origin).isPresent()) {
            return receipt != null && receipt.matches(origin, version, SourceDesk.hash(pdf))
                    && pages == DmtcsPdf.verify(receipt.title, pdf);
        }
        var expected = target(origin).orElseThrow(() -> new IOException(INVALID));
        var checked = inspect(expected, pdf, receipt != null);
        return pages == checked.pages && version.equals(checked.version) && (receipt == null
                || receipt.matches(origin, version, SourceDesk.hash(checked.pdf)) && sameTitle(receipt.title, checked.heading));
    }

    private record Inspection(String version, byte[] pdf, int pages, String heading) { }

    private static Inspection inspect(Target expected, byte[] pdf, boolean pinned) throws IOException {
        if (pdf == null || pdf.length > PDF_LIMIT) throw new IOException(INVALID);
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException(CANCELLED);
        byte[] snapshot = pdf.clone();
        try {
            return PaperPdf.readSource(snapshot, document -> {
                var reader = new Stamp(pinned);
                reader.writeText(document, Writer.nullWriter());
                if (!reader.body) throw new IOException();
                if (pinned && reader.margin.isEmpty() && !reader.hidden && !reader.heading.isEmpty()) {
                    return new Inspection(expected.version(), snapshot, document.getNumberOfPages(), reader.heading.toString());
                }
                var stamp = Stamp.FORMAT.matcher(reader.margin.toString().strip());
                if (!stamp.matches() || !expected.id.equals(stamp.group(1))
                        || !expected.suffix.isEmpty() && !expected.suffix.equals(stamp.group(2))) throw new IOException();
                return new Inspection(expected.id + stamp.group(2), snapshot, document.getNumberOfPages(), null);
            });
        } catch (IOException | RuntimeException invalid) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException(CANCELLED);
            // Do not propagate parser diagnostics, body text or transport details into a request or report.
            throw new IOException(INVALID);
        }
    }

    /** Horizontal citations never establish the version. A conflicting or malformed margin always fails. */
    private static final class Stamp extends PDFTextStripper {
        static final Pattern FORMAT = Pattern.compile("arXiv:([a-z0-9./-]+)(v[1-9][0-9]{0,8})"
                + "(?:\\h*\\[[A-Za-z.-]+]\\h*|\\h+)(?:0?[1-9]|[12][0-9]|3[01])\\h*(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)"
                + "\\h*(?:19|20)[0-9]{2}");
        final StringBuilder margin = new StringBuilder();
        final StringBuilder heading = new StringBuilder();
        private boolean collect;
        private float size, line;
        private PDRectangle crop;
        private int operators;
        boolean body, hidden;

        Stamp(boolean pinned) { collect = pinned; }

        @Override public void processPage(PDPage page) throws IOException {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            if (getCurrentPageNo() > 1 && (body || margin.isEmpty())) return;
            crop = page.getCropBox();
            super.processPage(page);
        }

        // Apply the same visibility checks and operator budget as the local reading preview.
        @Override protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
            if (Thread.currentThread().isInterrupted() || ++operators > 2_000_000) throw new IOException();
            super.processOperator(operator, operands);
        }

        @Override public void beginMarkedContentSequence(COSName tag, COSDictionary properties) {
            super.beginMarkedContentSequence(tag, null);
        }

        @Override protected void showGlyph(Matrix matrix, PDFont font, int code, Vector displacement) throws IOException {
            var state = getGraphicsState();
            var mode = state.getTextState().getRenderingMode();
            if (crop.contains(matrix.getTranslateX(), matrix.getTranslateY())
                    && (mode.isFill() && state.getNonStrokeAlphaConstant() > 0
                    || mode.isStroke() && state.getAlphaConstant() > 0)) super.showGlyph(matrix, font, code, displacement);
            else hidden = true;
        }

        @Override protected void processTextPosition(TextPosition glyph) {
            if (Thread.currentThread().isInterrupted()) throw new IllegalStateException();
            String text = glyph.getUnicode();
            if (text == null) return;
            if (glyph.getDir() == 90 && glyph.getX() >= 0 && glyph.getX() < glyph.getPageWidth() / 10) {
                if (getCurrentPageNo() == 1) {
                    if (text.length() > 256 - margin.length()) throw new IllegalArgumentException();
                    margin.append(text);
                }
            } else {
                if (!body && text.codePoints().anyMatch(Character::isLetter)) body = true;
                if (collect && getCurrentPageNo() == 1 && glyph.getDir() == 0
                        && glyph.getY() <= glyph.getPageHeight() / 2) heading(glyph, text);
            }
        }

        // Keep only the first horizontal heading, including wrapped lines in the same type size.
        // Never look for an approximate title or a substring elsewhere in the article.
        private void heading(TextPosition glyph, String text) {
            if (text.isBlank() && heading.isEmpty()) return;
            if (heading.isEmpty()) size = glyph.getFontSizeInPt();
            boolean overflow = text.length() >= ABSTRACT_LIMIT - heading.length();
            if (size != glyph.getFontSizeInPt() || overflow) {
                collect = false;
                // A change of size within the same line could truncate the title.
                if (overflow || line == glyph.getY()) heading.setLength(0);
                return;
            }
            if (!heading.isEmpty() && line != glyph.getY()) heading.append(' ');
            line = glyph.getY();
            heading.append(text);
        }
    }
}
