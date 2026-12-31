package com.xenoamess.cyan_potion.laevateinn.paperio;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdfparser.PDFParser;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;

/**
 * Local reading and draft previews. The caller selects an authorized path.
 * Only page content is rendered. File attachments, actions and scripts are never launched.
 */
public final class PaperPdf {
    private static final int MAX_BYTES = 32 * 1024 * 1024;
    private static final int MAX_PREVIEW_HEIGHT = 8192;
    static final int MAX_PREVIEW_PIXELS = 24_000_000;
    /** Page limit for the bounded exchange format. */
    public static final int MAX_PAGES = 300;
    private enum Kind {
        IMPORT, SOURCE, DRAFT, COMPILED, BOOK;

        boolean checkResources() { return this != IMPORT; }
    }

    private PaperPdf() {
    }

    /** A declared page count above the limit. No file names or parser diagnostics enter the message. */
    public static final class PageLimitExceeded extends IOException {
        private static final long serialVersionUID = 1L;

        private PageLimitExceeded(int pages) {
            super("PDF 共 " + pages + " 页，超过单卷 " + MAX_PAGES + " 页上限。");
        }
    }

    /** One page of a validated document could not be rendered. Never return a partial image. */
    public static final class ImageUnavailable extends IOException {
        private static final long serialVersionUID = 1L;

        ImageUnavailable(int pageIndex) {
            super("PDF 第 " + (pageIndex + 1) + " 页未能完整显示。可继续查看其他页。");
        }
    }

    /**
     * A rendered page and the page count from one parsed PDF snapshot.
     * @param image requested page
     * @param pageCount total pages in this snapshot
     */
    public record Preview(BufferedImage image, int pageCount) {
    }

    /**
     * Creates a searchable plain-text draft for English notes, including literal Markdown
     * and formula source. Simple Markdown and TeX section headings provide in-document
     * bookmarks. The embedded fonts cover common math signs and number sets. Accented letter
     * sequences use composed forms where available. Missing or invisible characters
     * use marked Unicode code points, with a legend on the affected pages.
     *
     * @param title nonblank draft title
     * @param text nonblank research notes
     * @return complete PDF bytes for local storage and {@link #previewDraft(byte[], int, int)}
     * @throws IOException if the content is invalid or cannot be typeset in full
     */
    public static byte[] draft(String title, String text) throws IOException {
        if (title == null || text == null || title.isBlank() || text.isBlank()) {
            throw new IOException("Provide a title and research notes for the draft.");
        }
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        try (PDDocument document = new PDDocument()) {
            document.getDocumentInformation().setTitle(title);
            document.getDocumentInformation().setSubject("Research notes (plain-text draft)");
            DraftLayout.write(document, title, text);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            document.save(output);
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            return output.toByteArray();
        } catch (OutOfMemoryError | StackOverflowError unavailable) {
            throw new IOException("草稿结构过深或可用内存不足，无法生成完整预览。");
        }
    }

    /**
     * Returns the exact bytes parsed for import. Rejects encrypted files, malformed
     * page trees, files over 32 MiB and documents outside the range 1–300 pages.
     *
     * @param file authorized PDF path
     * @return original bytes, with no changes to the file
     * @throws IOException if the file cannot be read or fails validation
     */
    public static byte[] readValidated(Path file) throws IOException {
        byte[] bytes = load(file);
        validate(bytes);
        return bytes;
    }

    /**
     * Checks an existing PDF snapshot with the same limits used by {@link #readValidated(Path)}.
     * @param bytes PDF contents, kept unchanged during this call
     * @throws IOException if the document fails validation
     */
    public static void validate(byte[] bytes) throws IOException {
        read(bytes, Kind.IMPORT, PDDocument::getNumberOfPages);
    }

    /** Keep room for parsing and rendering alongside the exact local book snapshot. */
    public static int bookByteBudget() {
        var vm = Runtime.getRuntime();
        long available = vm.maxMemory() - vm.totalMemory() + vm.freeMemory();
        return (int) Math.min(Integer.MAX_VALUE - 8L, available / 2);
    }

