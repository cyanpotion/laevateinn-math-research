package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.LinearGradientPaint;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;

/** A miniature walnut ledge on the blackboard. Only verified totals from the career view enter this layer. */
final class StudioDecorations {
    private static final int SCALE = 2;
    private static final int HEIGHT = 112;
    private static final Color INK = new Color(0x301b13);
    private static final Color FOIL = new Color(0xf6d68f);
    private static final Color LIGHT = new Color(0xffefbc);
    private static final Font NUMBERS = new Font(Font.SERIF, Font.BOLD, 16);
    private static final int[] LEATHER = {0x316356, 0x804033, 0x37516a, 0x776040, 0x236057};

    private record Totals(int books, int accepted, int published, int zoneOne) {}
    private record Display(Totals totals, BufferedImage art) {}
    private static Display cached;

    private StudioDecorations() {}

    static void paint(Graphics2D parent, int completed, int accepted, int published, int zoneOne) {
        if (completed <= 0 && accepted <= 0 && published <= 0) return;
        // An uncorroborated ranking must never create a medal on its own.
        var totals = new Totals(completed, accepted, published, zoneOne <= published ? zoneOne : 0);
        parent.drawImage(layer(totals), 70, 78, null);
    }

    // Supersample the small engraved details once. Hover and lighting redraws reuse only this transparent layer.
    private static synchronized BufferedImage layer(Totals t) {
        if (cached != null && cached.totals.equals(t)) return cached.art;
        int spines = t.books >= 100 ? 5 : t.books >= 50 ? 4 : t.books >= 10 ? 3 : t.books >= 3 ? 2 : 1;
        int books = t.books > 0 ? 16 * spines + 47 : 0;
        int letter = t.accepted > 0 ? 93 : 0;
        int issue = t.published > 0 ? 73 : 0;
        int medal = t.zoneOne > 0 ? 64 : 0;
        int width = 38 + books + letter + issue + medal;
        var image = new BufferedImage(width * SCALE, HEIGHT * SCALE, BufferedImage.TYPE_INT_ARGB_PRE);
        var g = image.createGraphics();
        try {
            g.scale(SCALE, SCALE);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            ledge(g, width);
            g.translate(19, 0);
            if (books > 0) {
                books(g, spines, t.books);
                g.translate(books, 0);
            }
            if (letter > 0) {
                letter(g, t.accepted);
                g.translate(letter, 0);
            }
            if (issue > 0) {
                issue(g, t.published);
                g.translate(issue, 0);
            }
            if (medal > 0) medal(g, t.zoneOne);
        } finally {
            g.dispose();
        }
        var art = new BufferedImage(width, HEIGHT, BufferedImage.TYPE_INT_ARGB_PRE);
        var downsample = art.createGraphics();
        try {
            downsample.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            downsample.drawImage(image, 0, 0, width, HEIGHT, null);
        } finally {
            downsample.dispose();
        }
        cached = new Display(t, art);
        return art;
    }

    private static LinearGradientPaint brass(int x, int y, int w, int h) {
        return new LinearGradientPaint(x, y, x + w, y + h,
                new float[]{0, .14f, .35f, .53f, .78f, 1},
                new Color[]{new Color(0x643316), new Color(0xb16c31), FOIL, new Color(0xb57439), LIGHT,
                        new Color(0x8d5026)});
    }

    private static void ledge(Graphics2D g, int w) {
        g.setPaint(new GradientPaint(0, 89, new Color(5, 10, 8, 205), 0, 111, new Color(5, 10, 8, 0)));
        g.fillRoundRect(3, 88, w - 9, 23, 14, 14);
        for (int x : new int[]{20, w - 36}) {
            g.setColor(INK);
            g.fillRoundRect(x - 2, 92, 18, 15, 5, 5);
            g.setPaint(brass(x, 0, 15, 0));
            g.fillRoundRect(x, 91, 14, 14, 5, 5);
            g.setColor(INK);
            g.fillOval(x + 5, 99, 4, 4);
        }
        g.setPaint(new GradientPaint(0, 77, INK, 0, 90, new Color(0xa26836)));
        g.fillPolygon(new int[]{16, w - 16, w - 5, 5}, new int[]{77, 77, 89, 89}, 4);
        g.setColor(new Color(25, 12, 4, 125));
        g.fillOval(12, 79, w - 26, 9);
        g.setPaint(new GradientPaint(0, 89, new Color(0x8d522a), 0, 99, new Color(0x321a13)));
        g.fillRoundRect(5, 88, w - 10, 11, 4, 4);
        g.setColor(new Color(0x341b13));
        g.drawRoundRect(5, 88, w - 10, 11, 4, 4);
        g.setPaint(new GradientPaint(5, 0, new Color(0x975a2e), w - 5, 0, FOIL));
        g.drawLine(7, 89, w - 7, 89);
        g.drawLine(9, 96, w - 9, 96);
        for (int x : new int[]{9, w - 18}) {
            g.setPaint(brass(x, 87, 9, 5));
            g.fillRect(x, 88, 9, 10);
            g.setColor(INK);
            g.fillOval(x + 3, 91, 3, 3);
        }
    }

