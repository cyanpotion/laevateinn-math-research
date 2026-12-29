package com.xenoamess.cyan_potion.laevateinn.paperio;

import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

/** Extract one validated book, one page at a time, without retaining full-page glyph geometry. */
public abstract class BookTextStripper extends PDFTextStripper {
    protected static final int BLOCK = 16_384;
    private final StringWriter text = new StringWriter();
    private Overprints overprints;
    private boolean partial;

    protected BookTextStripper() {
        setShouldSeparateByBeads(false);
        setPageEnd("");
    }

    public final void extract(PDDocument document) throws IOException {
        writeText(document, text);
    }

    public final boolean partial() {
        return partial;
    }

    protected abstract void finishPage(PDPage page, String source) throws IOException;

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    // PDFBox keeps its overlap map for an entire page. Give dense pages a fresh map per
    // block, while the main stripper still handles marked content, accents and layout.
    private static final class Overprints extends PDFTextStripper {
        private final List<TextPosition> accepted = new ArrayList<>(1);

        Overprints(List<TextPosition> previous) {
            setShouldSeparateByBeads(false);
            charactersByArticle.add(accepted);
            // A second printing of a bold word can start in the next block.
            for (var position : previous) {
                if (!position.getUnicode().isEmpty()) duplicate(position);
            }
        }

        boolean duplicate(TextPosition position) {
            accepted.clear();
            super.processTextPosition(position);
            return accepted.isEmpty();
        }
    }

    @Override protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
        checkCancelled();
        super.processOperator(operator, operands);
    }

    @Override protected void processTextPosition(TextPosition position) {
        try {
            checkCancelled();
            var positions = getCharactersByArticle().getFirst();
            if (positions.size() >= BLOCK) flushBlock(positions);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        String glyph = position.getUnicode();
        if (glyph == null || glyph.isEmpty()) {
            partial = true;
            return;
        }
        if (glyph.indexOf('\ufffd') >= 0) partial = true;
        if (overprints == null || !overprints.duplicate(position)) super.processTextPosition(position);
    }

    private void flushBlock(List<TextPosition> positions) throws IOException {
        var last = positions.getLast();
        super.writePage();
        checkPageMemory();
        setSuppressDuplicateOverlappingText(false);
        overprints = new Overprints(positions);
        positions.clear();
        // Preserve the previous glyph for PDFBox's word gap and line wrap detection.
        // Do not split or duplicate a ligature substituted by the layout pass.
        String glyph = last.getUnicode();
        var buffer = text.getBuffer();
        int start = buffer.length() - glyph.length();
        if (start >= 0 && !glyph.isEmpty() && buffer.substring(start).equals(glyph)) {
            buffer.setLength(start);
            positions.add(last);
        }
    }

    // The page copy, Unicode normalization and matching buffers can each need two bytes per unit.
    private void checkPageMemory() throws IOException {
        if (8L * text.getBuffer().length() > PaperPdf.availableHeap()) {
            throw new IOException("可用内存不足以完整读取 PDF 页面的文字层。");
        }
    }

    @Override protected final void endPage(PDPage page) throws IOException {
        super.endPage(page);
        checkCancelled();
        setSuppressDuplicateOverlappingText(true);
        overprints = null;
        checkPageMemory();
        String source = text.toString();
        text.getBuffer().setLength(0);
        if (source.length() > BLOCK) text.getBuffer().trimToSize();
        finishPage(page, source);
    }
}
