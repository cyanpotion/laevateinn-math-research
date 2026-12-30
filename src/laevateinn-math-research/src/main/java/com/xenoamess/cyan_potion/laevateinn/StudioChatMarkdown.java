package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.font.FontRenderContext;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.awt.font.TextMeasurer;
import java.text.AttributedString;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** A measured chat message. Only text is drawn, including links, HTML and simple mathematical symbols. */
final class StudioChatMarkdown {
    private static final Color INK = new Color(0x143e37), MARK = new Color(0x8b5b1b);
    private static final Color CODE_PAPER = new Color(0xe5eadc), CODE_INK = new Color(0x174e48);
    private static final Color CODE_EDGE = new Color(0x93ac94), LINK_INK = new Color(0x126375);
    private static final Color HIGHLIGHT = new Color(0x58219d85, true);
    private static final Font BODY = face(), STRONG = BODY.deriveFont(Font.BOLD);
    private static final Font FALLBACK_BOLD = new Font(Font.DIALOG, Font.BOLD, 21);
    private static final Font MONO = new Font(Font.MONOSPACED, Font.PLAIN, 19);
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\h+");
    private static final Pattern ITEM = Pattern.compile("^([-+*]|[0-9]{1,9}[.)])\\h+");
    private static final Pattern FENCE = Pattern.compile("^(`{3,}|~{3,})");

    private static Font face() {
        for (var name : List.of("Microsoft YaHei", "Noto Sans CJK SC")) {
            var font = new Font(name, Font.PLAIN, 21);
            if (!font.getFamily().equals(Font.DIALOG) && font.canDisplay('博')) return font;
        }
        return new Font(Font.DIALOG, Font.PLAIN, 21);
    }

    private record Row(int top, int height, int baseline, int left, TextLayout label, TextLayout line, boolean block,
                       int offset, StudioChatTable.Band table) {
        int labelOffset() { return offset - 1 - label.getCharacterCount(); }
        float labelLeft() { return left - 9 - label.getAdvance(); }
    }

    private final List<Row> rows = new ArrayList<>();
    // Row offsets refer to the displayed text, before wrapping and after Markdown reduction.
    private final StringBuilder plainText = new StringBuilder();
    private boolean paragraphBreak;
    private final int width;
    private int height;

    static StudioChatMarkdown layout(StudioCanvas c, String text, int width) {
        var context = c.g == null ? new FontRenderContext(null, true, false) : c.g.getFontRenderContext();
        return new StudioChatMarkdown(context, text, Math.max(1, width));
    }

    int height() { return height; }

    StudioChatMarkdown(int width) {
        this.width = Math.max(1, width);
    }

    private static Font headingFont(int level) {
        return switch (level) {
            case 1 -> BODY.deriveFont(Font.BOLD, 27f);
            case 2 -> BODY.deriveFont(Font.BOLD, 25f);
            case 3, 4, 5, 6 -> BODY.deriveFont(Font.BOLD, 23f);
            default -> BODY;
        };
    }

    // Indentation and gaps are in pixels. Only paragraph gaps add a second newline when copying.
    void appendLine(FontRenderContext context, Inline inline, int heading, int indent, String marker,
                    boolean code, int gap) {
        if (!rows.isEmpty()) height += Math.max(0, gap);
        paragraphBreak = gap >= 10;
        add(context, inline, code ? MONO : headingFont(heading), Math.max(0, indent),
                marker == null || marker.isEmpty() ? null : marker, code);
    }

    void appendTable(FontRenderContext context, StudioChatTable table) {
        appendTable(context, table, 7);
    }

    void appendTable(FontRenderContext context, StudioChatTable table, int gap) {
        if (!rows.isEmpty()) height += Math.max(7, gap);
        if (gap >= 10) paragraphBreak = true;
        beginLine();
        for (var band : table.layout(context, width, plainText)) {
            rows.add(new Row(height, band.height(), 0, 0, null, null, false, 0, band));
            height += band.height();
        }
    }

    void finish() {
        height = Math.max(height, 32);
    }

