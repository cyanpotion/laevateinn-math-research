package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.io.StringWriter;
import java.text.Normalizer;
import java.util.Locale;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/** Search one verified snapshot in memory. Only page numbers leave this reader. */
final class SourcePages extends PDFTextStripper {
    private static final Pattern SPACE = Pattern.compile("(?U)\\s+");
    private final String term;
    private final StringWriter page = new StringWriter();
    private final StringJoiner hits = new StringJoiner("、");
    private int extracted, characters;

    private SourcePages(int first, int last, String term) {
        this.term = term;
        setStartPage(first);
        setEndPage(last);
        setShouldSeparateByBeads(false);
    }

    static String fold(String value) {
        return SPACE.matcher(Normalizer.normalize(value, Normalizer.Form.NFC)).replaceAll(" ")
                .strip().toLowerCase(Locale.ROOT);
    }

    static String locate(byte[] bytes, int first, int last, String term) throws IOException {
        PaperPdf.validate(bytes);
        try (var document = Loader.loadPDF(bytes)) {
            if (last > document.getNumberOfPages()) throw new IOException();
            var reader = new SourcePages(first, last, term);
            reader.writeText(document, reader.page);
            if (Thread.currentThread().isInterrupted()) throw new IOException();
            int missing = last - first + 1 - reader.extracted;
            if (reader.extracted == 0) return "登记页未提取到文字。请对照原件，未进行图像识别。";
            String result = reader.hits.length() > 0 ? "文字匹配 PDF 第 " + reader.hits + " 页。"
                    : "在可读取的文字中没有匹配。";
            if (missing > 0) result += "另有 " + missing + " 页未提取到文字。";
            return result + "\n仅供定位。请回到原件核对公式、前提和引用位置。";
        }
    }

    @Override protected void processTextPosition(TextPosition position) {
        characters += position.getUnicode() == null ? 1 : Math.max(1, position.getUnicode().length());
        if (characters > 500_000 || Thread.currentThread().isInterrupted()) throw new IllegalArgumentException();
        super.processTextPosition(position);
    }

    @Override protected void endPage(PDPage current) throws IOException {
        super.endPage(current);
        String line = fold(page.toString());
        page.getBuffer().setLength(0);
        if (line.isEmpty()) return;
        extracted++;
        if (line.contains(term)) hits.add(Integer.toString(getCurrentPageNo()));
    }
}
