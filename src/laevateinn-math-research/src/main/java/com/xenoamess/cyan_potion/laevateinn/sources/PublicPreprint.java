package com.xenoamess.cyan_potion.laevateinn.sources;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicTransfer.Media;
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
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** Anonymous access to selected public originals. No registration or citation verdict. */
public final class PublicPreprint {
    private static final int HEADING_LIMIT = 1 << 20;
    private static final Duration TIMEOUT = Duration.ofSeconds(45);
    private static final String UNAVAILABLE = "未能取得可核对的公开原件。";
    private static final String INVALID = "无法确认 arXiv 原文及其确切版本。";
    private static final String CANCELLED = "已取消获取公开原文。";

    public enum Failure { TIMEOUT, CONNECTION, HTTP_STATUS, RESPONSE_FORMAT, DOCUMENT }

    /** Only local classifications, measurements and messages cross the download boundary. */
    public static final class FetchException extends IOException {
        @Serial private static final long serialVersionUID = 1L;
        private final Failure failure;
        private final long transferredBytes;
        private final long elapsedMillis;

        FetchException(Failure failure) {
            this(failure, failure == Failure.DOCUMENT ? INVALID : UNAVAILABLE);
        }

        private FetchException(Failure failure, String message) {
            this(failure, message, 0, 0);
        }

        private FetchException(Failure failure, String message, long transferredBytes, long elapsedMillis) {
            super(message, null);
            this.failure = failure;
            this.transferredBytes = transferredBytes;
            this.elapsedMillis = elapsedMillis;
        }

        FetchException measured(long bytes, long started) {
            return new FetchException(failure, getMessage(), bytes, (System.nanoTime() - started) / 1_000_000);
        }

        public Failure failure() { return failure; }
        public long transferredBytes() { return transferredBytes; }
        public long elapsedMillis() { return elapsedMillis; }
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
        return target(origin).isPresent() || DmtcsArticle.parse(origin).isPresent()
                || PublicAddress.publication(origin).isPresent();
    }

    public static String provider(String origin) {
        if (target(origin).isPresent()) return "arXiv";
        if (DmtcsArticle.parse(origin).isPresent()) return "DMTCS";
        return PublicAddress.publication(origin).isPresent() ? "公开网站" : "";
    }

    /** Aliases and different revisions of one paper share an identity for local removal decisions. */
    static Optional<String> identity(String origin) {
        if (origin == null) return Optional.empty();
        // Older manual registrations can veto a download without authorizing any additional routes.
        String local = origin.replaceFirst("(?i)^https://www\\.arxiv\\.org/", "https://arxiv.org/")
                .replaceFirst("(?i)^https://dx\\.doi\\.org/", "https://doi.org/");
        return target(local).or(() -> target("arXiv:" + local)).map(Target::id)
                .or(() -> DmtcsArticle.parse(local).map(article -> "dmtcs." + article.id()))
                .or(() -> PublicAddress.publication(local).map(URI::toString));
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
        if (receipt != null) return receipt.matches(origin, version, SourceDesk.hash(pdf));
        return target(origin).filter(t -> t.suffix.isEmpty() ? version.startsWith(t.id + "v")
                : version.equals(t.version())).isPresent();
    }

    /** Keep old official receipts byte-compatible. A generic snapshot attests only to its route and exact bytes. */
    record Receipt(String version, String title, String pdfSha256, String abstractSha256,
                   @JsonInclude(JsonInclude.Include.NON_NULL) @JsonSetter(nulls = Nulls.SET) List<String> route) {
        Receipt(String version, String title, String pdfSha256, String abstractSha256) {
            this(version, title, pdfSha256, abstractSha256, null);
        }

        boolean matches(String origin, String registered, String digest) {
            if (!version.equals(registered) || !pdfSha256.equals(digest)) return false;
            if (route != null) {
                if (route.isEmpty() || route.stream().anyMatch(hop -> PublicAddress.parse(hop).isEmpty())) return false;
                if (version.startsWith("sha256-")) {
                    return version.equals("sha256-" + digest) && title.isEmpty()
                            && (abstractSha256.isEmpty() || abstractSha256.matches("[0-9a-f]{64}"))
                            && PublicAddress.publication(origin).map(URI::toString).filter(route.getFirst()::equals).isPresent();
                }
                var official = target(origin).map(Target::uri).or(() -> DmtcsArticle.parse(origin).map(DmtcsArticle::pdfUri));
                if (official.map(URI::toString).filter(route.getFirst()::equals).isEmpty()) return false;
                if (title.isEmpty() && abstractSha256.isEmpty()) {
                    return target(origin).filter(t -> t.suffix.isEmpty() ? version.startsWith(t.id + "v")
                            : t.version().equals(version)).isPresent();
                }
            }
            return !title.isBlank()
                    && abstractSha256.matches("[0-9a-f]{64}")
                    && (target(origin).filter(t -> !t.suffix.isEmpty() && t.version().equals(version)).isPresent()
                    || DmtcsArticle.parse(origin).filter(article -> article.acceptsVersion(version)).isPresent());
        }
    }

