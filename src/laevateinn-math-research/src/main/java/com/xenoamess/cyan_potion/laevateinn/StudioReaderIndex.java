package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdfparser.PDFParser;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.StringWriter;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Worker-only search of one authorized PDF snapshot. No OCR, filesystem lookup or retained text. */
final class StudioReaderIndex {
    private static final int PAGE_LIMIT = 50_000;
    private static final int DOCUMENT_LIMIT = 1_100_000;
    private static final int OPERATOR_LIMIT = 2_000_000;

    private StudioReaderIndex() {}

    record Result(List<Integer> pages, boolean partial, boolean hasText) {
        Result { pages = List.copyOf(pages); }
    }

    static Result find(byte[] pdf, String query) throws IOException {
        checkCancelled();
        if (query == null || query.length() > 160 || query.codePointCount(0, query.length()) > 80
                || query.codePoints().anyMatch(cp -> Character.getType(cp) == Character.SURROGATE
                || Character.getType(cp) == Character.FORMAT || Character.isISOControl(cp) && !Character.isWhitespace(cp))) {
            throw new IOException("请填写 1 至 80 个字符的普通文本。");
        }
        String term = normalize(query, false);
        if (term.isEmpty()) throw new IOException("请填写要查找的文字。");
        try {
            PaperPdf.validate(pdf);
            checkCancelled();
            try (var source = new RandomAccessReadBuffer(pdf); var document = new PDFParser(source).parse(false)) {
                var reader = new Pages(term);
                try {
                    reader.writeText(document, reader.text);
                } catch (Limit stop) {
                    reader.partial = true;
                }
                checkCancelled();
                return new Result(reader.hits, reader.partial || reader.searchable < document.getNumberOfPages(),
                        reader.searchable > 0 || reader.sawText);
            }
        } catch (IOException | RuntimeException | StackOverflowError malformed) {
            checkCancelled();
            throw new IOException("无法读取此 PDF 的文字层，请检查文件是否完整、未加密且在阅读限制内。");
        }
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消本篇查找。");
    }

    private static String normalize(String value, boolean keepWraps) {
        String input = Normalizer.normalize(value, Normalizer.Form.NFC);
        var text = new StringBuilder(input.length());
        boolean space = false, wrapped = false;
        for (int i = 0; i < input.length();) {
            int cp = input.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                space = true;
                wrapped |= cp == '\r' || cp == '\n' || cp == '\f' || cp == '\u2028' || cp == '\u2029';
                continue;
            }
            if (space && !text.isEmpty()) text.append(keepWraps && wrapped ? '\n' : ' ');
            space = wrapped = false;
            text.appendCodePoint(cp);
        }
        return text.toString();
    }

    // Each wrap may independently split a word or stand for a space. Real spaces are never optional.
    private static Pattern phrasePattern(String phrase) {
        var pattern = new StringBuilder();
        for (int i = 0; i < phrase.length();) {
            int cp = phrase.codePointAt(i);
            if (cp == ' ') {
                pattern.append("[ \\n]");
            } else {
                if (i > 0 && phrase.charAt(i - 1) != ' ') pattern.append("\\n?+");
                pattern.append(Pattern.quote(Character.toString(cp)));
            }
            i += Character.charCount(cp);
        }
        return Pattern.compile(pattern.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    // PDFBox's glyph callback cannot throw a checked exception. Stop without using the unfinished page.
    private static final class Limit extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private static final class Pages extends PDFTextStripper {
        private final Pattern term;
        private final List<Integer> hits = new ArrayList<>();
        private final StringWriter text = new StringWriter();
        private int pageSize, total, operators, searchable;
        private boolean partial, sawText;

        Pages(String phrase) {
            term = phrasePattern(phrase);
            setShouldSeparateByBeads(false);
        }

        @Override protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
            checkCancelled();
            if (++operators > OPERATOR_LIMIT) throw new Limit();
            super.processOperator(operator, operands);
        }

        @Override protected void processTextPosition(TextPosition position) {
            if (Thread.currentThread().isInterrupted()) throw new Limit();
            String glyph = position.getUnicode();
            int size = glyph == null ? 1 : Math.max(1, glyph.length());
            if (size > DOCUMENT_LIMIT - total) throw new Limit();
            total += size;
            if (glyph == null || glyph.isEmpty()) {
                partial = true;
                return;
            }
            if (size > PAGE_LIMIT - pageSize) {
                partial = true;
                pageSize = PAGE_LIMIT;
                return;
            }
            pageSize += size;
            if (glyph.indexOf('\ufffd') >= 0) partial = true;
            // An oversized first page may exhaust the document budget before PDFBox emits its first line.
            if (!sawText) sawText = glyph.codePoints().anyMatch(cp -> !Character.isWhitespace(cp)
                    && !Character.isSpaceChar(cp) && !Character.isISOControl(cp) && cp != 0xfffd);
            super.processTextPosition(position);
        }

        @Override protected void endPage(PDPage page) throws IOException {
            super.endPage(page);
            checkCancelled();
            String source = text.toString();
            text.getBuffer().setLength(0);
            pageSize = 0;
            String words = normalize(source, true);
            if (words.isEmpty()) return;
            searchable++;
            if (term.matcher(words).find()) {
                hits.add(getCurrentPageNo() - 1);
            }
        }
    }
}