    private static void books(Graphics2D g, int spines, int total) {
        for (int i = 0; i < spines; i++) {
            int x = i * 16;
            int y = switch (i) { case 0 -> 23; case 1 -> 16; case 3 -> 25; default -> 20; };
            Color dye = new Color(LEATHER[i]);
            g.setColor(new Color(6, 12, 8, 100));
            g.fillRoundRect(x - 5, y + 3, 20, 84 - y, 4, 4);
            g.setPaint(new LinearGradientPaint(x, y, x + 16, y,
                    new float[]{0, .18f, .69f, 1}, new Color[]{dye.darker().darker(), dye, dye.brighter(), dye.darker()}));
            g.fillRoundRect(x, y, 16, 85 - y, 4, 4);
            g.setColor(INK);
            g.drawRoundRect(x, y, 16, 85 - y, 4, 4);
            g.setPaint(brass(x, y, 15, 0));
            for (int band : new int[]{y + 5, y + 8, 74, 77}) g.drawLine(x + 1, band, x + 14, band);
            g.drawRoundRect(x + 3, y + 13, 10, 24, 3, 3);
            g.fillPolygon(new int[]{x + 8, x + 11, x + 8, x + 5},
                    new int[]{y + 19, y + 25, y + 31, y + 25}, 4);
            if (total >= 100 && (i == 0 || i == spines - 1)) {
                g.setColor(i == 0 ? new Color(0xab332d) : FOIL);
                g.fillPolygon(new int[]{x + 5, x + 11, x + 11, x + 8, x + 5},
                        new int[]{y, y, y + 19, y + 15, y + 19}, 5);
            }
        }
        int x = spines * 16;
        g.setPaint(brass(x, 34, 19, 2));
        g.fillRoundRect(x, 28, 6, 55, 3, 3);
        g.fillOval(x - 1, 23, 8, 8);
        g.setColor(INK);
        g.fillRoundRect(x + 2, 40, 38, 44, 7, 7);
        g.setPaint(brass(x, 33, 38, 50));
        g.drawRoundRect(x + 3, 41, 36, 42, 6, 6);
        g.fillRect(x + 1, 82, 43, 4);
        g.setColor(FOIL);
        g.drawPolyline(new int[]{x + 13, x + 21, x + 29}, new int[]{51, 53, 51}, 3);
        g.drawPolygon(new int[]{x + 13, x + 21, x + 29, x + 29, x + 21, x + 13},
                new int[]{51, 49, 51, 59, 61, 59}, 6);
        g.drawLine(x + 21, 53, x + 21, 61);
        number(g, total, x + 21, 78, LIGHT);
    }

    private static void frame(Graphics2D g, int x, int y, int w, int h, Color backing) {
        g.setColor(new Color(8, 14, 10, 115));
        g.fillRoundRect(x - 6, y + 4, w + 4, h + 1, 6, 6);
        g.setPaint(new GradientPaint(x, y + h, INK, x + w, y, new Color(0x996240)));
        g.fillRoundRect(x, y, w, h, 3, 3);
        g.setPaint(brass(x, y, w, h));
        g.drawRoundRect(x, y, w, h, 3, 3);
        g.drawRect(x + 4, y + 4, w - 8, h - 8);
        for (int corner : new int[]{x + 2, x + w - 3}) {
            g.fillOval(corner - 1, y + 2, 2, 2);
            g.fillOval(corner - 1, y + h - 4, 2, 2);
        }
        g.setColor(backing);
        g.fillRect(x + 5, y + 5, w - 10, h - 10);
    }

