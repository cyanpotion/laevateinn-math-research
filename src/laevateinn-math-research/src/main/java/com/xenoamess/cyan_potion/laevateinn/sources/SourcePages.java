package com.xenoamess.cyan_potion.laevateinn.sources;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.io.StringWriter;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Search one verified snapshot in memory. No page text leaves this reader. */
final class SourcePages extends PDFTextStripper {
    private static final Pattern SPACE = Pattern.compile("(?U)\\s+");
    private static final Pattern PAGE_NUMBER = Pattern.compile(
            "(?iU)(?:pdf\\h++)?(?:page\\h++|p\\.\\h*+|第\\h*+)?\\d++(?:\\h*+(?:of|/)\\h*+\\d++)?(?:\\h*+页)?\\.?");
    private static final Pattern AMS_A = Pattern.compile("(?:[A-Z]{6}\\+)?MSAM(?:5|6|7|8|9|10)");
    private final String term;
    private final Ranges quotePages;
    private SourceSpacing spacing;
    private final StringWriter page = new StringWriter();
    private final StringJoiner hits = new StringJoiner("、");
    private final List<Integer> scans = new ArrayList<>();
    private boolean usable;
    private int extracted, matchedPage;
    private long characters, capacity;
    private boolean searchable, clipped;
    private String publicExcerpt;

