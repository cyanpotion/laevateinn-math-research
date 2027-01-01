package com.xenoamess.cyan_potion.laevateinn;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.font.FontRenderContext;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextLayout;
import java.awt.geom.Path2D;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Shared message chrome. Both views reserve the same gutters for the speaker and jump control. */
final class StudioMessageView {
    static final int LEFT = 52, RIGHT = 55;
    private static final Color INK = new Color(0x14443b), GOLD = new Color(0xf3cd80);

    private StudioMessageView() {}

    static int questionWidth(int width) { return Math.max(1, width * 21 / 32); }

    private static final Color SHADE = new Color(0x251e3020, true);
    private static final Font BODY = font();

    private static Font font() {
        for (var face : List.of("Microsoft YaHei", "Noto Sans CJK SC")) {
            var font = new Font(face, Font.PLAIN, 21);
            if (!font.getFamily().equals(Font.DIALOG) && font.canDisplay('数')) return font;
        }
        return new Font(Font.DIALOG, Font.PLAIN, 21);
    }

    static TextLayout questionLine(String line, LineBreakMeasurer measure, int width) {
        int start = measure.getPosition();
        var layout = measure.nextLayout(width);
        int end = measure.getPosition();
        if (end == line.length()) return layout;
        // When no glyph fits, the JDK may advance by one UTF-16 unit. Keep the entire code point.
        int split = Character.isSurrogatePair(line.charAt(end - 1), line.charAt(end))
                ? (end - 1 == start ? end + 1 : end - 1)
                : StudioOpeningPages.keepClosingPhrase(line, start, end);
        if (split == end) return layout;
        measure.setPosition(start);
        return measure.nextLayout(split > end ? Float.MAX_VALUE : width, split, false);
    }

    static final class Bubble {
        final List<TextLayout> lines = new ArrayList<>();
        final int width, height;

        Bubble(String text, FontRenderContext context, int viewWidth) {
            int longest = 24;
            for (String line : text.split("\\R", -1)) {
                if (line.isEmpty()) {
                    lines.add(null);
                    continue;
                }
                var chars = StudioCard.styled(BODY, line).getIterator();
                var measure = new LineBreakMeasurer(chars, BreakIterator.getLineInstance(Locale.CHINESE), context);
                while (measure.getPosition() < chars.getEndIndex()) {
                    var layout = questionLine(line, measure, questionWidth(viewWidth));
                    lines.add(layout);
                    longest = Math.max(longest, (int) Math.ceil(layout.getVisibleAdvance()));
                }
            }
            width = longest + 40;
            height = 20 + 32 * lines.size();
        }

        void paint(Graphics2D g, int right, int y) {
            var clip = g.getClipBounds();
            int x = right - width;
            g.setColor(SHADE);
            g.fillRoundRect(x, y + 2, width, height, 32, 32);
            g.setPaint(new GradientPaint(x, y, new Color(0x226258), right, y + height, INK));
            g.fillRoundRect(x, y, width, height, 32, 32);
            g.setColor(Color.WHITE);
            int first = Math.max(0, (clip.y - y - 10) / 32);
            for (int i = first; i < lines.size(); i++) {
                int baseline = y + 34 + i * 32;
                if (baseline - 30 >= clip.y + clip.height) break;
                var line = lines.get(i);
                if (line != null) line.draw(g, x + 20, baseline);
            }
        }
    }

    static void assistant(StudioCanvas c, int textX, int y) {
        var g = c.g;
        int x = textX - 28;
        g.setColor(INK);
        g.fillOval(x - 17, y - 17, 34, 34);
        g.setColor(GOLD);
        g.drawOval(x - 15, y - 15, 30, 30);
        var star = new Path2D.Double();
        star.moveTo(x + 11, y);
        for (int i = 1; i < 16; i++) {
            double angle = i * Math.PI / 8;
            double radius = i % 4 == 0 ? 11 : i % 2 == 0 ? 7 : 3.5;
            star.lineTo(x + Math.cos(angle) * radius, y + Math.sin(angle) * radius);
        }
        star.closePath();
        g.fill(star);
        g.setColor(INK);
        g.fillOval(x - 2, y - 2, 4, 4);
        c.title(c.tr("caption.birthday.laevateinn"), textX, y + 8, 22, INK);
    }

    static void scroll(StudioCanvas c, Rectangle view, double position, long maximum, String latestId,
                       Object owner, java.util.function.DoubleConsumer seek) {
        if (maximum <= 0) return;
        int height = (int) Math.max(32, (long) view.height * view.height / (maximum + view.height));
        StudioScrollBar.paint(c, owner, view.x + view.width - 7, view.y, view.height, height,
                position, maximum, seek);
        var g = c.g;
        if (Math.round(position) >= maximum) return;
        int x = view.x + view.width - 46, y = view.y + view.height - 44;
        if (!g.getClipBounds().contains(x, y, 36, 36)) return;
        c.area(latestId, x, y, 36, 36, false);
        g.setColor(SHADE);
        g.fillOval(x, y + 2, 36, 36);
        g.setColor(c.hovered(latestId) ? GOLD : new Color(0xfffbed));
        g.fillOval(x, y, 36, 36);
        g.setColor(new Color(0xc6a067));
        g.drawOval(x, y, 35, 35);
        g.setColor(INK);
        g.setStroke(new BasicStroke(2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.drawLine(x + 18, y + 10, x + 18, y + 25);
        g.drawLine(x + 12, y + 19, x + 18, y + 25);
        g.drawLine(x + 24, y + 19, x + 18, y + 25);
    }
}
