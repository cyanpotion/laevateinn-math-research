package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioChatMarkdown.Inline;
import com.xenoamess.cyan_potion.laevateinn.StudioChatMarkdown.Span;
import org.junit.jupiter.api.Test;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.font.TextAttribute;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.StudioChatMarkdown.Style.*;
import static org.junit.jupiter.api.Assertions.*;

final class StudioMarkdownStylesTest {
    private static final FontRenderContext CONTEXT = new FontRenderContext(null, true, false);

    @Test void overlappingStylesAreIndependentOfTraversalOrderAndKeepTheBaseFace() {
        var spans = List.of(new Span(1, 7, STRONG), new Span(2, 6, EMPHASIS),
                new Span(2, 5, STRIKE), new Span(3, 6, LINK), new Span(4, 5, CODE));
        var base = new Font(Font.DIALOG, Font.PLAIN, 25);
        var value = new Inline("abcdefgh", spans);
        var runs = value.styled(base).getIterator();
        var reversed = new Inline(value.text(), spans.reversed()).styled(base).getIterator();
        for (int i = 0; i < value.text().length(); i++) {
            runs.setIndex(i);
            reversed.setIndex(i);
            assertEquals(runs.getAttributes(), reversed.getAttributes());
            var font = (Font) runs.getAttribute(TextAttribute.FONT);
            assertEquals(i >= 1 && i < 7 && i != 4, font.isBold());
            assertEquals(i >= 2 && i < 6, font.isItalic());
            assertEquals(i == 4 ? Font.MONOSPACED : base.getFamily(), font.getFamily());
            if (i != 4) assertEquals(base.getSize(), font.getSize());
            assertEquals(i == 4, runs.getAttribute(TextAttribute.BACKGROUND) != null);
            assertEquals(i >= 2 && i < 5, runs.getAttribute(TextAttribute.STRIKETHROUGH) != null);
            assertEquals(i >= 3 && i < 6, runs.getAttribute(TextAttribute.UNDERLINE) != null);
            assertEquals(i >= 3 && i < 6, runs.getAttribute(TextAttribute.FOREGROUND) != null);
        }
        var heading = new Inline("A", List.of(new Span(0, 1, EMPHASIS)));
        var font = heading.styled(base.deriveFont(Font.BOLD)).getIterator().getAttribute(TextAttribute.FONT);
        assertEquals(base.deriveFont(Font.BOLD | Font.ITALIC), font);
        assertEquals(new Span(1, 2, CODE), new Span(1, 2, true));
        assertEquals(new Span(1, 2, STRONG), new Span(1, 2, false));
    }

    @Test void headingsMarkersAndBlankCodeRowsHaveTheSameCopyOffsetsAtAnyWidth() {
        var empty = new StudioChatMarkdown(0);
        empty.finish();
        assertEquals(32, empty.height());
        assertEquals(0, empty.offsetAt(0, empty.height()));
        String formula = StudioChatMarkdown.math("2 \\times 3");
        assertEquals("2 × 3", formula);
        assertNull(StudioChatMarkdown.math("\\unknown{a}"));
        for (int width : List.of(1, 95, 460)) {
            var reply = new StudioChatMarkdown(width);
            reply.appendLine(CONTEXT, new Inline("问题"), 2, 2, null, false, 11);
            int heading = reply.height();
            reply.appendLine(CONTEXT, new Inline(formula), 0, 21, "2.", false, 9);
            if (width == 460) {
                assertEquals(3, reply.offsetAt(0, heading + 10));
                assertEquals(6 + formula.length(), reply.offsetAt(width, heading + 10));
            }
            reply.appendLine(CONTEXT, new Inline("  x**2"), 0, 10, "", true, 10);
            reply.appendLine(CONTEXT, new Inline(""), 0, 10, "", true, 0);
            reply.appendLine(CONTEXT, new Inline("  x"), 0, 10, "", true, 0);
            reply.finish();
            assertEquals("问题\n2. 2 × 3\n\n  x**2\n\n  x", text(reply));
        }
    }