    private SourcePages(int first, int last, String term, Ranges quotePages) {
        this.term = term;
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

    // Keep overlapping occurrences. A clipped first hit may precede a complete one.
    private boolean matchesQuotation(String text) {
        for (int at = text.indexOf(term); at >= 0; at = text.indexOf(term, at + 1))
            if (SourceSpacing.intact(text, at, at + term.length())) return true;
        return false;
    }

    record Search(boolean searchable, int matchedPage, List<Integer> spaces, boolean clipped,
                  SourceDesk.ScanHints scanHints) { }

    // Index the union by the number of registrations, never by a page number from the archive.
    static final class Ranges {
        private final TreeMap<Integer, Integer> ends = new TreeMap<>();

        void add(int first, int last) {
            var left = ends.floorEntry(first);
            if (left != null && left.getValue() >= first) first = left.getKey();
            var right = ends.floorEntry(last);
            if (right != null) last = Math.max(last, right.getValue());
            ends.subMap(first, true, last, true).clear();
            ends.put(first, last);
        }

        boolean contains(int page) {
            var range = ends.floorEntry(page);
            return range != null && page <= range.getValue();
        }
    }

    // A null quote probes the same authorized pages without returning or retaining any text.
    static Search inspect(PDDocument document, int count, Ranges pages, String quote, int physicalPage) throws IOException {
        return inspect(document, count, pages, quote, physicalPage, null);
    }

    static Search inspect(PDDocument document, int count, Ranges pages, String quote, int physicalPage,
                          String publicQuote) throws IOException {
        int first = pages.ends.firstKey();
        int last = pages.ends.lastEntry().getValue();
        if (count != document.getNumberOfPages() || last > count) throw new IOException();
        if (physicalPage != 0) {
            if (pages.contains(physicalPage)) {
                first = last = physicalPage;
            } else {
                // Probe only registered pages so the caller can still diagnose an out-of-scope request.
                quote = null;
            }
        }
        var reader = new SourcePages(first, last, quote, pages);
        if (quote != null && publicQuote != null) {
            reader.spacing = new SourceSpacing(publicQuote);
            if (physicalPage > 0) reader.publicExcerpt = quote;
        }
        reader.writeText(document, reader.page);
        var spaces = reader.matchedPage != 0 || reader.spacing == null ? java.util.List.<Integer>of()
                : reader.spacing.suggestions().stream().map(edit -> edit.insert() ? edit.after() : -edit.after()).toList();
        var hints = reader.matchedPage == 0 ? reader.scanHints(document) : SourceDesk.ScanHints.EMPTY;
        return new Search(reader.searchable, reader.matchedPage, spaces, reader.matchedPage == 0 && reader.clipped, hints);
    }

    static String locate(PDDocument document, int count, int first, int last, String term) throws IOException {
        if (count != document.getNumberOfPages() || last > count) throw new IOException();
        var reader = new SourcePages(first, last, term, null);
        reader.writeText(document, reader.page);
        if (Thread.currentThread().isInterrupted()) throw new IOException();
        int missing = last - first + 1 - reader.extracted;
        var result = new StringBuilder(reader.extracted == 0 ? "登记页未提取到文字。"
                : reader.hits.length() > 0 ? "文字匹配 PDF 第 " + reader.hits + " 页。"
                : "在可读取的文字中没有匹配。");
        if (reader.extracted > 0 && missing > 0) result.append("另有 ").append(missing).append(" 页未提取到文字。");
        if (!reader.scans.isEmpty()) {
            var hints = reader.scanHints(document);
            for (var region : hints.candidates())
                result.append("\n本机识别候选 · 第 ").append(region.page()).append(" 页 · ")
                        .append(region.position()).append("。未经核对。");
            if (!hints.unreadablePages().isEmpty())
                result.append("\n本机未能识别的页码 ").append(hints.unreadablePages()).append("。请查看原页。");
            if (hints.candidates().isEmpty() && reader.scans.size() > hints.unreadablePages().size())
                result.append("\n本机识别文字中没有匹配。");
        }
        return result + "\n仅供定位。请回到原件核对公式、前提和引用位置。";
    }

    // Keep OCR isolated from searchable, spacing hints and matchedPage. Never return the recognized words.
    private SourceDesk.ScanHints scanHints(PDDocument document) throws IOException {
        if (term == null || term.isEmpty() || scans.isEmpty()) return SourceDesk.ScanHints.EMPTY;
        var candidates = new ArrayList<ScanRegion>();
        var unreadable = new ArrayList<Integer>();
        try (var ocr = new LocalPageOcr()) {
            for (int number : scans) {
                var rows = new ArrayList<LocalPageOcr.Line>();
                var text = new StringJoiner(" ");
                for (var line : ocr.recognize(document, number)) {
                    String value = quotePages == null ? fold(line.text()) : normalize(line.text());
                    if (value.isEmpty()) continue;
                    text.add(value);
                    rows.add(new LocalPageOcr.Line(value, line.region()));
                }
                String recognized = text.toString();
                if (!hasContent(recognized) || recognized.indexOf('\ufffd') >= 0) {
                    unreadable.add(number);
                    continue;
                }
                for (int at = recognized.indexOf(term); at >= 0; at = recognized.indexOf(term, at + 1)) {
                    int end = at + term.length();
                    if (quotePages != null && !SourceSpacing.intact(recognized, at, end)) continue;
                    candidates.add(LocalPageOcr.region(rows, at, end));
                    break;
                }
            }
        }
        return new SourceDesk.ScanHints(candidates, unreadable);
    }

    @Override public void processPage(PDPage current) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException();
        int number = getCurrentPageNo();
        // PDFTextStripper itself checks these bounds inside super.processPage, after this callback.
        if (number < getStartPage() || number > getEndPage() || quotePages != null && !quotePages.contains(number)) return;
        // Both keyword search and quote checks retain PDFBox glyph positions for one page.
        // Reserve room for its layout and text using the heap still available on this page.
        var vm = Runtime.getRuntime();
        capacity = (vm.maxMemory() - vm.totalMemory() + vm.freeMemory()) / 512;
        characters = 0;
        usable = false;
        super.processPage(current);
        // PDFTextStripper can skip writePage entirely on an image-only page.
        if (term != null && !usable && current.hasContents()) scans.add(number);
    }

    @Override protected void processTextPosition(TextPosition position) {
        characters += position.getUnicode() == null ? 1 : Math.max(1, position.getUnicode().length());
        if (characters > capacity || Thread.currentThread().isInterrupted()) throw new IllegalArgumentException();
        super.processTextPosition(position);
    }

