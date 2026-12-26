package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.Kind;

import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.awt.geom.CubicCurve2D;
import java.awt.geom.Path2D;
import java.text.AttributedString;
import java.util.ArrayList;
import java.util.List;

/** A local shelf. Rendering uses only the session's catalog, never the files behind it. */
final class StudioLibrary {
    private static final Color INK = new Color(0x143E37);
    private static final Color GOLD = new Color(0xA76E27);
    private static final Color FOIL = new Color(0xECC686);
    private static final Color PAPER = new Color(0xFFF2D4);
    private static final int WIDTH = 174, HEIGHT = 182;

    private StudioLibrary() { }

    static void paint(StudioCanvas c, ResearchSession s) {
        int count = s.papers.size();
        c.title("论文书架", 90, 163, 31, INK);
        c.text("共 " + count + " 篇", 236, 161, 16, GOLD);
        c.button("import", "导入 PDF", 692, 130, 142, 42, true, true);

        Graphics2D g = (Graphics2D) c.g.create();
        try {
            cabinet(g, count == 0);
            if (count == 0) {
                invitation(c, g);
            }
            for (int slot = 0; slot < 6; slot++) {
                int index = s.shelf * 6 + slot;
                if (index >= count) break;
                int x = 134 + 240 * (slot % 3), y = 211 + 218 * (slot / 3);
                String id = "book_" + index;
                boolean hover = id.equals(s.hovered);
                var paper = s.papers.get(index);
                cover(c, g, x, hover ? y - 5 : y, s.kinds.get(index), paper.title(), paper.versions().size(), hover);
                c.area(id, x, y - 5, WIDTH, HEIGHT + 5, false);
            }
            int x = 92;
            for (Kind kind : List.of(Kind.NOTES, Kind.IMPORTED, Kind.COMPLETED)) {
                g.setColor(leather(kind));
                g.fillRoundRect(x, 662, 12, 17, 3, 3);
                g.setColor(FOIL);
                g.drawLine(x + 2, 666, x + 9, 666);
                c.text(label(kind), x + 20, 677, 15, INK);
                x += 113;
            }
        } finally {
            g.dispose();
        }
        if (s.shelf > 0) c.button("previous", "上一页", 552, 651, 92, 38, false, false);
        if (count > 6) c.text((s.shelf + 1) + " / " + ((count + 5) / 6), 671, 676, 16, INK);
        if ((s.shelf + 1) * 6 < count) c.button("next", "下一页", 742, 651, 92, 38, false, false);
    }

    private static Color leather(Kind kind) {
        return switch (kind) {
            case NOTES -> INK;
            case IMPORTED -> new Color(0x394760);
            case COMPLETED -> new Color(0x792F3B);
        };
    }

    private static String label(Kind kind) {
        return switch (kind) {
            case NOTES -> "研究笔记";
            case IMPORTED -> "导入只读";
            case COMPLETED -> "上架成果";
        };
    }

    private static void cabinet(Graphics2D g, boolean empty) {
        g.setColor(new Color(0x43301F, false));
        g.fillRoundRect(89, 188, 746, 445, 9, 9);
        for (int i = 0; i < 12; i++) {
            int x = 101 + i * 60;
            g.setPaint(new GradientPaint(x, 0, new Color(0x72432F), x + 59, 0, new Color(0x87573C)));
            g.fillRect(x, 195, 59, 417);
            g.setColor(new Color(255, 205, 130, 19));
            for (int j = 3; j < 59; j += 7) {
                int bend = (i * 11 + j * 5) % 16 - 8;
                g.draw(new CubicCurve2D.Double(x + j, 195, x + j - bend, 320, x + j + bend, 488, x + j, 612));
            }
        }
        for (int x : new int[]{90, 822}) {
            g.setPaint(new GradientPaint(x, 0, new Color(0xB47C4C), x + 11, 0, new Color(0x573122)));
            g.fillRect(x, 195, 11, 419);
        }
        for (int y : empty ? new int[]{188, 611} : new int[]{188, 393, 611}) {
            int h = y == 188 ? 9 : 19;
            g.setPaint(new GradientPaint(0, y, new Color(0xD19A60), 0, y + h, new Color(0x543021)));
            g.fillRoundRect(86, y, 750, h, 5, 5);
            g.setColor(new Color(0xE1B27B));
            g.drawLine(90, y + 1, 831, y + 1);
            g.setColor(new Color(0x794629));
            g.drawLine(89, y + h - 4, 833, y + h - 4);
            if (y != 611) {
                g.setPaint(new GradientPaint(0, y + h, new Color(37, 12, 7, 145), 0, y + h + 52, new Color(37, 12, 7, 0)));
                g.fillRect(101, y + h, 721, 52);
            }
            if (h == 19) {
                g.setColor(FOIL);
                for (int x : new int[]{95, 823}) g.fillOval(x, y + 6, 5, 5);
            }
        }
    }

