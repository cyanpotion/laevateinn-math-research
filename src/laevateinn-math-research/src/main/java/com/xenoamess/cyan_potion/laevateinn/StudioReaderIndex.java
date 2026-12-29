package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Worker-only search of one authorized PDF snapshot. No OCR, filesystem lookup or retained text. */
final class StudioReaderIndex {
    private StudioReaderIndex() {}

    // Baselines are fractions of the displayed crop height. Keep no glyphs or search text.
    record Result(List<Integer> pages, boolean partial, boolean hasText, Map<Integer, Float> baselines) {
        Result {
            pages = List.copyOf(pages);
            baselines = Map.copyOf(baselines);
        }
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
            return PaperPdf.readBook(pdf, document -> {
                var reader = new Pages(term);
                reader.writeText(document, reader.text);
                checkCancelled();
                return new Result(reader.hits, reader.partial || reader.searchable < document.getNumberOfPages(),
                        reader.searchable > 0, reader.baselines);
            });
        } catch (IOException | RuntimeException | StackOverflowError malformed) {
            checkCancelled();
            throw new IOException("无法读取此 PDF 的文字层，请检查文件是否完整、未加密及可用内存是否充足。");
        }
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消本篇查找。");
    }

    private static String normalize(String value, boolean keepWraps) throws InterruptedIOException {
        String input = Normalizer.normalize(value, Normalizer.Form.NFC);
        var text = new StringBuilder(input.length());
        boolean space = false, wrapped = false;
        for (int i = 0; i < input.length();) {
            checkCancelled();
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

    private static final class Pages extends PDFTextStripper {
        // Bound PDFBox's live glyph geometry, not the length of the searchable page.
        private static final int BLOCK = 16_384;
        private final Pattern term;
        private final int overlap;
        private final List<Integer> hits = new ArrayList<>();
        private final Map<Integer, Float> baselines = new HashMap<>();
        private final List<Float> lines = new ArrayList<>();
        private final StringWriter text = new StringWriter();
        private Overprints overprints;
        private int searchable;
        private boolean partial, lineStarted;

        Pages(String phrase) {
            term = phrasePattern(phrase);
            // Each literal can consume a surrogate pair preceded by an optional wrap.
            overlap = 3 * phrase.codePointCount(0, phrase.length());
            setShouldSeparateByBeads(false);
            setPageEnd("");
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

        @Override protected void writeLineSeparator() throws IOException {
            super.writeLineSeparator();
            lineStarted = false;
        }

        @Override protected void writeString(String value, List<TextPosition> positions) throws IOException {
            super.writeString(value, positions);
            if (lineStarted || value.codePoints().allMatch(cp -> Character.isWhitespace(cp)
                    || Character.isSpaceChar(cp))) return;
            lineStarted = true;
            // getY is already relative to the top of the cropped, rotated page.
            lines.add(positions.isEmpty() ? Float.NaN : positions.getFirst().getY());
        }

        @Override protected void endPage(PDPage page) throws IOException {
            super.endPage(page);
            checkCancelled();
            setSuppressDuplicateOverlappingText(true);
            overprints = null;
            String source = text.toString();
            text.getBuffer().setLength(0);
            if (source.length() > BLOCK) text.getBuffer().trimToSize();
            String words = normalize(source, true);
            if (!words.isEmpty()) {
                searchable++;
                var match = term.matcher(words);
                // Allow cancellation during an expensive miss without splitting a possible match.
                for (int start = 0; start < words.length();) {
                    checkCancelled();
                    int end = start + Math.min(BLOCK, words.length() - start);
                    int through = end + Math.min(overlap, words.length() - end);
                    if (match.region(start, through).find() && match.start() < end) {
                        recordHit(page, words, match.start());
                        break;
                    }
                    start = end;
                }
            }
            lines.clear();
            lineStarted = false;
        }

        private void recordHit(PDPage page, String words, int start) {
            int index = getCurrentPageNo() - 1;
            hits.add(index);
            // Normalization folds empty lines. If text and geometry disagree, keep just the page hit.
            int line = 0, count = 1;
            for (int i = words.indexOf('\n'); i >= 0; i = words.indexOf('\n', i + 1)) {
                count++;
                if (i < start) line++;
            }
            if (count != lines.size()) return;
            var crop = page.getCropBox();
            float height = page.getRotation() % 180 == 0 ? crop.getHeight() : crop.getWidth();
            float y = lines.get(line) / height;
            if (y >= 0 && y <= 1) baselines.put(index, y);
        }
    }
}
