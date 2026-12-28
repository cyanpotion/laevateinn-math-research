package com.xenoamess.cyan_potion.laevateinn.crosspaper;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdfparser.PDFParser;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.io.StringWriter;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Bounded phrase lookup with shallow TeX structure. No macro expansion, includes or user regular expressions. */
final class TextSearch {
    private static final Pattern HEADING = Pattern.compile(
            "^\\\\(title|chapter|(?:sub){0,2}section)\\*?\\s*(?:\\[[^\\]]{0,256}]\\s*)?\\{([^}]{1,256})}"
            + "|^(#{1,6})\\s+(.{1,256})");
    private static final Pattern THEOREM = Pattern.compile(
            "(?i)\\\\begin\\{(?:theorem|thm|lemma|lem|proposition|prop|corollary|cor)\\*?}");
    private static final Pattern END = Pattern.compile(
            "(?i)\\\\end\\{(?:theorem|thm|lemma|lem|proposition|prop|corollary|cor)\\*?}");
    private static final Pattern PLAIN = Pattern.compile(
            "(?i)^(?:(?:theorem|lemma|proposition|corollary)\\b|定理|引理|命题|推论)");
    private static final Pattern LAYOUT = Pattern.compile(
            "(?<!\\\\)&(?=\\s*[=+*/\\-<>≤≥≠≈±×÷∈∩∪])|\\\\\\\\(?:\\[[^\\]]{0,24}])?$");
    private final String phrase, type, section;
    @FunctionalInterface
    interface LocatedHit {
        boolean add(String label, int page, int first, int last);
    }
    private final LocatedHit onHit;
    boolean partial;
    private int headingLines, statementLines;

    // Queries and hits are ephemeral. A discussion can use structural counts, never hit labels.
    static String outline(String source) {
        var scan = new TextSearch("", "全文", "", ignored -> false);
        scan.tex(source);
        if (scan.headingLines == 0 && scan.statementLines == 0) return "";
        return "识别到章节标题行 " + scan.headingLines + " 处，定理、引理、命题或推论的起始标记行 "
                + scan.statementLines + " 处。"
                + (scan.partial ? "有超长行未扫描，统计不完整。" : "")
                + "仅按源码格式识别，不能据此判断结论数量、证明状态或其他论文的内容。";
    }

    TextSearch(String phrase, String type, String section, Predicate<String> onHit) {
        this(phrase, type, section, (label, page, first, last) -> onHit.test(label));
    }

    TextSearch(String phrase, String type, String section, LocatedHit onHit) {
        this.phrase = fold(phrase);
        this.type = type;
        this.section = fold(section);
        this.onHit = onHit;
    }

    void tex(String source) {
        boolean draft = source.startsWith("% Research notes.");
        lines(source, 0, draft);
    }

    void pdf(byte[] bytes) throws IOException {
        // The line visitor may itself set partial when it skips an oversized row.
        boolean skippedPages = scanPdf(bytes, (content, page) -> lines(content, page, false));
        partial |= skippedPages;
    }

    // The viewer must use exactly the same PDF extraction settings and page limits as the lookup.
    static String readPage(byte[] bytes, int wanted) throws IOException {
        var selected = new StringBuilder();
        scanPdf(bytes, (content, page) -> {
            if (page == wanted) selected.append(content);
            return page < wanted;
        });
        if (selected.isEmpty()) throw new IOException();
        return selected.toString();
    }

