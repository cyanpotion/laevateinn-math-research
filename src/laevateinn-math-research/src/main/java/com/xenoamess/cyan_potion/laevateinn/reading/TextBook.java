package com.xenoamess.cyan_potion.laevateinn.reading;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;

import java.awt.Color;
import java.awt.Font;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.text.AttributedString;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Reflow the text once at a stable page size. Only the requested page is rasterized. */
final class TextBook {
    private static final int WIDTH = 900, HEIGHT = 1200, MARGIN = 60, ROWS = 26;
    private static final Font FONT = new Font(Font.SERIF, Font.PLAIN, 26);
    private static final FontRenderContext CONTEXT = new FontRenderContext(null, true, true);

    private TextBook() {}

    static int byteBudget() {
        // Leave room for UTF-16, line offsets and parser buffers on a small desktop heap.
        return Math.min(16 * 1024 * 1024, PaperPdf.bookByteBudget() / 32);
    }

    static BookReader layout(String text) throws IOException {
        var rows = new ArrayList<String>();
        for (var lines = text.lines().iterator(); lines.hasNext();) {
            BookReader.checkInterrupted();
            String line = lines.next();
            if (line.isBlank()) {
                if (!rows.isEmpty() && !rows.getLast().isEmpty()) rows.add("");
            } else {
                wrap(rows, line.replace('\t', ' '));
            }
        }
        if (rows.isEmpty()) throw new IOException("No readable text.");
        if (rows.getLast().isEmpty()) rows.removeLast();
        return new BookReader(Math.ceilDiv(rows.size(), ROWS), (page, width) -> render(rows, page, width));
    }

    private static void wrap(List<String> rows, String line) throws IOException {
        final int available = WIDTH - 2 * MARGIN;
        if (line.length() < 80 && FONT.getStringBounds(line, CONTEXT).getWidth() <= available) {
            rows.add(line);
            return;
        }
        // Bound the shaping work for an unbroken paragraph. Carry its unfinished line forward.
        int start = 0;
        while (start < line.length()) {
            BookReader.checkInterrupted();
            int end = Math.min(line.length(), start + 4096);
            if (end < line.length() && Character.isHighSurrogate(line.charAt(end - 1))) end--;
            String part = line.substring(start, end);
            var styled = new AttributedString(part);
            styled.addAttribute(TextAttribute.FONT, FONT);
            var measure = new LineBreakMeasurer(styled.getIterator(),
                    BreakIterator.getLineInstance(Locale.CHINESE), CONTEXT);
            int offset = 0;
            while (offset < part.length()) {
                int next = measure.nextOffset(available);
                if (next == part.length() && end < line.length() && offset > 0) break;
                if (next <= offset) throw new IOException("Cannot lay out text.");
                rows.add(part.substring(offset, next));
                offset = next;
                measure.setPosition(offset);
            }
            start += offset;
        }
    }

    private static BufferedImage render(List<String> rows, int index, int width) {
        int height = Math.round(width * (float) HEIGHT / WIDTH);
        var page = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var g = page.createGraphics();
        try {
            g.setColor(new Color(0xFFFCF4));
            g.fillRect(0, 0, width, height);
            g.scale((double) width / WIDTH, (double) width / WIDTH);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            g.setFont(FONT);
            g.setColor(new Color(0x25272B));
            int first = index * ROWS;
            for (int i = first; i < Math.min(first + ROWS, rows.size()); i++) {
                g.drawString(rows.get(i), MARGIN, MARGIN + FONT.getSize() + 42 * (i - first));
            }
        } finally {
            g.dispose();
        }
        return page;
    }
}
