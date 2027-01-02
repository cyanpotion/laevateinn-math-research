package com.xenoamess.cyan_potion.laevateinn.reading;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

/**
 * Local, zero-based reader for one selected edition. No file is extracted, executed or sent to a
 * provider. Page numbers are independent of the zoom level. Closing releases the in-memory book.
 */
public final class BookReader implements AutoCloseable {
    private static final Set<String> FORMATS = Set.of("pdf", "epub", "cbz", "txt", "md");

    @FunctionalInterface
    interface Renderer {
        BufferedImage render(int index, int width) throws IOException;
    }

    private final int pages;
    private volatile Renderer renderer;

    BookReader(int pages, Renderer renderer) {
        this.pages = pages;
        this.renderer = renderer;
    }

    /** Extension check only. Open the actual file before accepting a download. */
    public static boolean supports(String fileName) {
        return FORMATS.contains(extension(fileName));
    }

    static String extension(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static BookReader open(Path file) throws IOException {
        return open(file, file.getFileName().toString());
    }

    /** The display name selects a codec for a staged file. Only the caller-approved path is opened. */
    public static BookReader open(Path file, String fileName) throws IOException {
        checkInterrupted();
        Path path = file.toAbsolutePath();
        try {
            return switch (extension(fileName)) {
                case "pdf" -> {
                    byte[] bytes = RecoveryFiles.read(path, PaperPdf.bookByteBudget());
                    int count = PaperPdf.readBook(bytes, document -> document.getNumberOfPages());
                    yield new BookReader(count, (page, width) -> PaperPdf.previewBook(bytes, page, width).image());
                }
                case "cbz", "epub" -> BookArchive.open(path, extension(fileName).equals("epub"));
                case "txt", "md" -> {
                    byte[] bytes = RecoveryFiles.read(path, TextBook.byteBudget());
                    String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                    if (text.indexOf('\0') >= 0) throw new IOException("Invalid text.");
                    yield TextBook.layout(text.startsWith("\uFEFF") ? text.substring(1) : text);
                }
                default -> throw new IOException("Unsupported book format.");
            };
        } catch (RuntimeException | StackOverflowError | OutOfMemoryError error) {
            throw new IOException("Cannot open this book.");
        }
    }

    public int pageCount() {
        return pages;
    }

    /** Render one page, reducing dimensions if necessary to stay within the preview pixel budget. */
    public BufferedImage render(int page, int width) throws IOException {
        checkInterrupted();
        Renderer current = renderer;
        if (current == null || page < 0 || page >= pages || width < 1 || width > 4096) {
            throw new IOException("Invalid book preview.");
        }
        try {
            BufferedImage image = current.render(page, width);
            checkInterrupted();
            return image;
        } catch (RuntimeException | StackOverflowError | OutOfMemoryError error) {
            throw new IOException("Cannot display this book page.");
        }
    }

    static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    @Override
    public void close() {
        renderer = null;
    }
}
