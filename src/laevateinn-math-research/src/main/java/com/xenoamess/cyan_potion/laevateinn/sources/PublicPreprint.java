package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.Loader;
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
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** One anonymous, on-demand lookup of an identified arXiv original. No registration or citation verdict. */
public final class PublicPreprint {
    private static final int PDF_LIMIT = 32 << 20;
    private static final Duration TIMEOUT = Duration.ofSeconds(45);
    private static final String UNAVAILABLE = "未能取得可核对的 arXiv 原件。";
    private static final String INVALID = "无法确认 arXiv 原文及其确切版本。";
    private static final String CANCELLED = "已取消获取公开原文。";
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
        URI uri() { return URI.create("https://arxiv.org/pdf/" + id + suffix); }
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
    public static boolean supports(String origin) { return target(origin).isPresent(); }

    /** Aliases and different revisions of one paper share an identity for local removal decisions. */
    static Optional<String> identity(String origin) {
        if (origin == null || origin.length() > 180) return Optional.empty();
        // Older manual registrations can veto a download without authorizing any additional routes.
        String local = origin.replaceFirst("(?i)^https://www\\.arxiv\\.org/", "https://arxiv.org/")
                .replaceFirst("(?i)^https://dx\\.doi\\.org/", "https://doi.org/");
        return target(local).or(() -> target("arXiv:" + local)).map(Target::id);
    }

    private final String version;
    private final byte[] pdf;
    private final int pages;

    private PublicPreprint(String version, byte[] pdf, int pages) {
        this.version = version;
        this.pdf = pdf;
        this.pages = pages;
    }

    /** Full identifier including the actual version, even for a DOI or unversioned citation. */
    public String version() { return version; }
    public int pages() { return pages; }
    public byte[] pdf() { return pdf.clone(); }
    @Override public String toString() { return "PublicPreprint[local PDF]"; }

    // arxiv.org/robots.txt asks general clients to space requests by 15 seconds across workers.
    private static final ReentrantLock ACCESS = new ReentrantLock();
    private static long nextAccess = System.nanoTime();

    /** Only the identifier enters the fixed PDF URL. A null proxy selects a direct connection. */
    public static Optional<PublicPreprint> fetch(String origin, ProxySelector proxy, BooleanSupplier active)
            throws IOException, InterruptedException {
        if (!supports(origin)) return Optional.empty();
        check(active);
        while (!ACCESS.tryLock(200, TimeUnit.MILLISECONDS)) check(active);
        try {
            long wait;
            while ((wait = nextAccess - System.nanoTime()) > 0) {
                check(active);
                TimeUnit.NANOSECONDS.sleep(Math.min(wait, TimeUnit.MILLISECONDS.toNanos(200)));
            }
            check(active);
            var tls = SSLContext.getInstance("TLS");
            tls.init(new KeyManager[0], null, null);
            var client = HttpClient.newBuilder().sslContext(tls).connectTimeout(Duration.ofSeconds(8))
                    .proxy(proxy == null ? HttpClient.Builder.NO_PROXY : proxy)
                    .followRedirects(HttpClient.Redirect.NEVER).build();
            try {
                nextAccess = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                return fetch(origin, active, client::sendAsync, TIMEOUT);
            } finally {
                client.shutdownNow();
            }
        } catch (GeneralSecurityException | RuntimeException failure) {
            throw new IOException(UNAVAILABLE);
        } finally {
            ACCESS.unlock();
        }
    }

    @FunctionalInterface
    interface Sender {
        CompletableFuture<HttpResponse<byte[]>> send(HttpRequest request, HttpResponse.BodyHandler<byte[]> handler);
    }

    private static void check(BooleanSupplier active) throws InterruptedException {
        if (Thread.currentThread().isInterrupted() || !active.getAsBoolean()) throw new InterruptedException(CANCELLED);
    }

