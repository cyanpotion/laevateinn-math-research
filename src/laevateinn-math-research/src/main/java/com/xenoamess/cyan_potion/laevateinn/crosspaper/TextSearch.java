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
import java.util.Locale;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Literal line lookup, with shallow TeX structure. No macro expansion, includes or regular expressions from users. */
final class TextSearch {
    private static final Pattern HEADING = Pattern.compile(
            "^\\\\(?:title|chapter|(?:sub){0,2}section)\\*?\\s*\\{([^}]{1,256})}|^#{1,6}\\s+(.{1,256})");
    private static final Pattern THEOREM = Pattern.compile(
            "(?i)\\\\begin\\{(?:theorem|thm|lemma|lem|proposition|prop|corollary|cor)\\*?}");
    private static final Pattern END = Pattern.compile(
            "(?i)\\\\end\\{(?:theorem|thm|lemma|lem|proposition|prop|corollary|cor)\\*?}");
    private static final Pattern PLAIN = Pattern.compile(
            "(?i)^(?:(?:theorem|lemma|proposition|corollary)\\b|定理|引理|命题|推论)");
    private static final Pattern SPACES = Pattern.compile("\\s+");
    private final String phrase, type, section;
    private final Predicate<String> onHit;
    boolean partial;

    TextSearch(String phrase, String type, String section, Predicate<String> onHit) {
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
        PaperPdf.validate(bytes);
        try (var buffer = new RandomAccessReadBuffer(bytes);
             var document = new PDFParser(buffer).parse(false)) {
            var pages = new Pages();
            pages.setEndPage(60);
            pages.setShouldSeparateByBeads(false);
            pages.writeText(document, pages.text);
            if (!pages.searchable) throw new IOException();
            partial |= document.getNumberOfPages() > 60;
        } catch (RuntimeException malformed) {
            throw new IOException("PDF 文本层无法读取");
        }
    }

    private final class Pages extends PDFTextStripper {
        private final StringWriter text = new StringWriter();
        private int total;
        private boolean searchable;

        @Override protected void processTextPosition(TextPosition position) {
            total += Math.max(1, position.getUnicode() == null ? 1 : position.getUnicode().length());
            if (total > 500_000 || Thread.currentThread().isInterrupted()) throw new IllegalArgumentException();
            super.processTextPosition(position);
        }

        @Override protected void endPage(PDPage page) throws IOException {
            super.endPage(page);
            String content = text.toString();
            text.getBuffer().setLength(0);
            if (content.isBlank()) {
                partial = true;
                return;
            }
            searchable = true;
            if (!lines(content, getCurrentPageNo(), false)) setEndPage(getCurrentPageNo());
        }
    }

    private boolean lines(String source, int page, boolean draft) {
        String heading = "", tail = "";
        boolean theorem = false;
        int number = 0, previous = 0;
        var rows = source.lines().iterator();
        while (rows.hasNext()) {
            number++;
            String raw = rows.next();
            if (raw.length() > 8192) {
                partial = true;
                heading = tail = "";
                theorem = false;
                continue;
            }
            String line = (page == 0 ? uncomment(raw) : raw).strip();
            if (draft) line = unescape(line);
            var title = HEADING.matcher(line);
            boolean headingLine = title.find();
            if (headingLine) {
                theorem = false;
                heading = title.group(1) == null ? title.group(2) : title.group(1);
                tail = "";
            }
            if (THEOREM.matcher(line).find()) {
                theorem = true;
                tail = "";
            }
            boolean result = theorem || PLAIN.matcher(line).find();
            if (END.matcher(line).find()) theorem = false;
            if (line.isBlank() || type.equals("定理") && !result || type.equals("标题") && !headingLine
                    || !section.isEmpty() && !fold(heading).contains(section)) {
                tail = "";
                continue;
            }
            String value = fold(line);
            boolean match = value.contains(phrase);
            if (match || !tail.isEmpty() && (tail + " " + value).contains(phrase)) {
                String where = (page == 0 ? "源码" : "PDF 第 " + page + " 页 ")
                        + "第 " + (match ? "" : previous + "–") + number + " 行";
                if (!heading.isBlank()) where += " · " + SearchDesk.label(heading);
                if (result) where += " · 定理或引理";
                if (!onHit.test(where)) return false;
            }
            tail = value.substring(Math.max(0, value.length() - phrase.length() + 1));
            previous = number;
        }
        return true;
    }

    private static String fold(String text) {
        return SPACES.matcher(text.strip()).replaceAll(" ").toLowerCase(Locale.ROOT);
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
