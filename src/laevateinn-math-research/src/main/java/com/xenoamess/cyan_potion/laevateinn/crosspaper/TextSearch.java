package com.xenoamess.cyan_potion.laevateinn.crosspaper;

import com.xenoamess.cyan_potion.laevateinn.paperio.BookTextStripper;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.pdmodel.PDPage;

import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Streaming phrase lookup with shallow TeX structure. No macro expansion, includes or user regular expressions. */
final class TextSearch {
    private static final Pattern HEADING = Pattern.compile(
            "^\\\\(title|chapter|(?:sub){0,2}section)\\*?\\s*(?:\\[[^\\]]*+]\\s*)?\\{([^}]++)}"
            + "|^(#{1,6})\\s+(.++)");
    private static final Pattern THEOREM = Pattern.compile(
            "(?i)\\\\begin\\{(?:theorem|thm|lemma|lem|proposition|prop|corollary|cor)\\*?}");
    private static final Pattern END = Pattern.compile(
            "(?i)\\\\end\\{(?:theorem|thm|lemma|lem|proposition|prop|corollary|cor)\\*?}");
    private static final Pattern PLAIN = Pattern.compile(
            "(?i)^(?:(?:theorem|lemma|proposition|corollary)\\b|定理|引理|命题|推论)");
    private static final Pattern LAYOUT = Pattern.compile(
            "(?<!\\\\)&(?=\\s*[=+*/\\-<>≤≥≠≈±×÷∈∩∪])|\\\\\\\\(?:\\[[^\\]]*+])?$");
    private final String phrase, type, section;
    @FunctionalInterface
    interface LocatedHit {
        boolean add(String label, int page, int first, int last);
    }
    private final LocatedHit onHit;
    private final Window window;
    boolean partial;
    private int headingLines, statementLines;

    // Queries and hits are ephemeral. A discussion can use structural counts, never hit labels.
    static String outline(String source) {
        var scan = new TextSearch("", "全文", "", ignored -> false);
        scan.tex(source);
        if (scan.headingLines == 0 && scan.statementLines == 0) return "";
        return "识别到章节标题行 " + scan.headingLines + " 处，定理、引理、命题或推论的起始标记行 "
                + scan.statementLines + " 处。"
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
        this.window = new Window();
    }

    void tex(String source) {
        boolean draft = source.startsWith("% Research notes.");
        lines(source, 0, draft);
    }

    void pdf(byte[] bytes) throws IOException {
        partial |= scanPdf(bytes, 0, (content, page) -> lines(content, page, false));
    }

    static String readPage(byte[] bytes, int wanted) throws IOException {
        if (wanted < 1) throw new IOException();
        var selected = new StringBuilder();
        scanPdf(bytes, wanted, (content, page) -> {
            selected.append(content);
            return false;
        });
        return selected.toString();
    }

    // Reuse the search layout for an exact result, extracting only its page after validating the book.
    static List<String> readRows(byte[] bytes, int page, int first, int last) throws IOException {
        if (page < 1 || first < 1 || last < first) throw new IOException();
        var rows = new ArrayList<String>();
        scanPdf(bytes, page, (content, number) -> {
            var lines = content.lines().iterator();
            for (int i = 0; i < last && lines.hasNext(); i++) {
                SearchDesk.checkCancelled();
                String line = lines.next();
                if (i >= first - 1) rows.add(line);
            }
            return false;
        });
        if (rows.size() != last - first + 1) throw new IOException();
        return rows;
    }

    private static boolean scanPdf(byte[] bytes, int page, BiPredicate<String, Integer> visit) throws IOException {
        SearchDesk.checkCancelled();
        try {
            return PaperPdf.readBook(bytes, document -> {
                var pages = new Pages(visit);
                if (page != 0) {
                    if (page > document.getNumberOfPages()) throw new IOException();
                    pages.setStartPage(page);
                    pages.setEndPage(page);
                }
                pages.extract(document);
                SearchDesk.checkCancelled();
                if (pages.searchable == 0) throw new IOException();
                // PDFBox omits endPage for pages without a content stream.
                return pages.partial() || pages.searchable < (page == 0 ? document.getNumberOfPages() : 1);
            });
        } catch (IOException unavailable) {
            SearchDesk.checkCancelled();
            throw unavailable;
        }
    }

    private static final class Pages extends BookTextStripper {
        private final BiPredicate<String, Integer> visit;
        private int searchable;

        Pages(BiPredicate<String, Integer> visit) {
            this.visit = visit;
        }

        @Override protected void finishPage(PDPage page, String content) {
            if (content.isBlank()) return;
            searchable++;
            if (!visit.test(content, getCurrentPageNo())) setEndPage(getCurrentPageNo());
        }
    }

    private boolean lines(String source, int page, boolean draft) {
        String heading = "";
        window.reset();
        boolean theorem = false, inside = section.isEmpty();
        int number = 0, matchedDepth = Integer.MAX_VALUE;
        var rows = source.lines().iterator();
        while (rows.hasNext()) {
            SearchDesk.checkCancelled();
            number++;
            String raw = rows.next();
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
                window.reset();
            }
            if (THEOREM.matcher(line).find()) {
                theorem = true;
                window.reset();
            }
            boolean result = theorem || PLAIN.matcher(line).find();
            boolean ended = END.matcher(line).find();
            if (ended) theorem = false;
            if (line.isBlank() || type.equals("定理") && !result || type.equals("标题") && !headingLine
                    || !inside) {
                window.reset();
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
            if (headingLine || ended) window.reset();
        }
        return true;
    }

    // Carry a KMP prefix and a ring of source line numbers across wraps. No repeated copying
    // of a long query prefix when a formula is spread over many short lines.
    private final class Window {
        private final int[] fallback = new int[phrase.length()];
        private final int[] origin = new int[phrase.length()];
        private int next, matched, previous;

        Window() {
            for (int i = 1, k = 0; i < phrase.length(); i++) {
                checkProgress(i);
                while (k > 0 && phrase.charAt(i) != phrase.charAt(k)) k = fallback[k - 1];
                if (phrase.charAt(i) == phrase.charAt(k)) k++;
                fallback[i] = k;
            }
        }

        void reset() {
            matched = next = 0;
            previous = -1;
        }

        int append(String row, int number) {
            if (row.isEmpty()) {
                reset();
                return 0;
            }
            if (previous >= 0 && !tight(previous) && !tight(row.codePointAt(0))) accept(' ', number);
            int first = 0;
            for (int i = 0; i < row.length(); i++) {
                checkProgress(i);
                int start = accept(row.charAt(i), number);
                if (first == 0) first = start;
            }
            previous = row.codePointBefore(row.length());
            return first;
        }

        private int accept(char unit, int number) {
            origin[next] = number;
            if (++next == origin.length) next = 0;
            while (matched > 0 && phrase.charAt(matched) != unit) matched = fallback[matched - 1];
            if (phrase.charAt(matched) == unit) matched++;
            if (matched < phrase.length()) return 0;
            matched = fallback[matched - 1];
            return origin[next];
        }
    }

    private static void checkProgress(int offset) {
        if ((offset & 4095) == 0) SearchDesk.checkCancelled();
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
            checkProgress(i);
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
            checkProgress(i);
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
