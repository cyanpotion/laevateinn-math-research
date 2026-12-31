package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.pdfbox.util.Matrix;
import org.apache.pdfbox.util.Vector;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.StringWriter;
import java.text.BreakIterator;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.RandomAccess;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** Local text-layer preview of one PDF snapshot. Review the exact passages before authorizing any disclosure. */
public final class ReadingPassages {
    private static final int PART_LIMIT = 1_600;
    // Discarded glyphs still cost CPU, even though they never become readable text.
    private static final int HIDDEN_PER_PAGE = 50_000;
    private static final int HIDDEN_TOTAL = 1_100_000;
    private static final int OPERATORS_PER_PAGE = 2_000_000;
    private final List<List<Passage>> pages;
    private final List<Passage> passages;
    private final List<Integer> unreadablePages;
    private final List<Integer> ocrUnavailablePages;
    private final long characters;

    /** Both the PDF page and the part within that page start at one. */
    public record Passage(int page, int part, String text, ScanRegion scan) {
        public Passage(int page, int part, String text) { this(page, part, text, null); }

        @Override public String toString() {
            return "Passage[page=" + page + ", part=" + part + "]";
        }
    }

    // Keep checked text once per page. Only materialize the requested part and reuse it while painting.
    private record Slice(int page, int part, String source, int start, int end, ScanRegion scan) {
        @Override public String toString() { return "Slice[page=" + page + ", part=" + part + "]"; }
    }

    private static final class Parts extends AbstractList<Passage> implements RandomAccess {
        private final List<Slice> slices;
        private volatile Passage recent;

        Parts(List<Slice> slices) { this.slices = List.copyOf(slices); }
        @Override public int size() { return slices.size(); }
        @Override public Passage get(int index) {
            Slice slice = slices.get(index);
            Passage last = recent;
            if (last != null && last.page == slice.page && last.part == slice.part) return last;
            return recent = new Passage(slice.page, slice.part, slice.source.substring(slice.start, slice.end), slice.scan);
        }
    }

    private ReadingPassages(List<Slice> slices, int[] sizes, List<Integer> ocrUnavailablePages) {
        passages = Collections.unmodifiableList(new Parts(slices));
        var byPage = new ArrayList<List<Passage>>(sizes.length);
        int offset = 0;
        for (int size : sizes) {
            byPage.add(passages.subList(offset, offset + size));
            offset += size;
        }
        pages = List.copyOf(byPage);
        unreadablePages = IntStream.rangeClosed(1, pages.size()).filter(i -> page(i).isEmpty()).boxed().toList();
        this.ocrUnavailablePages = List.copyOf(ocrUnavailablePages);
        characters = slices.stream().mapToLong(s -> s.end - s.start).sum();
    }

    public int pageCount() { return pages.size(); }
    public List<Passage> passages() { return passages; }
    public List<Passage> page(int oneBasedPage) { return pages.get(oneBasedPage - 1); }
    public List<Integer> unreadablePages() { return unreadablePages; }
    /** Subset of unreadable pages where local OCR was requested but unavailable. */
    public List<Integer> ocrUnavailablePages() { return ocrUnavailablePages; }
    public long characters() { return characters; }

    /** Strict text layer only. In particular, anonymous submission checks must never rely on OCR. */
    public static ReadingPassages extract(byte[] pdf) throws IOException {
        return extract(pdf, null);
    }

    /** Local reading aid. A non-null scan position marks unverified OCR text for comparison with the PDF. */
    public static ReadingPassages companion(byte[] pdf) throws IOException {
        return extract(pdf, new LocalPageOcr());
    }

    static ReadingPassages extract(byte[] pdf, LocalPageOcr ocr) throws IOException {
        try (ocr) {
            checkCancelled();
            return PaperPdf.readBook(pdf, document -> {
                checkCancelled();
                var reader = new Pages(document, ocr);
                reader.writeText(document, reader.text);
                checkCancelled();
                return new ReadingPassages(reader.slices, reader.sizes, reader.ocrUnavailablePages);
            });
        } catch (IOException malformed) {
            checkCancelled();
            if (malformed.getCause() instanceof Limit) {
                throw new IOException("内存不足或 PDF 排版过于复杂，无法生成完整伴读预览。");
            }
            throw new IOException("无法读取伴读文字层，请核对 PDF 是否完整、未加密且可用内存充足。");
        }
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消伴读预览。");
    }

    // Prefer paragraph, line and word boundaries. Keep math symbols and grapheme clusters intact.
    static List<Passage> split(int page, String text) {
        var slices = new ArrayList<Slice>();
        index(page, text, slices, List.of());
        return Collections.unmodifiableList(new Parts(slices));
    }

    private static void index(int page, String text, List<Slice> slices, List<LocalPageOcr.Line> scan) {
        var clusters = BreakIterator.getCharacterInstance(Locale.ROOT);
        clusters.setText(text);
        int part = 0;
        for (int start = 0; start < text.length();) {
            if (Thread.currentThread().isInterrupted()) throw new Limit();
            int end = text.length();
            if (end - start > PART_LIMIT) {
                end = clusters.preceding(preferredCut(text, start) + 1);
                if (end <= start) throw new Limit();
            }
            int left = start, right = end;
            while (left < right && Character.isWhitespace(text.charAt(left))) left++;
            while (right > left && Character.isWhitespace(text.charAt(right - 1))) right--;
            if (left < right) slices.add(new Slice(page, ++part, text, left, right, LocalPageOcr.region(scan, left, right)));
            start = end;
        }
    }

