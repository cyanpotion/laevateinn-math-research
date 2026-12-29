package com.xenoamess.cyan_potion.laevateinn.provider;

import com.xenoamess.cyan_potion.laevateinn.paperio.BookTextStripper;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import org.apache.pdfbox.pdmodel.PDPage;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Immutable snapshot of one selected chat attachment. The source path is never retained. */
public final class ChatDocument {
    public enum Kind { PDF, IMAGE, TEXT }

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

    private ChatDocument(String title, byte[] source, Kind kind, int page, String[] text, String image)
            throws IOException {
        this.title = title;
        this.kind = kind;
        this.page = page;
        this.text = text;
        this.pdf = kind == Kind.PDF ? source : null;
        this.image = image;
        checkPage(page);
        try {
            digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source));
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
            if (header.equals("\u0089PNG\r\n\u001a\n") || header.startsWith("\u00ff\u00d8\u00ff")) {
                try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                    var readers = ImageIO.getImageReaders(input);
                    if (!readers.hasNext()) throw new IOException();
                    var reader = readers.next();
                    try {
                        reader.setInput(input, true, true);
                        return new ChatDocument(name, bytes, Kind.IMAGE, 1, new String[]{""}, png(reader.read(0)));
                    } finally {
                        reader.dispose();
                    }
                }
            }
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".pdf") || lower.endsWith(".png") || lower.endsWith(".jpg")
                    || lower.endsWith(".jpeg")) throw new IOException();
            return plain(name, UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString(), bytes);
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
            return new ChatDocument(name, data, Kind.PDF, page, pages, "");
        });
    }

    public static ChatDocument text(String title, String body) throws IOException {
        return read(() -> plain(label(title), body, body.getBytes(UTF_8)));
    }

    private static ChatDocument plain(String name, String body, byte[] bytes) throws IOException {
        if (BINARY.matcher(body).find()) throw new IOException();
        checkCredentials(body);
        return new ChatDocument(name, bytes, Kind.TEXT, 1, new String[]{body}, "");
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

    public String text(int page) throws IOException {
        checkPage(page);
        return text[page - 1];
    }

    public String image(int page) throws IOException {
        checkPage(page);
        if (kind != Kind.PDF) return image;
        return read(() -> png(PaperPdf.previewBook(pdf, page - 1, 1600).image()));
    }

    private void checkPage(int page) throws IOException {
        if (page < 1 || page > pages()) throw new IOException("附件页码超出范围。");
    }

    // Re-encode decoded pixels only. No source metadata, filenames or PDF streams enter the URL.
    private static String png(BufferedImage pixels) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var output = new MemoryCacheImageOutputStream(bytes)) {
            if (!ImageIO.write(pixels, "png", output)) throw new IOException();
        }
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes.toByteArray());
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
            // Neither the exception nor its cause may expose a path, credential or parser input.
            throw new IOException("无法读取附件。请选择不含凭据的本地 UTF-8 文本、PNG、JPEG 或未加密的 PDF。");
        }
    }
}
