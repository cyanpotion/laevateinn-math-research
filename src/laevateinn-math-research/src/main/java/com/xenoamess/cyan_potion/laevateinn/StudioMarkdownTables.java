package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioChatMarkdown.Inline;
import com.xenoamess.cyan_potion.laevateinn.StudioChatMarkdown.Span;
import com.xenoamess.cyan_potion.laevateinn.StudioChatTable.Align;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TableBody;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TableHead;
import org.commonmark.ext.gfm.tables.TableRow;
import org.commonmark.node.Node;

import java.util.ArrayList;
import java.util.List;

/** Adapt a GFM table to the existing chat grid, including its selection and narrow-screen layout. */
final class StudioMarkdownTables {
    private StudioMarkdownTables() {}

    static StudioChatTable convert(Node tableBlock, StudioMarkdownMath math) {
        if (!(tableBlock instanceof TableBlock) || !(tableBlock.getFirstChild() instanceof TableHead head)
                || !(head.getFirstChild() instanceof TableRow header) || header.getNext() != null)
            throw new IllegalArgumentException("Missing table header");

        var columns = new ArrayList<Align>();
        for (Node node = header.getFirstChild(); node != null; node = node.getNext()) {
            if (!(node instanceof TableCell cell)) throw new IllegalArgumentException("Invalid header cell");
            columns.add(switch (cell.getAlignment()) {
                case CENTER -> Align.CENTER;
                case RIGHT -> Align.RIGHT;
                case null, default -> Align.LEFT;
            });
        }
        if (columns.isEmpty()) throw new IllegalArgumentException("Empty table header");
        var rows = new ArrayList<List<Inline>>();
        rows.add(row(header, columns.size(), math));
        Node body = head.getNext();
        if (body != null) {
            if (!(body instanceof TableBody) || body.getNext() != null)
                throw new IllegalArgumentException("Invalid table body");
            for (Node node = body.getFirstChild(); node != null; node = node.getNext())
                rows.add(row(node, columns.size(), math));
        }
        return new StudioChatTable(List.copyOf(columns), List.copyOf(rows));
    }

    private static List<Inline> row(Node row, int width, StudioMarkdownMath math) {
        if (!(row instanceof TableRow)) throw new IllegalArgumentException("Invalid table row");
        checkWidth(row, width, math.source());
        var cells = new ArrayList<Inline>(width);
        for (Node node = row.getFirstChild(); node != null; node = node.getNext()) {
            if (!(node instanceof TableCell)) throw new IllegalArgumentException("Invalid table cell");
            cells.add(join(StudioMarkdownInlines.lines(node, math)));
        }
        if (cells.size() != width) throw new IllegalArgumentException("Inconsistent table width");
        return List.copyOf(cells);
    }

    // CommonMark pads short rows but silently discards extra cells. Check the same protected
    // source the parser saw, ignoring the optional outer pipes and GFM's escaped pipes.
    private static void checkWidth(Node row, int width, String text) {
        var spans = row.getSourceSpans();
        if (spans.size() != 1) throw new IllegalArgumentException("Missing table row source");
        var source = spans.getFirst();
        int start = source.getInputIndex();
        if (start < 0 || source.getLength() > text.length() - start)
            throw new IllegalArgumentException("Invalid table row source");
        int end = start + source.getLength();
        while (start < end && padding(text.charAt(start))) start++;
        while (end > start && padding(text.charAt(end - 1))) end--;
        if (start < end && text.charAt(start) == '|') start++;
        int fields = 1;
        for (int i = start; i < end - 1; i++) {
            if (text.charAt(i) == '|' && (i == start || text.charAt(i - 1) != '\\')) fields++;
        }
        if (fields > width) throw new IllegalArgumentException("Extra table columns");
    }

    private static boolean padding(char c) {
        return c == ' ' || c == '\t';
    }

    private static Inline join(List<Inline> lines) {
        if (lines.size() == 1) return lines.getFirst();
        var text = new StringBuilder();
        var spans = new ArrayList<Span>();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) text.append(' ');
            int offset = text.length();
            var line = lines.get(i);
            text.append(line.text());
            for (var span : line.spans())
                spans.add(new Span(offset + span.from(), offset + span.to(), span.style()));
        }
        return new Inline(text.toString(), List.copyOf(spans));
    }
}
