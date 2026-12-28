package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.io.StringWriter;
import java.text.Normalizer;
import java.util.BitSet;
import java.util.Locale;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/** Search one verified snapshot in memory. Only page numbers leave this reader. */
final class SourcePages extends PDFTextStripper {
    private static final Pattern SPACE = Pattern.compile("(?U)\\s+");
    private static final Pattern PAGE_NUMBER = Pattern.compile(
            "(?iU)(?:pdf\\h++)?(?:page\\h++|p\\.\\h*+|第\\h*+)?\\d++(?:\\h*+(?:of|/)\\h*+\\d++)?(?:\\h*+页)?\\.?");
    private final Pattern term;
    private final BitSet quotePages;
    private final StringWriter page = new StringWriter();
    private final StringJoiner hits = new StringJoiner("、");
    private int extracted, matchedPage;
    private long characters, capacity = 500_000;
    private boolean searchable;

    private SourcePages(int first, int last, String term, BitSet quotePages) {
        this.term = quotePages == null ? Pattern.compile(term, Pattern.LITERAL)
                : term == null ? null : quotation(term);
        this.quotePages = quotePages;
        setStartPage(first);
        setEndPage(last);
        setShouldSeparateByBeads(false);
    }

    static String fold(String value) {
        return normalize(value).toLowerCase(Locale.ROOT);
    }

    static String normalize(String value) {
        return SPACE.matcher(Normalizer.normalize(value, Normalizer.Form.NFC)).replaceAll(" ").strip();
    }

    // A scan with only a page number has no usable text. Short prose and expressions such as
    // "x>0" or "2+2=4" can still locate a passage. Its relevance is for the readers to assess.
    static boolean hasContent(String text) {
        if (PAGE_NUMBER.matcher(text).matches()) return false;
        return text.codePoints().anyMatch(Character::isLetter)
                || text.codePoints().anyMatch(Character::isDigit)
                && text.codePoints().anyMatch(c -> Character.getType(c) == Character.MATH_SYMBOL);
    }

    // Don't turn "length 20" or "length 2.5" into evidence for "length 2".
    private static Pattern quotation(String text) {
        int first = text.codePointAt(0), last = text.codePointBefore(text.length());
        String left = Character.isLetterOrDigit(first) ? "(?<!\\w)" : "";
        String right = Character.isLetterOrDigit(last) ? "(?!\\w)" : "";
        if (Character.isDigit(first)) left += "(?<!\\d\\.)";
        if (Character.isDigit(last)) right += "(?!\\.\\d)";
        if (text.endsWith(".") && text.length() > 1 && Character.isDigit(text.codePointBefore(text.length() - 1))) {
            right += "(?!\\d)";
        }
        return Pattern.compile(left + Pattern.quote(text) + right, Pattern.UNICODE_CHARACTER_CLASS);
    }

    record Search(boolean searchable, int matchedPage) { }

    // A null quote probes the same authorized pages without returning or retaining any text.
    static Search inspect(byte[] bytes, BitSet pages, String quote) throws IOException {
        PaperPdf.validate(bytes);
        try (var document = Loader.loadPDF(bytes)) {
            int last = pages.length() - 1;
            if (last > document.getNumberOfPages()) throw new IOException();
            var reader = new SourcePages(pages.nextSetBit(1), last, quote, pages);
            reader.writeText(document, reader.page);
            return new Search(reader.searchable, reader.matchedPage);
        }
    }

    static String locate(byte[] bytes, int first, int last, String term) throws IOException {
        PaperPdf.validate(bytes);
        try (var document = Loader.loadPDF(bytes)) {
            if (last > document.getNumberOfPages()) throw new IOException();
            var reader = new SourcePages(first, last, term, null);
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

    @Override public void processPage(PDPage current) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException();
        if (quotePages != null) {
            if (!quotePages.get(getCurrentPageNo())) return;
            // PDFBox holds glyph positions for the current page. Reserve space for the positions,
            // their text and the document without charging later pages for earlier ones.
            var vm = Runtime.getRuntime();
            capacity = (vm.maxMemory() - vm.totalMemory() + vm.freeMemory()) / 512;
            characters = 0;
        }
        super.processPage(current);
    }

    @Override protected void processTextPosition(TextPosition position) {
        characters += position.getUnicode() == null ? 1 : Math.max(1, position.getUnicode().length());
        if (characters > capacity || Thread.currentThread().isInterrupted()) throw new IllegalArgumentException();
        super.processTextPosition(position);
    }

    @Override protected void endPage(PDPage current) throws IOException {
        super.endPage(current);
        String line = normalize(page.toString());
        page.getBuffer().setLength(0);
        if (line.isEmpty()) return;
        extracted++;
        if (quotePages == null) {
            if (term.matcher(line.toLowerCase(Locale.ROOT)).find()) hits.add(Integer.toString(getCurrentPageNo()));
            return;
        }
        if (!hasContent(line)) return;
        searchable = true;
        if (term != null && term.matcher(line).find()) matchedPage = matchedPage == 0 ? getCurrentPageNo() : -1;
    }
}