    /** Read a user-selected regular file for the local bookshelf, preserving the exact validated bytes. */
    public static byte[] readBook(Path file) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        byte[] bytes = RecoveryFiles.read(file.toAbsolutePath(), bookByteBudget());
        readBook(bytes, PDDocument::getNumberOfPages);
        return bytes;
    }

    /** Open an untrusted local book for one operation. All page counts and crops must agree before use. */
    public static <T> T readBook(byte[] bytes, Reader<T> reader) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        try {
            return read(bytes, Kind.BOOK, reader);
        } catch (OutOfMemoryError | StackOverflowError unavailable) {
            throw new IOException("书架 PDF 结构过深或可用内存不足，无法完整读取。");
        }
    }

    /**
     * Read a local or downloaded reference under the external file size and strict PDF checks.
     * The validated document stays open only for this call. The reader must respect the registered
     * page ranges and must not retain or close the document.
     * @param bytes reference snapshot, up to 32 MiB
     * @param reader operation on the validated document
     * @param <T> result type
     * @return the reader's result
     * @throws IOException if validation fails, the read is cancelled or resources are insufficient
     */
    public static <T> T readSource(byte[] bytes, Reader<T> reader) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        try {
            return read(bytes, Kind.SOURCE, reader);
        } catch (OutOfMemoryError unavailable) {
            throw new IOException("本机可用内存不足，未完成原件核对。", unavailable);
        }
    }

    /**
     * Check the local article compiler's output, including every branch of the page tree.
     * Use {@link #readBook(byte[], Reader)} for library imports and {@link #readSource(byte[], Reader)}
     * for local or downloaded references.
     * @param bytes a fresh build or a snapshot matched to its registered source and build receipt
     * @return the number of validated pages
     * @throws IOException if the document fails validation
     */
    public static int validateCompiled(byte[] bytes) throws IOException {
        return readManuscript(bytes, Kind.COMPILED, PDDocument::getNumberOfPages);
    }

    private static <T> T readManuscript(byte[] bytes, Kind kind, Reader<T> reader) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        try {
            return read(bytes, kind, reader);
        } catch (OutOfMemoryError | StackOverflowError unavailable) {
            throw new IOException("稿件 PDF 结构过深或可用内存不足，无法完整读取。");
        }
    }

    /**
     * Counts the pages in a local PDF.
     *
     * @param file authorized PDF path
     * @return validated page count
     * @throws IOException if the file cannot be read or fails validation
     */
    public static int pageCount(Path file) throws IOException {
        return read(load(file), Kind.IMPORT, PDDocument::getNumberOfPages);
    }

    /**
     * Renders the zero-based page at a requested width of 1–4096 pixels, respecting
     * page rotation and clipping. Oversized pages are scaled down before allocation.
     *
     * @param file authorized PDF path
     * @param pageIndex zero-based page index
     * @param width preview width in pixels
     * @return the selected page with a white background
     * @throws IOException if the PDF is invalid or the requested preview cannot be rendered
     */
    public static BufferedImage render(Path file, int pageIndex, int width) throws IOException {
        return preview(load(file), pageIndex, width).image();
    }

    /**
     * Validates and renders one snapshot with a single parse. No filesystem lookup is needed.
     * @param bytes PDF contents, kept unchanged during this call
     * @param pageIndex zero-based page index
     * @param width preview width in pixels, from 1 to 4096
     * @return page image and total number of pages in the supplied PDF
     * @throws IOException if the PDF is invalid or the requested preview cannot be rendered
     */
    public static Preview preview(byte[] bytes, int pageIndex, int width) throws IOException {
        return preview(bytes, pageIndex, width, Kind.IMPORT);
    }

    /** Render one page of an imported book with the same image safeguards as a small preview. */
    public static Preview previewBook(byte[] bytes, int pageIndex, int width) throws IOException {
        return preview(bytes, pageIndex, width, Kind.BOOK);
    }

    /** Render one page of a local note with full page-tree checks and bounded raster dimensions. */
    public static Preview previewDraft(byte[] bytes, int pageIndex, int width) throws IOException {
        return preview(bytes, pageIndex, width, Kind.DRAFT);
    }

    /**
     * Preview one page of a local build under the same raster limits as an imported file.
     * @param bytes compiler output with the provenance required by {@link #validateCompiled(byte[])}
     * @param pageIndex zero-based page index
     * @param width preview width in pixels, from 1 to 4096
     * @return the selected image and full verified page count
     * @throws IOException if the snapshot is invalid or the image cannot be rendered
     */
    public static Preview previewCompiled(byte[] bytes, int pageIndex, int width) throws IOException {
        return preview(bytes, pageIndex, width, Kind.COMPILED);
    }

    private static Preview preview(byte[] bytes, int pageIndex, int width, Kind kind) throws IOException {
        checkPreview(width);
        Reader<Preview> render = document -> renderPage(document, pageIndex, width);
        return switch (kind) {
            case BOOK -> readBook(bytes, render);
            case DRAFT, COMPILED -> readManuscript(bytes, kind, render);
            default -> read(bytes, kind, render);
        };
    }

    private static void checkPreview(int width) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        if (width < 1 || width > 4096) {
            throw new IOException("PDF preview width must be between 1 and 4096 pixels.");
        }
    }

    /** Render one zero-based, authorized page inside a validated book or reference reader. */
    public static Preview previewPage(PDDocument document, int pageIndex, int width) throws IOException {
        checkPreview(width);
        return renderPage(document, pageIndex, width);
    }

    private static Preview renderPage(PDDocument document, int pageIndex, int width) throws IOException {
        int count = document.getNumberOfPages();
        if (pageIndex < 0 || pageIndex >= count) {
            throw new IOException("Page outside the document.");
        }
        try {
            float scale = previewScale(document.getPage(pageIndex), width);
            var renderer = new PreviewRenderer(document, pageIndex);
            var image = renderer.renderImage(pageIndex, scale);
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            return new Preview(image, count);
        } catch (InterruptedIOException stopped) {
            throw stopped;
        } catch (IOException | RuntimeException failed) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            throw new ImageUnavailable(pageIndex);
        }
    }

    private static float previewScale(PDPage page, int width) throws IOException {
        PDRectangle crop = page.getCropBox();
        boolean sideways = page.getRotation() % 180 != 0;
        float w = sideways ? crop.getHeight() : crop.getWidth();
        float h = sideways ? crop.getWidth() : crop.getHeight();
        // PDFRenderer multiplies floats, floors each side and uses at least one pixel.
        // Preserve the requested width when possible, even after a rounded division.
        double byArea = Math.sqrt(MAX_PREVIEW_PIXELS / ((double) w * h));
        float scale = (float) Math.min(Math.nextUp(width / w), Math.min(MAX_PREVIEW_HEIGHT / (double) h, byArea));
        if (!Float.isFinite(scale) || scale <= 0) throw new IOException("Invalid PDF preview scale.");
        while (Math.max(1, (int) (w * scale)) * (long) Math.max(1, (int) (h * scale)) > MAX_PREVIEW_PIXELS
                || (int) (h * scale) > MAX_PREVIEW_HEIGHT) {
            scale = Math.nextDown(scale);
        }
        return scale;
    }

    private static byte[] load(Path file) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.size() < 8 || attributes.size() > MAX_BYTES) {
            throw new IOException("Choose a local PDF file of at most 32 MiB.");
        }
        byte[] bytes = new byte[(int) attributes.size()];
        try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            if (input.readNBytes(bytes, 0, bytes.length) != bytes.length || input.read() != -1) {
                throw new IOException("File changed while reading. Please reload.");
            }
        }
        return bytes;
    }

    private static <T> T read(byte[] bytes, Kind kind, Reader<T> reader) throws IOException {
        if (bytes == null || bytes.length < 8) throw new IOException("Missing PDF header.");
        if ((kind == Kind.IMPORT || kind == Kind.SOURCE) && bytes.length > MAX_BYTES) {
            throw new IOException("Expected a PDF of at most 32 MiB.");
        }
        if (!new String(bytes, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-")) {
            throw new IOException("Missing PDF header.");
        }
        try (RandomAccessReadBuffer source = new RandomAccessReadBuffer(bytes);
             PDDocument document = new PDFParser(source).parse(false)) {
            if (document.isEncrypted()) {
                throw new IOException("Encrypted PDF files are unsupported.");
            }
            int count = document.getNumberOfPages();
            if (count < 1) throw new IOException("Invalid PDF page count.");
            if (kind == Kind.IMPORT && count > MAX_PAGES) {
                // A malformed 64-bit Count can wrap to a plausible page count in PDFBox.
                var declared = document.getPages().getCOSObject().getDictionaryObject(COSName.COUNT);
                if (declared instanceof COSInteger pages && pages.longValue() == count) {
                    throw new PageLimitExceeded(count);
                }
                throw new IOException("PDF must contain 1 to " + MAX_PAGES + " pages.");
            }
            checkPageCounts(document.getPages().getCOSObject(), count, kind);
            int actual = 0;
            for (PDPage page : document.getPages()) {
                if (kind.checkResources() && Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                PDRectangle crop = page.getCropBox();
                actual++;
                if (actual > count || crop.getWidth() <= 0 || crop.getHeight() <= 0
                        || !Float.isFinite(crop.getWidth()) || !Float.isFinite(crop.getHeight())) {
                    throw new IOException("Invalid PDF page.");
                }
            }
            if (actual != count) {
                throw new IOException("Inconsistent PDF page count.");
            }
            return reader.apply(document);
        } catch (InvalidPasswordException e) {
            throw new IOException("Encrypted PDF files are unsupported.", e);
        } catch (RuntimeException e) {
            throw new IOException("Unable to read this PDF.", e);
        }
    }

    static long availableHeap() {
        var vm = Runtime.getRuntime();
        return vm.maxMemory() - vm.totalMemory() + vm.freeMemory();
    }

    // PDFBox iterates all leaves for text extraction, but uses each subtree's Count to locate a preview.
    // Check every branch even when the root count agrees with the number of leaves.
    private static void checkPageCounts(COSDictionary root, int pages, Kind kind) throws IOException {
        // A compact file can expand into many dictionaries. Budget both branches and leaves
        // against currently available heap, before resolving or indexing untrusted page numbers.
        long nodes = kind.checkResources() ? availableHeap() / 1024 : Long.MAX_VALUE;
        if (pages > nodes) throw new IOException("可用内存不足以核对原件页树。");
        var pending = new ArrayDeque<COSDictionary>();
        var seen = Collections.newSetFromMap(new IdentityHashMap<COSDictionary, Boolean>());
        pending.add(root);
        seen.add(root);
        while (!pending.isEmpty()) {
            var branch = pending.removeLast();
            var kids = branch.getCOSArray(COSName.KIDS);
            if (kids == null) throw new IOException("Invalid PDF page tree.");
            int remaining = checkedCount(branch, pages);
            for (int i = 0; i < kids.size(); i++) {
                if (kind.checkResources() && Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                if (seen.size() >= nodes) throw new IOException("可用内存不足以核对原件页树。");
                if (!(kids.getObject(i) instanceof COSDictionary child) || !seen.add(child)) {
                    throw new IOException("Invalid PDF page tree.");
                }
                if (child.containsKey(COSName.KIDS) || COSName.PAGES.equals(child.getCOSName(COSName.TYPE))) {
                    remaining -= checkedCount(child, pages);
                    pending.add(child);
                } else {
                    remaining--;
                }
                if (remaining < 0) throw new IOException("Inconsistent PDF page count.");
            }
            if (remaining != 0) throw new IOException("Inconsistent PDF page count.");
        }
    }

    private static int checkedCount(COSDictionary branch, int pages) throws IOException {
        if (!(branch.getDictionaryObject(COSName.COUNT) instanceof COSInteger count)
                || count.longValue() < 0 || count.longValue() > pages) {
            throw new IOException("Invalid PDF page count.");
        }
        return count.intValue();
    }

    /** An operation on a strictly validated PDF, scoped to the duration of the call.
     * @param <T> result type
     */
    @FunctionalInterface
    public interface Reader<T> {
        /**
         * @param document validated, open PDF
         * @return the value extracted from this snapshot
         * @throws IOException if the selected operation cannot complete
         */
        T apply(PDDocument document) throws IOException;
    }
}
