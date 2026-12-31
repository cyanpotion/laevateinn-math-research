package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.paperio.BookTextStripper;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import org.apache.pdfbox.pdmodel.PDPage;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.Color;
import java.awt.Font;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Immutable snapshot of one selected chat attachment. The source path is never retained. */
public final class ChatDocument {
    public enum Kind { PDF, IMAGE, TEXT }

    private static final int COLUMNS = 3, CELL_WIDTH = 360, CELL_HEIGHT = 480;
    static final int CONTACT_SHEET_PAGES = COLUMNS * 3;
    private static final String PNG_HEADER = "\u0089PNG\r\n\u001a\n";
    private static final String PNG_URL = "data:image/png;base64,";

    private static final Pattern PRIVATE_FILE = Pattern.compile(
            "(?i)\\.env(?:\\..*)?|\\.(?:netrc|npmrc|pypirc|git-credentials)|id_(?:rsa|dsa|ecdsa|ed25519)"
            + "|(?:auth|credentials?|secrets?|tokens?|passwords?)(?:\\..*)?|.*\\.(?:key|p12|pfx|jks)");
    // Chat attachments may be published papers with author, affiliation and contact information.
    private static final Pattern CREDENTIAL = Pattern.compile(
            "(?i)-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----|\\bbearer\\s+\\S+|https?://[^\\s/?#@]++@"
            + "|(?<![a-z0-9])(?:sk-|gh[pousr]_|github_pat_|xox[baprs]-)[a-z0-9_-]{8,}"
            + "|\\beyJ[\\w-]++\\.[\\w-]++\\.[\\w-]++"
            + "|(?:api[ _-]?key|private[ _-]?key|client[ _-]?secret|(?:access|refresh|id)[ _-]?token"
            + "|session[ _-]?id|authorization|password|passwd|\\b(?:token|secret|cookie)|密码|口令|密钥|令牌|凭据)"
            + "[\"']?\\s*+(?:=|:(?!=))\\s*+"
            // An empty quoted field in PDF metadata has no value. Still inspect all later fields.
            + "(?!(?:\"\"|'')\\h*+[,;]?\\h*+(?:\\R|\\z))\\S");
    private static final Pattern BINARY = Pattern.compile("[\\p{Cs}\\p{Cc}&&[^\\t\\r\\n\\f]]");

    private final String title;
    private final String digest;
    private final Kind kind;
    private final int page;
    private final String[] text;
    private final byte[] pdf;
    private final String image;

    private ChatDocument(String title, String digest, Kind kind, int page, String[] text, byte[] pdf, String image)
            throws IOException {
        this.title = title;
        this.digest = digest;
        this.kind = kind;
        this.page = page;
        this.text = text;
        this.pdf = pdf;
        this.image = image;
        checkPage(page);
    }