    private StudioChatMarkdown(FontRenderContext context, String text, int width) {
        this(width);
        String fence = null;
        int gap = 0;
        var lines = text.replace('\u2028', '\n').replace('\u2029', '\n').replace("\t", "    ").lines().toList();
        for (int i = 0; i < lines.size(); i++) {
            String raw = lines.get(i);
            String line = raw.strip();
            if (fence != null) {
                if (line.startsWith(fence) && line.chars().distinct().count() == 1) {
                    fence = null;
                    gap = 7;
                } else {
                    add(context, new Inline(raw), MONO, 10, null, true);
                }
                continue;
            }
            if (line.isEmpty()) {
                paragraphBreak = true;
                gap = 11;
                continue;
            }
            var open = FENCE.matcher(line);
            // Backticks in the rest of the line rule out a backtick fence (e.g. ```x```).
            if (open.find() && (line.charAt(0) == '~' || line.indexOf('`', open.end()) < 0)) {
                fence = open.group();
                if (!rows.isEmpty()) height += Math.max(7, gap);
                gap = 0;
                continue;
            }
            if (line.equals("$$") || line.equals("\\[")) {
                String end = line.equals("$$") ? "$$" : "\\]";
                var block = new ArrayList<String>();
                block.add(raw);
                while (i + 1 < lines.size()) {
                    String part = lines.get(++i);
                    block.add(part);
                    String trimmed = part.stripTrailing();
                    if (trimmed.endsWith(end) && !escaped(trimmed, trimmed.length() - end.length())) break;
                }
                if (!rows.isEmpty()) height += gap;
                gap = 0;
                // Only reduce an entire one-line formula. A matrix or a streaming fragment stays literal.
                String display = block.size() == 3 && block.getLast().strip().equals(end)
                        ? math(block.get(1)) : null;
                if (display != null) add(context, new Inline(display), BODY, 2, null, false);
                else for (String part : block) add(context, new Inline(part), BODY, 2, null, false);
                continue;
            }
            var table = StudioChatTable.parse(lines, i);
            if (table != null) {
                appendTable(context, table, gap);
                i += table.rows().size(); // The delimiter takes one more source line.
                gap = 7;
                continue;
            }
            var heading = HEADING.matcher(line);
            var item = ITEM.matcher(line);
            Font font = BODY;
            String label = null;
            int left = 2;
            if (heading.find()) {
                font = headingFont(heading.group(1).length());
                gap = Math.max(9, gap);
                line = line.substring(heading.end());
            } else if (item.find()) {
                String marker = item.group(1);
                label = marker.length() == 1 ? "•" : marker;
                int indent = Math.min(4, (raw.length() - raw.stripLeading().length()) / 2);
                left += 19 * indent;
                line = line.substring(item.end());
            }
            if (!rows.isEmpty()) height += gap;
            gap = font == BODY ? 0 : 3;
            add(context, inline(line), font, left, label, false);
        }
        finish();
    }

    private void beginLine() {
        if (!rows.isEmpty()) plainText.append(paragraphBreak ? "\n\n" : "\n");
        paragraphBreak = false;
    }

    StudioChatMarkdown(FontRenderContext context, Inline content, int width, boolean header, StudioChatTable.Align align) {
        this(width);
        add(context, content, header ? STRONG : BODY, 2, null, false, align);
    }

    private void add(FontRenderContext context, Inline inline, Font font, int indent, String marker, boolean block) {
        add(context, inline, font, indent, marker, block, StudioChatTable.Align.LEFT);
    }

    static int markerIndent(FontRenderContext context, String marker) {
        return marker == null || marker.isEmpty() ? 0 : markerIndent(new TextLayout(marker, STRONG, context));
    }

    private static int markerIndent(TextLayout label) {
        return Math.max(23, (int) Math.ceil(label.getAdvance()) + 9);
    }