    private static void cover(StudioCanvas c, Graphics2D g, int x, int y, Kind kind, String title,
                              int editions, boolean hover) {
        Color cloth = leather(kind);
        g.setColor(new Color(26, 9, 2, 70));
        for (int i = 2; i <= 8; i += 3) g.fillRoundRect(x + i, y + i / 2, WIDTH, HEIGHT, 7, 7);
        g.setColor(cloth.darker().darker());
        g.fillRoundRect(x, y, WIDTH, HEIGHT, 6, 6);
        g.setColor(new Color(0xDECAA1));
        g.fillRect(x + 12, y + 3, WIDTH - 14, HEIGHT - 7);
        g.setPaint(new GradientPaint(x, y, cloth.brighter(), x + WIDTH, y + HEIGHT, cloth.darker()));
        g.fillRoundRect(x, y, WIDTH - 5, HEIGHT - 3, 6, 6);
        g.setPaint(new GradientPaint(x, 0, cloth.darker(), x + 8, 0, cloth.brighter(), true));
        g.fillRoundRect(x, y, 16, HEIGHT, 5, 5);
        g.setColor(hover ? PAPER : FOIL);
        for (int offset : new int[]{18, 21, 156, 159}) g.drawLine(x + 1, y + offset, x + 14, y + offset);
        g.drawRect(x + 21, y + 7, 141, 164);
        g.drawRect(x + 24, y + 10, 135, 158);
        for (int dx : new int[]{24, 159}) {
            for (int dy : new int[]{10, 168}) diamond(g, x + dx, y + dy, 3);
        }
        c.title(label(kind), x + 61, y + 36, 15, FOIL);
        g.drawLine(x + 50, y + 47, x + 84, y + 47);
        g.drawLine(x + 100, y + 47, x + 134, y + 47);
        diamond(g, x + 92, y + 47, 4);
        coverTitle(g, title, x + 92, y + 93);
        String edition = editions == 0 ? "开题" : "第 " + editions + " 版";
        if (kind == Kind.IMPORTED) edition = "PDF";
        g.setColor(FOIL);
        g.setFont(new Font(Font.SERIF, Font.PLAIN, 14));
        g.drawString(edition, x + 92 - g.getFontMetrics().stringWidth(edition) / 2, y + 155);
    }

    private static void coverTitle(Graphics2D g, String title, int center, int middle) {
        String value = title.replaceAll("\\s+", " ").strip();
        if (value.isEmpty()) return;
        Font font = new Font(Font.SERIF, Font.BOLD, 17);
        g.setFont(font);
        g.setColor(PAPER);
        var text = new AttributedString(value);
        text.addAttribute(TextAttribute.FONT, font);
        var breaker = new LineBreakMeasurer(text.getIterator(), g.getFontRenderContext());
        var lines = new ArrayList<String>();
        while (breaker.getPosition() < value.length() && lines.size() < 4) {
            int start = breaker.getPosition();
            int next = breaker.nextOffset(122);
            if (next <= start) break;
            String line = value.substring(start, next).strip();
            if (lines.size() == 3 && next < value.length()) {
                while (!line.isEmpty() && g.getFontMetrics().stringWidth(line + "…") > 122) {
                    line = line.substring(0, line.offsetByCodePoints(line.length(), -1));
                }
                line += "…";
            }
            lines.add(line);
            breaker.setPosition(next);
        }
        int y = middle + 6 - 10 * (lines.size() - 1);
        for (String line : lines) {
            g.drawString(line, center - g.getFontMetrics().stringWidth(line) / 2, y);
            y += 20;
        }
    }

    private static void diamond(Graphics2D g, int x, int y, int r) {
        g.fillPolygon(new int[]{x, x + r, x, x - r}, new int[]{y - r, y, y + r, y}, 4);
    }

    private static void invitation(StudioCanvas c, Graphics2D g) {
        g.setColor(new Color(30, 10, 5, 90));
        g.fillRoundRect(209, 272, 522, 293, 7, 7);
        g.setPaint(new GradientPaint(201, 261, new Color(0xFFF9E4), 721, 554, new Color(0xEBD8AC)));
        g.fillRoundRect(201, 261, 520, 293, 7, 7);
        g.setColor(GOLD);
        g.drawRect(211, 271, 500, 273);
        g.drawRect(215, 275, 492, 265);
        for (int x : new int[]{215, 707}) {
            for (int y : new int[]{275, 540}) diamond(g, x, y, 5);
        }
        g.setColor(new Color(0x792F3B));
        g.fillPolygon(new int[]{646, 670, 670, 658, 646}, new int[]{260, 260, 324, 314, 324}, 5);
        // The two halves share the central fold of a small open volume.
        for (int side : new int[]{-1, 1}) {
            Path2D page = new Path2D.Double();
            page.moveTo(461, 322);
            page.quadTo(461 + 24 * side, 307, 461 + 52 * side, 316);
            page.lineTo(461 + 52 * side, 369);
            page.quadTo(461 + 24 * side, 360, 461, 375);
            page.closePath();
            g.setColor(INK);
            g.draw(page);
            g.setColor(GOLD);
            for (int y = 331; y < 363; y += 9) {
                g.drawLine(461 + 9 * side, y, 461 + 41 * side, y - 5);
            }
        }
        c.title("给第一本书留的位置", 344, 423, 26, INK);
        c.text("在思维池确认开题，研究笔记就会收进书架。", 290, 469, 18, INK);
        c.text("也可以导入 PDF，原件会保留在原处。", 314, 501, 17, GOLD);
    }
}