    // Older TeX PDFs omit ToUnicode. PDFBox can fall back to the literal slot byte,
    // turning AMSa 0x36 and 0x3e into a digit or a strict inequality. Never infer from prose.
    @Override protected void writeString(String text, List<TextPosition> positions) throws IOException {
        if (text.indexOf('6') < 0 && text.indexOf('>') < 0) {
            super.writeString(text, positions);
            return;
        }
        StringBuilder decoded = null;
        int offset = 0;
        for (var glyph : positions) {
            String value = glyph.getUnicode();
            // PDFBox can expand a Latin ligature (e.g. ffi) in the same word as an AMS glyph.
            // Align only that glyph against the emitted text. Never fold the quote or the formula.
            if (value != null && value.length() == 1 && value.charAt(0) >= '\ufb00'
                    && value.charAt(0) <= '\ufb06' && !text.startsWith(value, offset))
                value = Normalizer.normalize(value, Normalizer.Form.NFKC);
            if (value == null || !text.startsWith(value, offset)) {
                super.writeString(text, positions);
                return;
            }
            if (value.equals("6") || value.equals(">")) {
                char slot = value.charAt(0);
                if (slantedRelation(glyph, slot)) {
                    if (decoded == null) decoded = new StringBuilder(text);
                    decoded.setCharAt(offset, slot == '6' ? '⩽' : '⩾');
                }
            }
            offset += value.length();
        }
        super.writeString(decoded != null && offset == text.length() ? decoded.toString() : text, positions);
    }

    private static boolean slantedRelation(TextPosition glyph, char slot) {
        if (!(glyph.getFont() instanceof PDType1Font font) || !font.isEmbedded()
                || font.getCOSObject().containsKey("ToUnicode") || font.getType1Font() == null
                || font.getEncoding() == null || font.getType1Font().getEncoding() == null
                || glyph.getCharacterCodes().length != 1 || glyph.getCharacterCodes()[0] != slot) return false;
        var embedded = font.getType1Font();
        if (embedded.getName() == null || !AMS_A.matcher(embedded.getName()).matches()) return false;
        String name = slot == '6' ? "lessorequalslant" : "greaterorequalslant";
        return name.equals(font.getEncoding().getName(slot)) && name.equals(embedded.getEncoding().getName(slot))
                && embedded.getCharStringsDict().containsKey(name);
    }

    // Sideways version stamps otherwise come out as one line per glyph. Keep the original
    // reading order of the body (often two columns), and never join it to a margin label.
    @Override protected void writePage() throws IOException {
        var articles = getCharactersByArticle();
        if (articles.size() != 1 || articles.getFirst().stream().allMatch(p -> p.getDir() == 0)) {
            super.writePage();
            recordPage(List.of(takeText()));
            return;
        }
        var original = articles.getFirst();
        var groups = new TreeMap<Float, List<TextPosition>>();
        for (var position : original)
            groups.computeIfAbsent(position.getDir(), key -> new ArrayList<>()).add(position);
        var blocks = new ArrayList<String>();
        try {
            for (var group : groups.entrySet()) {
                articles.set(0, group.getValue());
                setSortByPosition(group.getKey() != 0);
                super.writePage();
                blocks.add(takeText());
            }
        } finally {
            articles.set(0, original);
            setSortByPosition(false);
        }
        recordPage(blocks);
    }

    private String takeText() {
        String line = normalize(page.toString());
        page.getBuffer().setLength(0);
        return line;
    }

    private void recordPage(List<String> blocks) {
        if (blocks.stream().allMatch(String::isEmpty)) return;
        usable = blocks.stream().anyMatch(SourcePages::hasContent);
        extracted++;
        for (var line : blocks) {
            if (quotePages == null) {
                if (!line.toLowerCase(Locale.ROOT).contains(term)) continue;
                hits.add(Integer.toString(getCurrentPageNo()));
                return;
            }
            if (!hasContent(line)) continue;
            searchable = true;
            if (spacing != null && matchedPage == 0) spacing.accept(line);
            if (term != null && matchesQuotation(line)) {
                matchedPage = matchedPage == 0 ? getCurrentPageNo() : -1;
                return;
            }
            // The literal passed but the word or decimal boundary did not. Never accept a prefix.
            if (publicExcerpt != null && line.contains(publicExcerpt)) clipped = true;
        }
    }
}