    // Match the same font runs for wrapping and painting. Keep grapheme clusters intact even
    // when an overlong word is the first thing on the line, and always consume at least one.
    private void add(FontRenderContext context, Inline inline, Font font, int indent, String marker, boolean block,
                     StudioChatTable.Align align) {
        String text = inline.text;
        beginLine();
        if (text.isEmpty()) {
            if (block) rows.add(new Row(height, 30, 0, indent, null, null, true, plainText.length(), null));
            height += block ? 30 : 32;
            return;
        }
        TextLayout label = null;
        if (marker != null) {
            label = new TextLayout(marker, STRONG, context);
            indent += markerIndent(label);
            plainText.append(marker).append(' ');
        }
        int offset = plainText.length();
        plainText.append(text);
        int left = Math.min(indent, Math.max(0, width - 24));
        int available = Math.max(1, width - left - (block ? 10 : 2));
        var measure = new TextMeasurer(inline.styled(font).getIterator(), context);
        var clusters = BreakIterator.getCharacterInstance(Locale.ROOT);
        clusters.setText(text);
        var words = BreakIterator.getLineInstance(Locale.CHINESE);
        words.setText(text);
        int last = 0, next = words.next();
        for (int start = 0; start < text.length();) {
            int end = measure.getLineBreakIndex(start, available);
            if (!clusters.isBoundary(end)) end = clusters.preceding(end);
            if (end <= start) end = clusters.following(start);
            while (next != BreakIterator.DONE && next <= end) {
                last = next;
                next = words.next();
            }
            if (!block && last > start && last < end && clusters.isBoundary(last)) end = last;
            if (!block && end < text.length()) {
                // Move the closing phrase only if its styled runs fit in the existing last row.
                int split = StudioOpeningPages.keepClosingPhrase(text, start, end);
                if (split < end && clusters.isBoundary(split)
                        && measure.getLineBreakIndex(split, available) == text.length()) end = split;
            }
            var line = measure.getLayout(start, end);
            int h = Math.max(block ? 30 : 32, (int) Math.ceil(line.getAscent() + line.getDescent()) + 6);
            int baseline = height + Math.round((h + line.getAscent() - line.getDescent()) / 2);
            int spare = align == StudioChatTable.Align.LEFT ? 0
                    : Math.max(0, available - (int) Math.ceil(line.getVisibleAdvance()));
            int x = left + (align == StudioChatTable.Align.CENTER ? spare / 2 : spare);
            rows.add(new Row(height, h, baseline, x, label, line, block, offset + start, null));
            label = null;
            height += h;
            start = end;
            if (!block) while (start < text.length() && text.charAt(start) == ' ') start++;
        }
    }

    String slice(int start, int end) { return plainText.substring(start, end); }

    private int firstRow(int y) {
        int first = 0, limit = rows.size();
        while (first < limit) {
            int mid = (first + limit) >>> 1;
            var row = rows.get(mid);
            if (row.top + row.height <= y) first = mid + 1;
            else limit = mid;
        }
        return first;
    }

    int offsetAt(int x, int y) {
        if (y < 0) return 0;
        int i = firstRow(y);
        if (i == rows.size()) return plainText.length();
        var row = rows.get(i);
        if (row.table != null) return row.table.offsetAt(x, y - row.top);
        if (row.label != null && x < row.left - 4) {
            return row.labelOffset() + row.label.hitTestChar(x - row.labelLeft(), 0).getInsertionIndex();
        }
        if (row.line == null) return row.offset;
        int hit = row.line.hitTestChar(x - row.left, 0).getInsertionIndex();
        var clusters = BreakIterator.getCharacterInstance(Locale.ROOT);
        clusters.setText(plainText.substring(row.offset, row.offset + row.line.getCharacterCount()));
        return row.offset + (clusters.isBoundary(hit) ? hit : clusters.preceding(hit));
    }

    void paint(StudioCanvas c, int x, int y) {
        paint(c, x, y, 0, 0);
    }

    void paint(StudioCanvas c, int x, int y, int start, int end) {
        var g = (Graphics2D) c.g.create();
        try {
            g.clipRect(0, 0, c.frame.getWidth(), c.frame.getHeight());
            paint(g, x, y, start, end);
        } finally {
            g.dispose();
        }
    }