    static Optional<PublicPreprint> fetch(String origin, BooleanSupplier active, Sender sender, Duration timeout)
            throws IOException, InterruptedException {
        var target = target(origin);
        if (target.isEmpty()) return Optional.empty();
        var uri = target.get().uri();
        var request = HttpRequest.newBuilder(uri).timeout(timeout).header("Accept", "application/pdf")
                .header("User-Agent", "Laevateinn/1.0 (arXiv citation lookup)").GET().build();
        var limited = HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), PDF_LIMIT);
        check(active);
        HttpResponse<byte[]> response;
        try {
            var future = sender.send(request, info -> {
                if (!accept(info.statusCode(), info.headers())) throw new IllegalArgumentException();
                return limited.apply(info);
            });
            try {
                long deadline = System.nanoTime() + timeout.toNanos();
                while (true) {
                    check(active);
                    long left = deadline - System.nanoTime();
                    if (left <= 0) throw new IOException(UNAVAILABLE);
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
            if (!uri.equals(response.uri()) || response.previousResponse().isPresent()
                    || !accept(response.statusCode(), response.headers())
                    || response.headers().firstValueAsLong("Content-Length").orElse(response.body().length)
                    != response.body().length) throw new IOException(UNAVAILABLE);
        } catch (ExecutionException | RuntimeException failure) {
            check(active);
            throw new IOException(UNAVAILABLE);
        }
        try {
            return Optional.of(verify(origin, response.body()));
        } finally {
            check(active);
        }
    }

    private static boolean accept(int status, HttpHeaders headers) {
        var types = headers.allValues("Content-Type");
        var sizes = headers.allValues("Content-Length");
        return status == 200 && types.size() == 1 && "application/pdf".equalsIgnoreCase(types.getFirst())
                && headers.allValues("Content-Encoding").isEmpty() && headers.allValues("Content-Range").isEmpty()
                && headers.allValues("Location").isEmpty() && (sizes.isEmpty() || sizes.size() == 1
                && sizes.getFirst().matches("[1-9][0-9]{0,7}") && Integer.parseInt(sizes.getFirst()) <= PDF_LIMIT);
    }

    /** Recheck the same immutable bytes on cache read. A response filename cannot establish version identity. */
    public static PublicPreprint verify(String origin, byte[] pdf) throws IOException {
        var expected = target(origin).orElseThrow(() -> new IOException(INVALID));
        if (pdf == null || pdf.length > PDF_LIMIT) throw new IOException(INVALID);
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException(CANCELLED);
        byte[] snapshot = pdf.clone();
        try {
            PaperPdf.validate(snapshot);
            try (var document = Loader.loadPDF(snapshot)) {
                var reader = new Stamp();
                reader.getText(document);
                var stamp = Stamp.FORMAT.matcher(reader.margin.toString().strip());
                if (!reader.body || !stamp.matches() || !expected.id.equals(stamp.group(1))
                        || !expected.suffix.isEmpty() && !expected.suffix.equals(stamp.group(2))) throw new IOException();
                return new PublicPreprint(expected.id + stamp.group(2), snapshot, document.getNumberOfPages());
            }
        } catch (IOException | RuntimeException invalid) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException(CANCELLED);
            // Do not propagate parser diagnostics, body text or transport details into a request or report.
            throw new IOException(INVALID);
        }
    }

    /** Inspect the vertical first-page stamp only. Horizontal citations in the paper are not its identity. */
    private static final class Stamp extends PDFTextStripper {
        static final Pattern FORMAT = Pattern.compile("arXiv:([a-z0-9./-]+)(v[1-9][0-9]{0,8})"
                + "(?:\\h*\\[[A-Za-z.-]+]\\h*|\\h+)(?:0?[1-9]|[12][0-9]|3[01])\\h*(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)"
                + "\\h*(?:19|20)[0-9]{2}");
        final StringBuilder margin = new StringBuilder();
        private PDRectangle crop;
        private int operators;
        boolean body;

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
            if (!crop.contains(matrix.getTranslateX(), matrix.getTranslateY())) return;
            var state = getGraphicsState();
            var mode = state.getTextState().getRenderingMode();
            if (mode.isFill() && state.getNonStrokeAlphaConstant() > 0
                    || mode.isStroke() && state.getAlphaConstant() > 0) super.showGlyph(matrix, font, code, displacement);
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
            } else if (!body && text.codePoints().anyMatch(Character::isLetter)) body = true;
            // Retain no body glyphs and no page text.
        }
    }
}