    static String sha256(byte[] source) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IOException();
        }
    }

    /** Read the selected regular file once, checking every path component and the file identity. */
    public static ChatDocument file(Path path) throws IOException {
        return read(() -> {
            String name = label(path.getFileName().toString());
            if (PRIVATE_FILE.matcher(name).matches()) throw new SensitiveContent();
            byte[] bytes = RecoveryFiles.read(path.toAbsolutePath());
            String header = new String(bytes, 0, Math.min(bytes.length, 8), ISO_8859_1);
            if (header.startsWith("%PDF-")) return book(name, bytes, 1);
            if (header.equals(PNG_HEADER) || header.startsWith("\u00ff\u00d8\u00ff")) {
                return picture(name, bytes, sha256(bytes));
            }
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".pdf") || lower.endsWith(".png") || lower.endsWith(".jpg")
                    || lower.endsWith(".jpeg")) throw new IOException();
            return plain(name, UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString(), bytes);
        });
    }

    private static ChatDocument picture(String name, byte[] bytes, String digest) throws IOException {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException();
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                return new ChatDocument(name, digest, Kind.IMAGE, 1, new String[]{""}, null, png(reader.read(0)));
            } finally {
                reader.dispose();
            }
        }
    }

    /** Only the selected snapshot can reach the paper. Images have already been stripped of metadata. */
    byte[] snapshot() throws IOException {
        return read(() -> switch (kind) {
            case PDF -> pdf.clone();
            case TEXT -> text[0].getBytes(UTF_8);
            case IMAGE -> Base64.getDecoder().decode(image.substring(PNG_URL.length()));
        });
    }

    static ChatDocument restore(String title, Kind kind, int page, byte[] bytes, String sourceDigest) throws IOException {
        return read(() -> {
            if (!label(title).equals(title) || kind != Kind.PDF && page != 1) throw new IOException();
            return switch (kind) {
                case PDF -> book(title, bytes.clone(), page);
                case TEXT -> plain(title, UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString(), bytes);
                case IMAGE -> {
                    // The stored PNG has its own checksum. The attachment ID still identifies the selected source.
                    if (!new String(bytes, 0, PNG_HEADER.length(), ISO_8859_1).equals(PNG_HEADER)) throw new IOException();
                    yield picture(title, bytes, sourceDigest);
                }
            };
        });
    }

    /** The selected page and all subsequent page requests are one-based. */
    public static ChatDocument pdf(String title, byte[] data, int page) throws IOException {
        return read(() -> book(label(title), data.clone(), page));
    }

    private static ChatDocument book(String name, byte[] data, int page) throws IOException {
        return PaperPdf.readBook(data, document -> {
            var pages = new String[document.getNumberOfPages()];
            Arrays.fill(pages, ""); // PDFBox skips pages without content streams.
            new BookTextStripper() {
                @Override protected void finishPage(PDPage current, String source) throws IOException {
                    checkCredentials(source);
                    pages[getCurrentPageNo() - 1] = source.isBlank() ? "" : source;
                }
            }.extract(document);
            return new ChatDocument(name, sha256(data), Kind.PDF, page, pages, data, "");
        });
    }

    public static ChatDocument text(String title, String body) throws IOException {
        return read(() -> plain(label(title), body, body.getBytes(UTF_8)));
    }

    /** Freeze clipboard pixels in memory. Do not keep a live clipboard image or create a temporary file. */
    public static ChatDocument screenshot(Image image) throws IOException {
        return read(() -> {
            var loaded = new javax.swing.ImageIcon(image);
            var pixels = new BufferedImage(loaded.getIconWidth(), loaded.getIconHeight(), BufferedImage.TYPE_INT_ARGB);
            var g = pixels.createGraphics();
            try {
                g.setComposite(java.awt.AlphaComposite.Src);
                if (!g.drawImage(image, 0, 0, null)) throw new IOException();
            } finally {
                g.dispose();
            }
            var bytes = new ByteArrayOutputStream();
            writePng(pixels, bytes);
            byte[] data = bytes.toByteArray();
            return new ChatDocument("剪贴板截图.png", sha256(data), Kind.IMAGE, 1, new String[]{""}, null,
                    PNG_URL + Base64.getEncoder().encodeToString(data));
        });
    }

    private static ChatDocument plain(String name, String body, byte[] bytes) throws IOException {
        if (BINARY.matcher(body).find()) throw new IOException();
        checkCredentials(body);
        return new ChatDocument(name, sha256(bytes), Kind.TEXT, 1, new String[]{body}, null, "");
    }

    private static String label(String title) throws IOException {
        String name = title.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceFirst("^[A-Za-z]:", "")
                .replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", " ").strip();
        checkCredentials(name);
        return name.isEmpty() || name.equals(".") || name.equals("..") ? "附件" : name;
    }

    /** Stable, safe indication for the attachment picker, without the source text or path. */
    public static final class SensitiveContent extends IOException {
        private SensitiveContent() { super("附件可能含有密码或密钥，请移除敏感内容后重新选择。"); }
    }

    private static void checkCredentials(String value) throws IOException {
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).replaceAll("\\p{Cf}", "");
        if (CREDENTIAL.matcher(normalized).find()) throw new SensitiveContent();
    }

    public String title() { return title; }
    public String digest() { return digest; }
    public Kind kind() { return kind; }
    public int pages() { return text.length; }
    public int page() { return page; }

    ObjectNode pageIndex(String question) {
        return ChatPageIndex.index(text, page, question);
    }

    public String text(int page) throws IOException {
        checkPage(page);
        return text[page - 1];
    }

    public String image(int page) throws IOException {
        return image(page, 1600);
    }

    /** A scan without a text layer can still be read in detail via an explicit image request. */
    String autoImage(int page) throws IOException {
        return image(page, 1024);
    }

    private String image(int page, int width) throws IOException {
        checkPage(page);
        checkCancelled();
        if (kind != Kind.PDF) return image;
        return read(() -> png(PaperPdf.previewBook(pdf, page - 1, width).image()));
    }

    record ContactSheet(String image, List<Integer> unavailable) {
        @Override public String toString() { return "ContactSheet[redacted]"; }
    }

    /** Keep page positions stable even when an individual scan cannot be decoded. */
    ContactSheet contactSheet(List<Integer> requested, Runnable verify) throws IOException {
        if (kind != Kind.PDF || requested.isEmpty() || requested.size() > CONTACT_SHEET_PAGES) {
            throw new IOException("请按组指定 PDF 页码。");
        }
        var pages = List.copyOf(requested);
        for (int number : pages) checkPage(number);
        var unavailable = new ArrayList<Integer>();
        checkCancelled();
        int columns = Math.min(COLUMNS, pages.size());
        int rows = Math.ceilDiv(pages.size(), columns);
        var sheet = read(() -> new BufferedImage(columns * CELL_WIDTH, rows * CELL_HEIGHT, BufferedImage.TYPE_INT_RGB));
        var g = sheet.createGraphics();
        try {
            g.setColor(new Color(0xe8e8e8));
            g.fillRect(0, 0, sheet.getWidth(), sheet.getHeight());
            g.setColor(Color.BLACK);
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 18));
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            for (int index = 0; index < pages.size(); index++) {
                checkCancelled();
                verify.run();
                int number = pages.get(index);
                int left = index % columns * CELL_WIDTH, top = index / columns * CELL_HEIGHT;
                g.drawString("p. " + number, left + 8, top + 22);
                // Retain only the current page. Preserve cancellation and document-wide failures.
                BufferedImage pixels;
                try {
                    pixels = read(() -> PaperPdf.previewBook(pdf, number - 1, CELL_WIDTH).image());
                } catch (PaperPdf.ImageUnavailable failed) {
                    unavailable.add(number);
                    g.setColor(new Color(0x932525));
                    g.drawString("Page " + number + " unavailable", left + 18, top + CELL_HEIGHT / 2);
                    g.setColor(Color.BLACK);
                    continue;
                }
                double scale = Math.min((CELL_WIDTH - 12.0) / pixels.getWidth(), (CELL_HEIGHT - 36.0) / pixels.getHeight());
                int width = Math.max(1, (int) Math.round(pixels.getWidth() * scale));
                int height = Math.max(1, (int) Math.round(pixels.getHeight() * scale));
                g.drawImage(pixels, left + (CELL_WIDTH - width) / 2, top + 30 + (CELL_HEIGHT - 36 - height) / 2,
                        width, height, null);
            }
        } finally {
            g.dispose();
        }
        verify.run();
        return new ContactSheet(read(() -> png(sheet)), List.copyOf(unavailable));
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消读取附件。");
    }

    private void checkPage(int page) throws IOException {
        if (page < 1 || page > pages()) throw new IOException("附件页码超出范围。");
    }

    // Re-encode decoded pixels only. No source metadata, filenames or PDF streams enter the URL.
    private static String png(BufferedImage pixels) throws IOException {
        var bytes = new ByteArrayOutputStream();
        bytes.writeBytes(PNG_URL.getBytes(ISO_8859_1));
        try (var encoded = Base64.getEncoder().wrap(bytes)) {
            writePng(pixels, encoded);
        }
        return bytes.toString(ISO_8859_1);
    }

    private static void writePng(BufferedImage pixels, OutputStream target) throws IOException {
        checkCancelled();
        try (var output = new MemoryCacheImageOutputStream(target)) {
            if (!ImageIO.write(pixels, "png", output)) throw new IOException();
        }
        checkCancelled();
    }

    @FunctionalInterface private interface Reader<T> { T read() throws IOException; }

    private static <T> T read(Reader<T> operation) throws IOException {
        try {
            return operation.read();
        } catch (IOException | RuntimeException | OutOfMemoryError | StackOverflowError failure) {
            if (failure instanceof InterruptedIOException || Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("已取消读取附件。");
            }
            if (failure instanceof SensitiveContent) throw new SensitiveContent();
            if (failure instanceof PaperPdf.ImageUnavailable page) throw page;
            // Neither the exception nor its cause may expose a path, credential or parser input.
            throw new IOException("无法读取附件。请选择不含凭据的本地 UTF-8 文本、PNG、JPEG 或未加密的 PDF。");
        }
    }
}