    void paint(Graphics2D parent, int x, int y, int start, int end) {
        var g = (Graphics2D) parent.create();
        try {
            g.translate(x, y);
            g.clipRect(0, 0, width, height);
            var view = g.getClipBounds();
            if (view.isEmpty()) return;
            for (int i = firstRow(view.y); i < rows.size(); i++) {
                var row = rows.get(i);
                if (row.top >= view.y + view.height) break;
                if (row.table != null) {
                    row.table.paint(g, row.top, start, end);
                    continue;
                }
                if (row.block) {
                    g.setColor(CODE_PAPER);
                    g.fillRect(0, row.top, width, row.height);
                    g.setColor(CODE_EDGE);
                    g.fillRect(0, row.top, 3, row.height);
                }
                if (row.label != null) {
                    g.setColor(MARK);
                    row.label.draw(g, row.labelLeft(), row.baseline);
                }
                g.setColor(row.block ? CODE_INK : INK);
                if (row.line != null) row.line.draw(g, row.left, row.baseline);
                // Inline code supplies an opaque background. Tint it together with the other runs.
                if (start < end) {
                    g.setColor(HIGHLIGHT);
                    if (row.label != null) {
                        highlight(g, row.label, row.labelLeft(), row.baseline, row.labelOffset(), start, end);
                        if (start < row.offset && end >= row.offset) {
                            g.fillRect(row.left - 9, row.top + 3, 9, row.height - 6);
                        }
                    }
                    if (row.line != null) highlight(g, row.line, row.left, row.baseline, row.offset, start, end);
                    int next = row.offset + (row.line == null ? 0 : row.line.getCharacterCount());
                    if (start <= next && next < end && plainText.charAt(next) == '\n') {
                        int right = row.left + (row.line == null ? 0 : Math.round(row.line.getAdvance()));
                        g.fillRect(right, row.top + 3, 6, row.height - 6);
                    }
                }
            }
        } finally {
            g.dispose();
        }
    }

    private static void highlight(Graphics2D g, TextLayout line, float x, int y, int offset, int start, int end) {
        int from = Math.max(0, start - offset), to = Math.min(line.getCharacterCount(), end - offset);
        if (from >= to) return;
        g.translate(x, y);
        g.fill(line.getLogicalHighlightShape(from, to));
        g.translate(-x, -y);
    }

    enum Style { STRONG, EMPHASIS, STRIKE, LINK, CODE }

    record Span(int from, int to, Style style) {
        Span(int from, int to, boolean code) {
            this(from, to, code ? Style.CODE : Style.STRONG);
        }
    }

    record Inline(String text, List<Span> spans) {
        Inline(String text) { this(text, List.of()); }

        int preferredWidth(FontRenderContext context, boolean header) {
            if (text.isEmpty()) return 0;
            var line = new TextLayout(styled(header ? STRONG : BODY).getIterator(), context);
            return (int) Math.ceil(line.getAdvance()) + 4;
        }

        AttributedString styled(Font font) {
            if (text.isEmpty()) return new AttributedString(text);
            var result = StudioCard.styled(font, text);
            for (var span : spans) {
                if (span.from == span.to) continue;
                switch (span.style) {
                    case STRONG -> result.addAttribute(TextAttribute.WEIGHT, TextAttribute.WEIGHT_BOLD, span.from, span.to);
                    case EMPHASIS -> result.addAttribute(TextAttribute.POSTURE, TextAttribute.POSTURE_OBLIQUE, span.from, span.to);
                    case STRIKE -> result.addAttribute(TextAttribute.STRIKETHROUGH, TextAttribute.STRIKETHROUGH_ON, span.from, span.to);
                    case LINK -> result.addAttribute(TextAttribute.UNDERLINE, TextAttribute.UNDERLINE_ON, span.from, span.to);
                    case CODE -> result.addAttribute(TextAttribute.BACKGROUND, CODE_PAPER, span.from, span.to);
                }
            }
            if (spans.isEmpty()) return result;
            // FONT overrides WEIGHT and POSTURE in Java2D. Combine the decorations per run so
            // nested spans can arrive in either order without replacing the heading or fallback face.
            var runs = result.getIterator();
            for (int from = 0; from < text.length();) {
                runs.setIndex(from);
                int to = runs.getRunLimit();
                boolean code = runs.getAttribute(TextAttribute.BACKGROUND) != null;
                boolean link = runs.getAttribute(TextAttribute.UNDERLINE) != null;
                Font base = code ? MONO : (Font) runs.getAttribute(TextAttribute.FONT);
                int style = base.getStyle();
                // The legacy renderer keeps code at its normal fixed pitch even inside bold text.
                if (!code && runs.getAttribute(TextAttribute.WEIGHT) != null) style |= Font.BOLD;
                if (runs.getAttribute(TextAttribute.POSTURE) != null) style |= Font.ITALIC;
                if (code || style != base.getStyle()) {
                    result.addAttribute(TextAttribute.FONT, base.deriveFont(style), from, to);
                }
                if (link || code) result.addAttribute(TextAttribute.FOREGROUND, link ? LINK_INK : CODE_INK, from, to);
                from = to;
            }
            return result;
        }
    }