    /** An official version identifier, or the exact content fingerprint for a public snapshot. */
    public String version() { return version; }
    public int pages() { return pages; }
    public byte[] pdf() { return pdf.clone(); }
    @Override public String toString() { return "PublicPreprint[local PDF]"; }

    /** A null proxy selects a direct connection. Share only identical downloads on the same route. */
    public static Optional<PublicPreprint> fetch(String origin, ProxySelector proxy, BooleanSupplier active)
            throws IOException, InterruptedException {
        var uri = target(origin).map(Target::uri).or(() -> DmtcsArticle.parse(origin).map(DmtcsArticle::pdfUri))
                .or(() -> PublicAddress.publication(origin));
        if (uri.isEmpty()) return Optional.empty();
        return PublicDownloads.share(uri.get().toString(), proxy, active, () -> download(origin, proxy, active));
    }

    private static Optional<PublicPreprint> download(String origin, ProxySelector proxy, BooleanSupplier active)
            throws IOException, InterruptedException {
        try {
            check(active);
            var tls = SSLContext.getInstance("TLS");
            tls.init(new KeyManager[0], null, null);
            var client = HttpClient.newBuilder().sslContext(tls).connectTimeout(TIMEOUT)
                    .proxy(proxy == null ? HttpClient.Builder.NO_PROXY : proxy)
                    .followRedirects(HttpClient.Redirect.NEVER).build();
            try {
                return fetch(origin, active, (request, handler) -> {
                    PublicDownloads.await(request.uri(), active);
                    try {
                        PublicAddress.checkNetwork(request.uri());
                    } catch (IOException unavailable) {
                        throw new FetchException(Failure.CONNECTION);
                    }
                    check(active);
                    return client.sendAsync(request, info -> {
                        PublicDownloads.observe(request.uri(), info.statusCode(), info.headers());
                        return handler.apply(info);
                    });
                }, TIMEOUT);
            } finally {
                client.shutdownNow();
            }
        } catch (GeneralSecurityException | RuntimeException failure) {
            check(active);
            throw new FetchException(transportFailure(failure, Failure.CONNECTION));
        }
    }

    @FunctionalInterface
    interface Sender {
        CompletableFuture<HttpResponse<byte[]>> send(HttpRequest request, HttpResponse.BodyHandler<byte[]> handler)
                throws IOException, InterruptedException;
    }

