package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioChatMarkdown.Inline;
import org.commonmark.ext.autolink.AutolinkExtension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.task.list.items.TaskListItemMarker;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.LinkReferenceDefinition;
import org.commonmark.node.ListBlock;
import org.commonmark.node.Node;
import org.commonmark.node.OrderedList;
import org.commonmark.node.Paragraph;
import org.commonmark.node.ThematicBreak;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;

import java.awt.font.FontRenderContext;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.StudioChatMarkdown.markerIndent;

/** Convert CommonMark blocks to the same local, selectable rows as the rest of the chat. */
final class StudioCommonMark {
    private static final Parser PARSER = Parser.builder()
            .includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES)
            .postProcessor(StudioCommonMark::checkDepth)
            .extensions(List.of(TablesExtension.create(), StrikethroughExtension.create(),
                    TaskListItemsExtension.create(), AutolinkExtension.create()))
            .build();

    private final FontRenderContext context;
    private final StudioMarkdownMath math;
    private final StudioChatMarkdown result;
    private int lastLine = -1;
    private int after;

    private StudioCommonMark(StudioCanvas canvas, StudioMarkdownMath math, int width) {
        context = canvas.g == null ? new FontRenderContext(null, true, false) : canvas.g.getFontRenderContext();
        this.math = math;
        result = new StudioChatMarkdown(width);
    }

    static StudioChatMarkdown layout(StudioCanvas c, String text, int width) {
        var math = StudioMarkdownMath.protect(text.replace("\r\n", "\n").replace('\r', '\n')
                .replace('\u2028', '\n').replace('\u2029', '\n'));
        var document = PARSER.parse(math.source());
        var layout = new StudioCommonMark(c, math, width);
        layout.blocks(document, 2, null);
        layout.result.finish();
        return layout.result;
    }

    // The task-list and autolink visitors also recurse. Check before either starts, so an
    // excessively nested message can be laid out in full by the transcript's fallback.
    private static Node checkDepth(Node root) {
        int depth = 0;
        for (Node node = root; node != null; ) {
            if (node.getFirstChild() != null) {
                if (++depth > 128) throw new IllegalArgumentException("Deeply nested Markdown");
                node = node.getFirstChild();
            } else {
                while (node != root && node.getNext() == null) {
                    node = node.getParent();
                    depth--;
                }
                node = node.getNext();
            }
        }
        return root;
    }

    private void blocks(Node parent, int indent, String marker) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNext()) {
            if (node instanceof TaskListItemMarker || node instanceof LinkReferenceDefinition) continue;
            switch (node) {
                case BlockQuote quote -> blocks(quote, indent, join(marker, "│"));
                case ListBlock list -> list(list, indent, marker);
                default -> leaf(node, indent, marker);
            }
            if (node.getNext() != null) indent += markerIndent(context, marker);
            marker = null;
        }
        // A list item or quotation can be empty, especially while the response is streaming.
        if (marker != null) line(new Inline(marker), 0, indent, null, false, gap(parent, 0));
    }

    private void list(ListBlock list, int indent, String outer) {
        var ordered = list instanceof OrderedList order ? order : null;
        int number = ordered == null ? 0 : ordered.getMarkerStartNumber();
        for (Node item = list.getFirstChild(); item != null; item = item.getNext()) {
            String label = ordered == null ? "•" : number++ + ordered.getMarkerDelimiter();
            if (item.getFirstChild() instanceof TaskListItemMarker task) {
                String box = task.isChecked() ? "[x]" : "[ ]";
                label = ordered == null ? box : join(label, box);
            }
            blocks(item, indent, join(outer, label));
            if (item.getNext() != null) indent += markerIndent(context, outer);
            outer = null;
        }
    }

    private static String join(String prefix, String label) {
        return prefix == null ? label : prefix + " " + label;
    }

    private int gap(Node node, int before) {
        int space = Math.max(before, after);
        var spans = node.getSourceSpans();
        if (!spans.isEmpty()) {
            if (lastLine >= 0 && spans.getFirst().getLineIndex() > lastLine + 1) space = 11;
            lastLine = spans.getLast().getLineIndex();
        }
        after = 0;
        return space;
    }

    private void leaf(Node node, int indent, String marker) {
        switch (node) {
            case Paragraph _, Heading _ -> {
                int heading = node instanceof Heading title ? title.getLevel() : 0;
                int space = gap(node, heading == 0 ? 0 : 9);
                var parts = StudioMarkdownInlines.lines(node, math);
                for (var part : parts) {
                    line(part, heading, indent, marker, false, space);
                    if (parts.size() > 1) indent += markerIndent(context, marker);
                    marker = null;
                    space = 0;
                }
                after = heading == 0 ? 0 : 3;
            }
            case FencedCodeBlock code -> literal(node, code.getLiteral(), indent, marker, true);
            case IndentedCodeBlock code -> literal(node, code.getLiteral(), indent, marker, true);
            case HtmlBlock html -> literal(node, html.getLiteral(), indent, marker, false);
            case ThematicBreak _ -> {
                line(new Inline("────────"), 0, indent, marker, false, gap(node, 7));
                after = 7;
            }
            case TableBlock table -> {
                int space = gap(node, 7);
                if (marker != null) {
                    line(new Inline(marker), 0, indent, null, false, space);
                    space = 7;
                }
                result.appendTable(context, StudioMarkdownTables.convert(table, math), space);
                after = 7;
            }
            default -> throw new IllegalArgumentException("Unsupported Markdown block");
        }
    }

    private void literal(Node node, String value, int indent, String marker, boolean code) {
        int space = gap(node, code ? 7 : 0);
        if (code) indent += 8;
        var lines = math.restore(value).replace("\t", "    ").lines().iterator();
        do {
            line(new Inline(lines.hasNext() ? lines.next() : ""), 0, indent, marker, code, space);
            if (lines.hasNext()) indent += markerIndent(context, marker);
            marker = null;
            space = 0;
        } while (lines.hasNext());
        after = code ? 7 : 0;
    }

    private void line(Inline text, int heading, int indent, String marker, boolean code, int gap) {
        if (marker != null && text.text().isEmpty()) {
            text = new Inline(marker);
            marker = null;
        }
        result.appendLine(context, text, heading, indent, marker, code, gap);
    }
}