    static String math(String source) {
        String display = StudioChatMath.display(source);
        if (display == null || BODY.canDisplayUpTo(display) < 0) return display;
        return display.codePoints().allMatch(cp -> BODY.canDisplay(cp) || FALLBACK_BOLD.canDisplay(cp)) ? display : null;
    }

    private static boolean escaped(String line, int index) {
        int before = index;
        while (before > 0 && line.charAt(before - 1) == '\\') before--;
        return (index - before) % 2 != 0;
    }

    static int closing(String line, int start, String delimiter) {
        for (int i = line.indexOf(delimiter, start); i >= 0; i = line.indexOf(delimiter, i + 1)) {
            if (!escaped(line, i)) return i;
        }
        return -1;
    }

    // Inline code closes on a whole run of the same length, even when it contains longer runs.
    static int closingCode(String line, int start, int length) {
        for (int i = line.indexOf('`', start); i >= 0; i = line.indexOf('`', i)) {
            int first = i++;
            while (i < line.length() && line.charAt(i) == '`') i++;
            if (i - first == length) return first;
        }
        return -1;
    }

    // Parse one line at a time. Open bold and code spans extend through the current streaming
    // fragment. There is no global cache that could retain a discarded conversation.
    static Inline inline(String line) {
        var spans = new ArrayList<Span>();
        var out = new StringBuilder(line.length());
        String bold = null;
        int from = 0;
        for (int i = 0; i < line.length();) {
            char ch = line.charAt(i);
            if (ch == '`') {
                int start = i;
                while (i < line.length() && line.charAt(i) == '`') i++;
                int length = i - start;
                int end = closingCode(line, i, length);
                int stop = end < 0 ? line.length() : end;
                if (i < stop) {
                    int offset = out.length();
                    if (bold != null && from < offset) spans.add(new Span(from, offset, false));
                    out.append(line, i, stop);
                    spans.add(new Span(offset, out.length(), true));
                    from = out.length();
                }
                i = end < 0 ? stop : stop + length;
                continue;
            }
            // A pair is literal. Only an unpaired backslash can open math or escape a marker.
            if (line.startsWith("\\\\", i)) {
                out.append("\\\\");
                i += 2;
                continue;
            }
            if (ch == '$' || line.startsWith("\\(", i) || line.startsWith("\\[", i)) {
                String close = ch == '$' ? line.startsWith("$$", i) ? "$$" : "$"
                        : line.charAt(i + 1) == '(' ? "\\)" : "\\]";
                int start = i + close.length();
                int end = closing(line, start, close);
                int stop = end < 0 ? line.length() : end + close.length();
                boolean joined = ch == '$' && (i > 0 && line.charAt(i - 1) == '$' && !escaped(line, i - 1)
                        || stop < line.length() && line.charAt(stop) == '$');
                // A currency range like "$20 to $30" is not an equation.
                boolean price = close.equals("$") && stop < line.length() && Character.isDigit(line.charAt(stop));
                String display = end < 0 || joined || price ? null : math(line.substring(start, end));
                if (display == null) out.append(line, i, stop);
                else out.append(display);
                i = stop;
                continue;
            }
            if (ch == '\\' && i + 1 < line.length() && "*_`$".indexOf(line.charAt(i + 1)) >= 0) {
                out.append(line.charAt(i + 1));
                i += 2;
                continue;
            }
            if (ch == '*' || ch == '_') {
                String marker = ch == '*' ? "**" : "__";
                if (line.startsWith(marker, i)) {
                    if (bold == null && (i == 0 || i + 2 == line.length()
                            || !asciiWord(line.charAt(i - 1)) || !asciiWord(line.charAt(i + 2)))) {
                        bold = marker;
                        from = out.length();
                        i += 2;
                        continue;
                    } else if (marker.equals(bold)) {
                        if (from < out.length()) spans.add(new Span(from, out.length(), false));
                        bold = null;
                        i += 2;
                        continue;
                    }
                }
                if (i + 1 == line.length() && (marker.equals(bold)
                        || ch == '*' && (i == 0 || !asciiWord(line.charAt(i - 1))))) break;
            }
            out.append(ch);
            i++;
        }
        if (bold != null && from < out.length()) spans.add(new Span(from, out.length(), false));
        return new Inline(out.toString(), spans);
    }

    private static boolean asciiWord(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9';
    }
}
