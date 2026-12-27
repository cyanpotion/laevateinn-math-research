package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdfparser.PDFParser;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;

/** Local text-layer preview of one PDF snapshot. Review the exact passages before authorizing any disclosure. */
public final class ReadingPassages {
    private static final int PART_LIMIT = 1_600;
    private static final int MAX_PASSAGES = 2_000;
    private static final int PAGE_LIMIT = 50_000;
    private static final int DOCUMENT_LIMIT = 1_100_000;
    private static final int OPERATOR_LIMIT = 2_000_000;
    private final List<List<Passage>> pages;
    private final List<Passage> passages;
    private final List<Integer> unreadablePages;
    private final int characters;

    /** Both the PDF page and the part within that page start at one. */
    public record Passage(int page, int part, String text) {
        @Override public String toString() {
            return "Passage[page=" + page + ", part=" + part + "]";
        }
    }

    private ReadingPassages(List<List<Passage>> pages) {
        this.pages = List.copyOf(pages);
        passages = pages.stream().flatMap(List::stream).toList();
        if (passages.size() > MAX_PASSAGES) throw new Limit();
        unreadablePages = IntStream.rangeClosed(1, pages.size()).filter(i -> page(i).isEmpty()).boxed().toList();
        characters = passages.stream().mapToInt(p -> p.text().length()).sum();
    }

    public int pageCount() { return pages.size(); }
    public List<Passage> passages() { return passages; }
    public List<Passage> page(int oneBasedPage) { return pages.get(oneBasedPage - 1); }
    public List<Integer> unreadablePages() { return unreadablePages; }
    public int characters() { return characters; }

    /** Run on the reader worker. An empty passage list means no page had usable text. */
    public static ReadingPassages extract(byte[] pdf) throws IOException {
        checkCancelled();
        try {
            PaperPdf.validate(pdf);
            checkCancelled();
            try (var source = new RandomAccessReadBuffer(pdf); var document = new PDFParser(source).parse(false)) {
                var reader = new Pages(document.getNumberOfPages());
                reader.writeText(document, reader.text);
                checkCancelled();
                return new ReadingPassages(reader.pages);
            }
        } catch (Limit exceeded) {
            checkCancelled();
            throw new IOException("PDF 文字过长或排版过于复杂，无法生成完整伴读预览。");
        } catch (IOException | RuntimeException | StackOverflowError malformed) {
            checkCancelled();
            throw new IOException("无法读取伴读文字层，请核对 PDF 是否完整、未加密且在阅读限制内。");
        }
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消伴读预览。");
    }

    // Prefer paragraph, line and word boundaries. Keep math symbols and grapheme clusters intact.
    static List<Passage> split(int page, String text) {
        var parts = new ArrayList<Passage>();
        var clusters = BreakIterator.getCharacterInstance(Locale.ROOT);
        clusters.setText(text);
        for (int start = 0; start < text.length();) {
            int end = text.length();
            if (end - start > PART_LIMIT) {
                int stop = start + PART_LIMIT;
                int min = start + PART_LIMIT / 2;
                int cut = text.lastIndexOf("\n\n", stop);
                if (cut < min) cut = text.lastIndexOf('\n', stop);
                if (cut < min) cut = text.lastIndexOf(' ', stop);
                end = clusters.preceding((cut >= min ? cut : stop) + 1);
                if (end <= start) throw new Limit();
            }
            String part = text.substring(start, end).strip();
            if (!part.isEmpty()) parts.add(new Passage(page, parts.size() + 1, part));
            start = end;
        }
        return List.copyOf(parts);
    }

    // Glyph callbacks cannot throw checked exceptions. Never return a truncated preview.
    private static final class Limit extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private static final class Pages extends PDFTextStripper {
        private final List<List<Passage>> pages;
        private final StringWriter text = new StringWriter();
        private int pageSize, total, emitted, operators;
        private PDRectangle crop;
        private boolean missing, mapped;

        Pages(int pageCount) {
            // PDFBox skips pages without a content stream, including leading and trailing blanks.
            pages = new ArrayList<>(Collections.nCopies(pageCount, List.of()));
            setShouldSeparateByBeads(false);
            setLineSeparator("\n");
            setParagraphEnd("\n");
            setPageEnd("");
        }

        @Override protected void startPage(PDPage page) throws IOException {
            super.startPage(page);
            crop = page.getCropBox();
            // Use writing-direction coordinates for sideways pages so each glyph does not start a new line.
            setSortByPosition(page.getRotation() % 180 != 0);
        }

        @Override protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
            checkCancelled();
            if (++operators > OPERATOR_LIMIT) throw new Limit();
            super.processOperator(operator, operands);
        }

        @Override public void beginMarkedContentSequence(COSName tag, COSDictionary properties) {
            // ActualText can replace a single glyph with arbitrary hidden text after the size check.
            super.beginMarkedContentSequence(tag, null);
        }

        @Override protected void showGlyph(Matrix matrix, PDFont font, int code, Vector displacement) throws IOException {
            if (Thread.currentThread().isInterrupted()) throw new Limit();
            if (++pageSize > PAGE_LIMIT || ++total > DOCUMENT_LIMIT) throw new Limit();
            if (!crop.contains(matrix.getTranslateX(), matrix.getTranslateY())) return;
            var state = getGraphicsState();
            var mode = state.getTextState().getRenderingMode();
            if (!(mode.isFill() && state.getNonStrokeAlphaConstant() > 0)
                    && !(mode.isStroke() && state.getAlphaConstant() > 0)) return;
            // PDFBox can skip processTextPosition entirely for an unmapped glyph.
            mapped = false;
            super.showGlyph(matrix, font, code, displacement);
            if (!mapped) missing = true;
        }

        @Override protected void processTextPosition(TextPosition position) {
            String glyph = position.getUnicode();
            if (glyph == null || glyph.isEmpty()) return;
            mapped = true;
            int extra = glyph.length() - 1;
            if (extra > PAGE_LIMIT - pageSize || extra > DOCUMENT_LIMIT - total) throw new Limit();
            pageSize += extra;
            total += extra;
            super.processTextPosition(position);
        }

        @Override protected void endPage(PDPage page) throws IOException {
            super.endPage(page);
            checkCancelled();
            String value = text.toString().strip();
            text.getBuffer().setLength(0);
            if (value.length() > PAGE_LIMIT || value.length() > DOCUMENT_LIMIT - emitted) throw new Limit();
            emitted += value.length();
            if (!missing && !value.matches("(?U)\\s*(?:\\d{1,3}\\s*)?")
                    && value.codePoints().noneMatch(Pages::unreliable)) {
                pages.set(getCurrentPageNo() - 1, split(getCurrentPageNo(), value));
            }
            pageSize = 0;
            missing = false;
        }

        private static boolean unreliable(int cp) {
            return cp == 0xfffd || Character.getType(cp) == Character.SURROGATE
                    || Character.getType(cp) == Character.FORMAT || Character.isISOControl(cp) && cp != '\n';
        }
    }
}
