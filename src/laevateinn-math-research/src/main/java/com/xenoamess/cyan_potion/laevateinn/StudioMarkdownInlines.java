package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioChatMarkdown.Inline;
import com.xenoamess.cyan_potion.laevateinn.StudioChatMarkdown.Span;
import com.xenoamess.cyan_potion.laevateinn.StudioChatMarkdown.Style;
import org.commonmark.ext.gfm.strikethrough.Strikethrough;
import org.commonmark.node.Code;
import org.commonmark.node.Emphasis;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.StrongEmphasis;
import org.commonmark.node.Text;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Flatten CommonMark inlines into display text and line-local UTF-16 ranges. No target is opened. */
final class StudioMarkdownInlines {
    private static final Style[] STYLES = Style.values();
    private record Label(int line, int offset) {}

    private final StudioMarkdownMath math;
    private final List<Inline> lines = new ArrayList<>();
    private final StringBuilder text = new StringBuilder();
    private final List<Span> spans = new ArrayList<>();
    private final int[] depth = new int[STYLES.length], start = new int[STYLES.length];
    private final ArrayDeque<Label> labels = new ArrayDeque<>();

    private StudioMarkdownInlines(StudioMarkdownMath math) { this.math = math; }

    static List<Inline> lines(Node parent, StudioMarkdownMath math) {
        var out = new StudioMarkdownInlines(math);
        // Walk the parent links instead of recursing through arbitrarily deep emphasis or image labels.
        for (Node node = parent.getFirstChild(); node != null; ) {
            out.enter(node);
            if (node.getFirstChild() != null) {
                node = node.getFirstChild();
                continue;
            }
            out.leave(node);
            while (node.getNext() == null && node.getParent() != parent) {
                node = node.getParent();
                out.leave(node);
            }
            node = node.getNext();
        }
        out.finishLine();
        return List.copyOf(out.lines);
    }

    private static Style style(Node node) {
        return switch (node) {
            case StrongEmphasis _ -> Style.STRONG;
            case Emphasis _ -> Style.EMPHASIS;
            case Strikethrough _ -> Style.STRIKE;
            case Link _, Image _ -> Style.LINK;
            case Code _ -> Style.CODE;
            default -> null;
        };
    }

    private void enter(Node node) {
        var style = style(node);
        if (style != null && depth[style.ordinal()]++ == 0) start[style.ordinal()] = text.length();
        switch (node) {
            case Text value -> {
                // An autolink's label is the address. Dollar signs in it must not turn into formulae.
                String literal = value.getLiteral();
                boolean address = value.getParent() instanceof Link link && autolink(link);
                append(address ? math.restore(literal) : math.display(literal));
            }
            case Code code -> append(math.restore(code.getLiteral()));
            case HtmlInline html -> append(math.restore(html.getLiteral()));
            case Link _, Image _ -> labels.push(new Label(lines.size(), text.length()));
            case SoftLineBreak _, HardLineBreak _ -> finishLine();
            default -> { } // Structural nodes and task-list markers belong to the block renderer.
        }
    }

    private static boolean autolink(Link link) {
        return link.getFirstChild() == link.getLastChild() && link.getFirstChild() instanceof Text label
                && label.getLiteral().equals(link.getDestination());
    }

    private void leave(Node node) {
        if (node instanceof Link link) destination(link.getDestination(), autolink(link));
        if (node instanceof Image image) destination(image.getDestination(), false);
        var style = style(node);
        if (style != null && --depth[style.ordinal()] == 0) endSpan(style);
    }

    private void destination(String raw, boolean autolink) {
        var label = labels.pop();
        if (raw == null || raw.isEmpty()) return;
        String target = autolink ? math.restore(raw) : math.destination(raw);
        if (label.line() == lines.size()) {
            if (label.offset() == text.length()) {
                append(target);
                return;
            }
            // Comparing lengths first avoids copying every nested image caption into each outer one.
            int length = text.length() - label.offset();
            if (target.length() == length && target.equals(text.substring(label.offset()))) return;
            if (target.length() == length + 7 && target.startsWith("mailto:")
                    && target.endsWith(text.substring(label.offset()))) return;
        }
        append(" (" + target + ")");
    }

    private void append(String value) {
        // A literal HTML tag or restored formula can itself span multiple lines.
        int from = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '\n' && c != '\r' && c != '\u2028' && c != '\u2029') continue;
            text.append(value, from, i);
            finishLine();
            if (c == '\r' && i + 1 < value.length() && value.charAt(i + 1) == '\n') i++;
            from = i + 1;
        }
        text.append(value, from, value.length());
    }

    private void endSpan(Style style) {
        int from = start[style.ordinal()];
        if (from < text.length()) spans.add(new Span(from, text.length(), style));
    }

    private void finishLine() {
        for (var style : STYLES) {
            if (depth[style.ordinal()] > 0) endSpan(style);
            start[style.ordinal()] = 0;
        }
        lines.add(new Inline(text.toString(), List.copyOf(spans)));
        text.setLength(0);
        spans.clear();
    }
}