    private static void letter(Graphics2D g, int total) {
        frame(g, 4, 25, 83, 59, new Color(0x22433a));
        g.setColor(new Color(0x122623));
        g.fillRect(12, 39, 62, 34);
        g.setPaint(new GradientPaint(15, 72, new Color(0xb98e59), 67, 31, LIGHT));
        g.fillRect(15, 35, 61, 35);
        g.setColor(new Color(0x926440));
        g.drawLine(15, 69, 40, 49);
        g.drawLine(76, 69, 50, 49);
        g.setColor(new Color(0x845436));
        g.fillPolygon(new int[]{14, 77, 45}, new int[]{36, 36, 60}, 3);
        g.setPaint(new GradientPaint(40, 57, new Color(0xdebb84), 64, 31, LIGHT));
        g.fillPolygon(new int[]{14, 77, 45}, new int[]{35, 35, 58}, 3);
        g.setPaint(new RadialGradientPaint(48, 52, 11, new float[]{0, .69f, 1},
                new Color[]{new Color(0xe7794a), new Color(0x98362d), new Color(0x581320)}));
        g.fillOval(37, 47, 17, 17);
        g.setColor(new Color(0xf4a66b));
        g.drawOval(40, 50, 11, 11);
        g.drawOval(42, 53, 4, 4);
        g.drawOval(45, 53, 4, 4);
        plate(g, total, 45);
    }

    private static void issue(Graphics2D g, int total) {
        frame(g, 6, 10, 60, 74, new Color(0xc4a270));
        g.setPaint(new GradientPaint(10, 75, new Color(0xd3b989), 48, 15, LIGHT));
        g.fillRect(14, 18, 44, 57);
        g.setColor(new Color(0x304e45));
        g.fillRect(20, 25, 32, 3);
        g.fillRect(26, 31, 20, 2);
        g.setColor(new Color(0x927c58));
        for (int row = 0; row < 7; row++) {
            int y = 39 + row * 4;
            g.drawLine(20, y, row % 3 == 2 ? 30 : 34, y);
            g.drawLine(38, y, row % 4 == 1 ? 47 : 52, y);
        }
        g.setColor(new Color(0x8b3831));
        g.fillPolygon(new int[]{48, 56, 56, 52, 48}, new int[]{10, 10, 25, 21, 25}, 5);
        g.setColor(new Color(255, 255, 235, 44));
        g.fillPolygon(new int[]{12, 48, 23, 12}, new int[]{16, 16, 78, 78}, 4);
        plate(g, total, 36);
    }

    private static void medal(Graphics2D g, int total) {
        g.setColor(new Color(0x281d19));
        g.fillRoundRect(4, 16, 52, 67, 8, 8);
        g.setPaint(brass(10, 14, 38, 17));
        g.fillRoundRect(8, 13, 48, 7, 4, 4);
        for (int side : new int[]{-1, 1}) {
            int x = 32 + side * 19;
            g.setPaint(new GradientPaint(x, 18, new Color(0xc05035), 32, 44, new Color(0x701626)));
            g.fillPolygon(new int[]{x, x - side * 13, 32 - side * 7, 32}, new int[]{17, 17, 38, 43}, 4);
            g.setColor(FOIL);
            g.drawLine(x - side * 3, 18, 32 + side * 2, 36);
        }
        var edge = new Path2D.Double();
        for (int i = 0; i < 48; i++) {
            double theta = Math.PI * i / 24;
            int radius = i % 2 == 0 ? 24 : 21;
            double x = 32 + radius * Math.cos(theta);
            double y = 49 + radius * Math.sin(theta);
            if (i == 0) edge.moveTo(x, y);
            else edge.lineTo(x, y);
        }
        edge.closePath();
        g.setPaint(brass(9, 24, 44, 38));
        g.fill(edge);
        g.setColor(new Color(0x6f3e16));
        g.drawOval(14, 31, 36, 36);
        g.setColor(new Color(0x1d453c));
        g.fillOval(17, 34, 30, 30);
        g.setColor(LIGHT);
        g.drawOval(18, 35, 28, 28);
        g.setFont(NUMBERS.deriveFont(Font.BOLD, 22f));
        g.drawString("I", 27, 57);
        plate(g, total, 32);
    }

    private static void plate(Graphics2D g, int total, int cx) {
        g.setPaint(brass(cx - 20, 68, 35, 14));
        g.fillRoundRect(cx - 20, 68, 40, 18, 4, 4);
        g.setColor(INK);
        g.drawRoundRect(cx - 20, 68, 40, 18, 4, 4);
        g.setColor(new Color(0xeac384));
        g.fillRoundRect(cx - 18, 70, 36, 14, 3, 3);
        number(g, total, cx, 82, INK);
    }

    private static void number(Graphics2D g, int count, int cx, int baseline, Color ink) {
        String text = count > 999 ? "999+" : Integer.toString(count);
        g.setColor(ink);
        g.setFont(text.length() > 3 ? NUMBERS.deriveFont(12f) : NUMBERS.deriveFont(15f));
        int width = g.getFontMetrics().stringWidth(text);
        g.drawString(text, cx - width / 2f, baseline);
    }
}