    private static boolean scanPdf(byte[] bytes, BiPredicate<String, Integer> visit) throws IOException {
        SearchDesk.checkCancelled();
        PaperPdf.validate(bytes);
        try (var buffer = new RandomAccessReadBuffer(bytes);
             var document = new PDFParser(buffer).parse(false)) {
            var pages = new Pages(visit);
            pages.setEndPage(60);
            pages.setShouldSeparateByBeads(false);
            pages.writeText(document, pages.text);
            if (pages.searchable == 0) throw new IOException();
            // PDFBox omits endPage for pages without a content stream.
            return pages.searchable < document.getNumberOfPages();
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (RuntimeException malformed) {
            throw new IOException("PDF 文本层无法读取");
        }
    }

    private static final class Pages extends PDFTextStripper {
        private final StringWriter text = new StringWriter();
        private final BiPredicate<String, Integer> visit;
        private int total, searchable;

        Pages(BiPredicate<String, Integer> visit) {
            this.visit = visit;
        }

        @Override protected void processTextPosition(TextPosition position) {
            total += Math.max(1, position.getUnicode() == null ? 1 : position.getUnicode().length());
            SearchDesk.checkCancelled();
            if (total > 500_000) throw new IllegalArgumentException();
            super.processTextPosition(position);
        }

        @Override protected void endPage(PDPage page) throws IOException {
            super.endPage(page);
            String content = text.toString();
            text.getBuffer().setLength(0);
            if (content.isBlank()) return;
            searchable++;
            if (!visit.test(content, getCurrentPageNo())) setEndPage(getCurrentPageNo());
        }
    }

    private boolean lines(String source, int page, boolean draft) {
        String heading = "";
        var window = new Window();
        boolean theorem = false, inside = section.isEmpty();
        int number = 0, matchedDepth = Integer.MAX_VALUE;
        var rows = source.lines().iterator();
        while (rows.hasNext()) {
            SearchDesk.checkCancelled();
            number++;
            String raw = rows.next();
            if (raw.length() > 8192 && raw.codePointCount(0, raw.length()) > 8192) {
                partial = true;
                heading = window.tail = "";
                inside = section.isEmpty();
                matchedDepth = Integer.MAX_VALUE;
                theorem = false;
                continue;
            }
            String line = (page == 0 ? uncomment(raw) : raw).strip();
            if (page == 0 && raw.stripLeading().startsWith("%")) continue;
            if (draft) line = unescape(line);
            else if (page == 0 && !phrase.contains("&") && !phrase.contains("\\\\")) {
                line = LAYOUT.matcher(line).replaceAll("");
            }
            var title = HEADING.matcher(line);
            boolean headingLine = title.find();
            if (phrase.isEmpty()) {
                if (headingLine && !"title".equals(title.group(1))) headingLines++;
                if (THEOREM.matcher(line).find() || PLAIN.matcher(line).find()) statementLines++;
                continue;
            }
            if (headingLine) {
                theorem = false;
                heading = title.group(1) == null ? title.group(4) : title.group(2);
                int depth = title.group(1) == null ? title.group(3).length() : switch (title.group(1)) {
                    case "title" -> 0;
                    case "chapter" -> 1;
                    case "section" -> 2;
                    case "subsection" -> 3;
                    default -> 4;
                };
                if (depth <= matchedDepth) matchedDepth = fold(heading).contains(section) ? depth : Integer.MAX_VALUE;
                inside = matchedDepth < Integer.MAX_VALUE;
                window.tail = "";
            }
            if (THEOREM.matcher(line).find()) {
                theorem = true;
                window.tail = "";
            }
            boolean result = theorem || PLAIN.matcher(line).find();
            boolean ended = END.matcher(line).find();
            if (ended) theorem = false;
            if (line.isBlank() || type.equals("定理") && !result || type.equals("标题") && !headingLine
                    || !inside) {
                window.tail = "";
                continue;
            }
            int first = window.append(fold(line), number);
            if (first != 0) {
                String where = (page == 0 ? "源码" : "PDF 第 " + page + " 页 ")
                        + "第 " + (first == number ? "" : first + "–") + number + " 行";
                if (!heading.isBlank()) where += " · " + SearchDesk.label(heading);
                if (result) where += " · 定理或引理";
                boolean more = onHit.add(where, page, first, number);
                SearchDesk.checkCancelled();
                if (!more) return false;
            }
            if (headingLine || ended) window.tail = "";
        }
        return true;
    }

    // Keep only a possible prefix of the next hit and its source positions, even for many short formula rows.
    private final class Window {
        private final int[] origin = new int[phrase.length()];
        private String tail = "";

        int append(String row, int number) {
            if (row.isEmpty() || phrase.isEmpty()) {
                // Non-breaking spaces may leave a row empty only after folding.
                tail = "";
                return 0;
            }
            boolean space = !tail.isEmpty() && !tight(tail.codePointBefore(tail.length())) && !tight(row.codePointAt(0));
            String text = tail + (space ? " " : "") + row;
            int index = text.indexOf(phrase);
            int first = index < 0 ? 0 : index >= tail.length() ? number : origin[index];
            int offset = Math.max(0, text.length() - phrase.length() + 1);
            int kept = Math.max(0, tail.length() - offset);
            if (kept > 0) System.arraycopy(origin, offset, origin, 0, kept);
            tail = text.substring(offset);
            Arrays.fill(origin, kept, tail.length(), number);
            return first;
        }
    }

    private static boolean tight(int codePoint) {
        return Character.isIdeographic(codePoint) || "+-*/=<>≤≥≠≈±×÷∈∩∪_^()[]{}$".indexOf(codePoint) >= 0;
    }

    private static String fold(String text) {
        // Fold full-width ASCII, but don't identify superscripts with ordinary digits or change operators.
        String value = Normalizer.normalize(text, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
        var result = new StringBuilder(value.length());
        boolean space = false;
        for (int i = 0; i < value.length();) {
            int cp = value.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isSpaceChar(cp) || Character.isWhitespace(cp)) {
                space = true;
                continue;
            }
            if (cp >= 0xff01 && cp <= 0xff5e) cp -= 0xfee0;
            if (space && !result.isEmpty() && !tight(cp) && !tight(result.codePointBefore(result.length()))) {
                result.append(' ');
            }
            space = false;
            result.appendCodePoint(cp);
        }
        return result.toString();
    }

    private static String uncomment(String raw) {
        boolean escaped = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '%' && !escaped) return raw.substring(0, i);
            escaped = c == '\\' && !escaped;
        }
        return raw;
    }

    private static String unescape(String line) {
        return line.replace("\\#", "#").replace("\\$", "$").replace("\\%", "%").replace("\\&", "&")
                .replace("\\_", "_").replace("\\{", "{").replace("\\}", "}")
                .replace("\\textasciicircum{}", "^").replace("\\textasciitilde{}", "~")
                .replace("\\textbackslash{}", "\\");
    }
}
