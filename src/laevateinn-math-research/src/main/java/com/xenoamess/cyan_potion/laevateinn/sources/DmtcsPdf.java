package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.contentstream.operator.OperatorName;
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

import java.awt.geom.Area;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.Writer;
import java.util.List;

/** Verify the visible heading of the PDF obtained from the journal's fixed download URL. */
final class DmtcsPdf extends PDFTextStripper {
    private static final String INVALID = "无法确认 DMTCS 原件的首页题名及正文。";
    private final StringBuilder heading = new StringBuilder();
    private final StringBuilder line = new StringBuilder();
    private PDRectangle crop;
    private int operators;
    private long remaining;
    private float size, lineSize;
    private boolean mixed, upper, ended, body, conflict, hidden;

    private DmtcsPdf() {
        setEndPage(1);
        setSortByPosition(true);
        setShouldSeparateByBeads(false);
        setSuppressDuplicateOverlappingText(false);
    }

    static int verify(String title, byte[] pdf) throws IOException {
        if (title == null || title.isBlank()) throw new IOException(INVALID);
        try {
            return PaperPdf.readSource(pdf, document -> {
                var reader = new DmtcsPdf();
                reader.writeText(document, Writer.nullWriter());
                reader.finishLine();
                if (reader.hidden || reader.conflict || !reader.body || reader.heading.isEmpty()
                        || !normalize(title).equals(normalize(reader.heading.toString()))) throw new IOException(INVALID);
                return document.getNumberOfPages();
            });
        } catch (IOException | RuntimeException invalid) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消获取公开原文。");
            throw new IOException(INVALID);
        }
    }

    // Keep punctuation, word boundaries and accents. Fold ASCII case only, as for arXiv headings.
    private static String normalize(String value) {
        char[] text = SourcePages.normalize(value).toCharArray();
        for (int i = 0; i < text.length; i++) {
            if (text[i] >= 'A' && text[i] <= 'Z') text[i] += 'a' - 'A';
        }
        return new String(text);
    }

    @Override public void processPage(PDPage page) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        crop = page.getCropBox();
        var vm = Runtime.getRuntime();
        remaining = (vm.maxMemory() - vm.totalMemory() + vm.freeMemory()) / 512;
        super.processPage(page);
    }

    @Override protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
        if (Thread.currentThread().isInterrupted() || ++operators > 2_000_000) throw new IOException();
        // The text stripper does not execute path operators. Text under an unknown clip
        // cannot establish visibility. Restoring the graphics state restores its prior clip.
        if (OperatorName.CLIP_NON_ZERO.equals(operator.getName()) || OperatorName.CLIP_EVEN_ODD.equals(operator.getName())) {
            getGraphicsState().intersectClippingPath(new Area());
        }
        super.processOperator(operator, operands);
    }

    @Override public void beginMarkedContentSequence(COSName tag, COSDictionary properties) {
        // Substitution text is not evidence of what the reader sees.
        super.beginMarkedContentSequence(tag, null);
    }

    @Override protected void showGlyph(Matrix matrix, PDFont font, int code, Vector displacement) throws IOException {
        var state = getGraphicsState();
        var mode = state.getTextState().getRenderingMode();
        float x = matrix.getTranslateX(), y = matrix.getTranslateY();
        if (crop.contains(x, y) && state.getCurrentClippingPath().contains(x, y)
                && (mode.isFill() && state.getNonStrokeAlphaConstant() > 0
                || mode.isStroke() && state.getAlphaConstant() > 0)) super.showGlyph(matrix, font, code, displacement);
        else hidden = true;
    }

    @Override protected void processTextPosition(TextPosition glyph) {
        remaining -= glyph.getUnicode() == null ? 1 : Math.max(1, glyph.getUnicode().length());
        if (remaining < 0 || Thread.currentThread().isInterrupted()) throw new IllegalStateException();
        if (glyph.getDir() == 0) super.processTextPosition(glyph);
    }

    // PDFBox reconstructs inter-word gaps and expands printed ligatures such as fi.
    @Override protected void writeString(String text, List<TextPosition> glyphs) {
        for (var glyph : glyphs) {
            if (lineSize == 0) upper = glyph.getY() <= glyph.getPageHeight() / 2;
            else if (lineSize != glyph.getYScale()) mixed = true;
            lineSize = Math.max(lineSize, glyph.getYScale());
        }
        line.append(text);
    }

    @Override protected void writeWordSeparator() { line.append(' '); }

    @Override protected void writeLineSeparator() { finishLine(); }

    // A smaller running header may precede the title. Require the entire most prominent
    // upper-page heading, including wrapped lines. Never search body text for a match.
    private void finishLine() {
        String text = SourcePages.normalize(line.toString());
        if (!text.isEmpty() && upper && lineSize >= size) {
            if (lineSize > size) {
                heading.setLength(0);
                size = lineSize;
                conflict = ended = body = false;
            }
            conflict |= mixed || ended;
            heading.append(' ').append(text);
        } else if (!text.isEmpty() && !heading.isEmpty()) {
            ended = true;
            body |= SourcePages.hasContent(text);
        }
        line.setLength(0);
        lineSize = 0;
        mixed = false;
    }
}