    @Test void explicitContinuationStartsAtTheBodyOfAWideListMarker() {
        var reply = new StudioChatMarkdown(400);
        String marker = "123. [x]";
        var body = new Inline("相同正文");
        int left = 2 + StudioChatMarkdown.markerIndent(CONTEXT, marker);
        assertTrue(left > 2 + StudioChatMarkdown.markerIndent(CONTEXT, "•"));
        reply.appendLine(CONTEXT, body, 0, 2, marker, false, 0);
        int height = reply.height();
        reply.appendLine(CONTEXT, body, 0, left, null, false, 0);
        reply.finish();
        assertEquals(height * 2, reply.height());
        int[] pixels = render(reply, 400, 0, 0);
        for (int y = 0; y < height; y++) {
            assertArrayEquals(Arrays.copyOfRange(pixels, y * 400 + left, (y + 1) * 400),
                    Arrays.copyOfRange(pixels, (y + height) * 400 + left, (y + height + 1) * 400));
        }
    }

    @Test void wrappedCodeInsideBoldKeepsItsOwnMetricsAndSelectsWholeClusters() {
        String unit = "a\u0301👩‍🔬𝛼";
        String source = unit.repeat(8);
        var code = new Span(0, source.length(), CODE);
        var original = new Inline(source, List.of(code));
        var nested = new Inline(source, List.of(code, new Span(0, source.length(), STRONG)));
        assertEquals(original.preferredWidth(CONTEXT, false), nested.preferredWidth(CONTEXT, false));
        int width = 79;
        var a = new StudioChatMarkdown(width);
        var b = new StudioChatMarkdown(width);
        a.appendLine(CONTEXT, original, 0, 2, null, false, 0);
        b.appendLine(CONTEXT, nested, 0, 2, null, false, 0);
        a.finish();
        b.finish();
        assertArrayEquals(render(a, width, 0, 0), render(b, width, 0, 0));
        assertEquals(source, text(b));
        for (int y = 0; y < b.height(); y += 13) {
            for (int x = 0; x <= width; x += 3) {
                int offset = b.offsetAt(x, y) % unit.length();
                assertTrue(offset == 0 || offset == 2 || offset == 7, "Inside a grapheme at " + offset);
            }
        }
    }

    @Test void styledCellsKeepTabStopsAndParagraphsWhenStackedOrSelected() {
        String link = "参考 (https://example.invalid/" + "abc".repeat(9) + ")";
        var cell = new Inline(link, List.of(new Span(0, link.length(), LINK), new Span(0, 2, STRONG)));
        var table = new StudioChatTable(List.of(StudioChatTable.Align.LEFT, StudioChatTable.Align.RIGHT),
                List.of(List.of(new Inline("资料"), new Inline("页码")), List.of(cell, new Inline("23"))));
        for (int width : List.of(76, 440)) {
            var reply = new StudioChatMarkdown(width);
            reply.appendLine(CONTEXT, new Inline("前言"), 1, 2, null, false, 0);
            reply.appendTable(CONTEXT, table, 11);
            reply.appendLine(CONTEXT, new Inline("结论"), 0, 2, null, false, 7);
            reply.appendTable(CONTEXT, table);
            reply.finish();
            String cells = "资料\t页码\n" + link + "\t23";
            String expected = "前言\n\n" + cells + "\n结论\n" + cells;
            assertEquals(expected, text(reply));
            assertEquals(expected.length(), reply.offsetAt(width, reply.height() - 1));
            int start = expected.indexOf(link);
            assertFalse(Arrays.equals(render(reply, width, 0, 0), render(reply, width, start, start + link.length())));
            assertEquals(link, reply.slice(start, start + link.length()));
        }
    }

    private static String text(StudioChatMarkdown reply) {
        return reply.slice(0, reply.offsetAt(0, reply.height()));
    }

    private static int[] render(StudioChatMarkdown reply, int width, int start, int end) {
        var image = new BufferedImage(width, reply.height(), BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        try {
            reply.paint(g, 0, 0, start, end);
        } finally {
            g.dispose();
        }
        return image.getRGB(0, 0, width, reply.height(), null, 0, width);
    }
}