    static void check(BooleanSupplier active) throws InterruptedException {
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
                var record = new PublicTransfer(active, sender, timeout).get(article.metadataUri(), Media.JSON);
                var info = document("无法确认 DMTCS 文章、发表状态及其 HAL 版本。", () -> article.read(record.body()));
                var response = new PublicTransfer(active, sender, timeout).get(article.pdfUri(), Media.PDF);
                int pages = document("无法确认 DMTCS 原件的首页题名及正文。",
                        () -> DmtcsPdf.verify(info.title(), response.body()));
                var receipt = new Receipt(info.version(), info.title(), SourceDesk.hash(response.body()),
                        SourceDesk.hash(record.body()), response.route().size() == 1 ? null : response.route());
                return Optional.of(new PublicPreprint(new Inspection(info.version(), response.body().clone(),
                        pages, info.title()), receipt));
            } finally {
                check(active);
            }
        }
        var target = target(origin);
        if (target.isEmpty()) return fetchArticle(origin, active, sender, timeout);
        var expected = target.get();
        var response = new PublicTransfer(active, sender, timeout).get(expected.uri(), Media.PDF);
        try {
            boolean pinned = expected.uri().getHost().equals(response.uri().getHost())
                    && pinnedResponse(expected, response.headers());
            var checked = document(INVALID, () -> inspect(expected, response.body(), pinned));
            var route = response.route().size() == 1 ? null : response.route();
            if (checked.heading == null) {
                var receipt = route == null ? null : new Receipt(checked.version, "", SourceDesk.hash(checked.pdf), "", route);
                return Optional.of(new PublicPreprint(checked, receipt));
            }
            var summary = new PublicTransfer(active, sender, timeout).get(expected.summary(), Media.HTML);
            String title = document(INVALID, () -> AbstractPage.confirm(expected, checked.heading, summary.body()));
            var receipt = new Receipt(expected.version(), title,
                    SourceDesk.hash(checked.pdf), SourceDesk.hash(summary.body()), route);
            return Optional.of(new PublicPreprint(checked, receipt));
        } finally {
            check(active);
        }
    }

    private static Optional<PublicPreprint> fetchArticle(String origin, BooleanSupplier active, Sender sender, Duration timeout)
            throws IOException, InterruptedException {
        var address = PublicAddress.publication(origin);
        if (address.isEmpty()) return Optional.empty();
        var transfer = new PublicTransfer(active, sender, timeout);
        try {
            var first = transfer.get(address.get(), Media.ARTICLE);
            var pdf = first;
            if (first.html()) {
                URI link = document("未在公开页面找到可核对的原文。", () -> PublicArticlePage.download(first.uri(), first.body()));
                pdf = transfer.get(link, Media.ARTICLE);
                if (pdf.html()) throw new FetchException(Failure.RESPONSE_FORMAT);
            }
            byte[] bytes = pdf.body().clone();
            int pages = document("公开原文未通过 PDF 文件检查。",
                    () -> PaperPdf.readBook(bytes, doc -> doc.getNumberOfPages()));
            String digest = SourceDesk.hash(bytes);
            String version = "sha256-" + digest;
            var receipt = new Receipt(version, "", digest, first.html() ? SourceDesk.hash(first.body()) : "", pdf.route());
            return Optional.of(new PublicPreprint(new Inspection(version, bytes, pages, null), receipt));
        } finally {
            check(active);
        }
    }

    static Failure transportFailure(Throwable failure, Failure stage) {
        if (stage == Failure.HTTP_STATUS) return stage;
        var seen = new IdentityHashMap<Throwable, Boolean>();
        for (var cause = failure; cause != null && seen.put(cause, true) == null; cause = cause.getCause()) {
            if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException
                    || cause instanceof TimeoutException) return Failure.TIMEOUT;
            if (cause instanceof EOFException || cause instanceof ProtocolException) stage = Failure.RESPONSE_FORMAT;
        }
        return stage;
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
        if (PublicAddress.publication(origin).isPresent()) {
            return receipt != null && receipt.matches(origin, version, SourceDesk.hash(pdf))
                    && pages == PaperPdf.readBook(pdf, doc -> doc.getNumberOfPages());
        }
        if (DmtcsArticle.parse(origin).isPresent()) {
            return receipt != null && receipt.matches(origin, version, SourceDesk.hash(pdf))
                    && pages == DmtcsPdf.verify(receipt.title, pdf);
        }
        var expected = target(origin).orElseThrow(() -> new IOException(INVALID));
        boolean pinned = receipt != null && !receipt.title.isEmpty();
        var checked = inspect(expected, pdf, pinned);
        return pages == checked.pages && version.equals(checked.version) && (receipt == null
                || receipt.matches(origin, version, SourceDesk.hash(checked.pdf))
                && (!pinned || sameTitle(receipt.title, checked.heading)));
    }

    private record Inspection(String version, byte[] pdf, int pages, String heading) { }

    private static Inspection inspect(Target expected, byte[] pdf, boolean pinned) throws IOException {
        if (pdf == null || pdf.length > PaperPdf.bookByteBudget()) throw new IOException(INVALID);
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException(CANCELLED);
        byte[] snapshot = pdf.clone();
        try {
            return PaperPdf.readBook(snapshot, document -> {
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
            boolean overflow = text.length() >= HEADING_LIMIT - heading.length();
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