    // Avoid scanning the entire preceding page for each part of an unbroken formula.
    private static int preferredCut(String text, int start) {
        int stop = start + PART_LIMIT;
        int line = -1, word = -1;
        for (int i = stop; i >= start + PART_LIMIT / 2; i--) {
            if (text.charAt(i) == '\n') {
                if (i + 1 < text.length() && text.charAt(i + 1) == '\n') return i;
                if (line < 0) line = i;
            } else if (word < 0 && text.charAt(i) == ' ') word = i;
        }
        if (line >= 0) return line;
        return word >= 0 ? word : stop;
    }

    // Glyph callbacks cannot throw checked exceptions. Never return a truncated preview.
    private static final class Limit extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private static final class Pages extends PDFTextStripper {
        private final List<Slice> slices = new ArrayList<>();
        private final List<Integer> ocrUnavailablePages = new ArrayList<>();
        private final PDDocument snapshot;
        private final LocalPageOcr ocr;
        private final int[] sizes;
        private final StringWriter text = new StringWriter();
        private int hidden, hiddenTotal, operators;
        private long available;
        private PDRectangle crop;
        private boolean missing, mapped;

        Pages(PDDocument snapshot, LocalPageOcr ocr) {
            this.snapshot = snapshot;
            this.ocr = ocr;
            // PDFBox skips pages without a content stream, including leading and trailing blanks.
            sizes = new int[snapshot.getNumberOfPages()];
            setShouldSeparateByBeads(false);
            setLineSeparator("\n");
            setParagraphEnd("\n");
            setPageEnd("");
        }

        @Override protected void startPage(PDPage page) throws IOException {
            super.startPage(page);
            crop = page.getCropBox();
            // A long book can use a separate drawing operator for every visible glyph.
            operators = 0;
            // PDFBox holds positions for the current page. Earlier pages retain just text and offsets.
            var vm = Runtime.getRuntime();
            available = vm.maxMemory() - vm.totalMemory() + vm.freeMemory();
            // Use writing-direction coordinates for sideways pages so each glyph does not start a new line.
            setSortByPosition(page.getRotation() % 180 != 0);
        }

        @Override protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
            checkCancelled();
            if (++operators > OPERATORS_PER_PAGE) throw new Limit();
            super.processOperator(operator, operands);
        }

        @Override public void beginMarkedContentSequence(COSName tag, COSDictionary properties) {
            // ActualText can replace a single glyph with arbitrary hidden text after the size check.
            super.beginMarkedContentSequence(tag, null);
        }

        @Override protected void showGlyph(Matrix matrix, PDFont font, int code, Vector displacement) throws IOException {
            if (Thread.currentThread().isInterrupted()) throw new Limit();
            var state = getGraphicsState();
            var mode = state.getTextState().getRenderingMode();
            boolean visible = mode.isFill() && state.getNonStrokeAlphaConstant() > 0
                    || mode.isStroke() && state.getAlphaConstant() > 0;
            if (!visible || !crop.contains(matrix.getTranslateX(), matrix.getTranslateY())) {
                if (++hidden > HIDDEN_PER_PAGE || ++hiddenTotal > HIDDEN_TOTAL) throw new Limit();
                return;
            }
            // Reserve for the position and PDFBox's per-page layout and duplicate detection.
            if ((available -= 512) < 0) throw new Limit();
            // PDFBox can skip processTextPosition entirely for an unmapped glyph.
            mapped = false;
            super.showGlyph(matrix, font, code, displacement);
            if (!mapped) missing = true;
        }

        @Override protected void processTextPosition(TextPosition position) {
            String glyph = position.getUnicode();
            if (glyph == null || glyph.isEmpty()) return;
            mapped = true;
            // A mapped glyph can expand into many UTF-16 units in the writer and grapheme index.
            if ((available -= 16L * glyph.length()) < 0) throw new Limit();
            super.processTextPosition(position);
        }

        @Override protected void endPage(PDPage page) throws IOException {
            super.endPage(page);
            checkCancelled();
            String value = text.toString().strip();
            text.getBuffer().setLength(0);
            text.getBuffer().trimToSize();
            int number = getCurrentPageNo();
            int first = slices.size();
            if (!missing && !value.matches("(?U)\\s*(?:\\d{1,3}\\s*)?")
                    && value.codePoints().noneMatch(Pages::unreliable)) {
                index(number, value, slices, List.of());
            } else if (ocr != null && page.hasContents()) {
                var lines = ocr.recognize(snapshot, number);
                if (ocr.unavailable()) ocrUnavailablePages.add(number);
                String recognized = lines.stream().map(LocalPageOcr.Line::text).collect(Collectors.joining("\n"));
                if (SourcePages.hasContent(SourcePages.normalize(recognized))
                        && recognized.codePoints().noneMatch(Pages::unreliable))
                    index(number, recognized, slices, lines);
            }
            sizes[number - 1] = slices.size() - first;
            hidden = 0;
            missing = false;
        }

        private static boolean unreliable(int cp) {
            return cp == 0xfffd || Character.getType(cp) == Character.SURROGATE
                    || Character.getType(cp) == Character.FORMAT || Character.isISOControl(cp) && cp != '\n';
        }
    }
}
