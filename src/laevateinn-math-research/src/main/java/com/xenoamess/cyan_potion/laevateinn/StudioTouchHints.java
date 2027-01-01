package com.xenoamess.cyan_potion.laevateinn;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.Polygon;

/** Painted after the room light. Hints never add a hit target or cover the eyes or other controls. */
enum StudioTouchHints {
    FACE("face", "轻触脸颊", 1110, 261, 1158, 246),
    CLIP("clip", "双环发夹", 1120, 146, 1158, 143),
    BOOK("greenbook", "绿皮誊本", 333, 636, 371, 614),
    MARK("bookmark", "折角书签", 1250, 745, 1178, 660);

    private static final StudioTouchHints[] ALL = values();
    private static final int WIDTH = 144, HEIGHT = 44;
    private static final Color INK = new Color(0x102e2a);
    private static final Color PAPER = new Color(0xfff7e2);
    private static final Color GOLD = new Color(0xffdd95);
    private static final Color SHADOW = new Color(26, 15, 6, 79);
    private static final BasicStroke EDGE = new BasicStroke(3.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    private static final BasicStroke LINE = new BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);

    private final String id, label;
    private final int x, y, left, top;
    private final Polygon glint, active;

    StudioTouchHints(String id, String label, int x, int y, int left, int top) {
        this.id = id;
        this.label = label;
        this.x = x;
        this.y = y;
        this.left = left;
        this.top = top;
        glint = star(x, y, 7, 2);
        active = star(x, y, 11, 3);
    }

    private static Polygon star(int x, int y, int r, int inner) {
        return new Polygon(new int[]{x, x + inner, x + r, x + inner, x, x - inner, x - r, x - inner},
                new int[]{y - r, y - inner, y, y + inner, y + r, y + inner, y, y - inner}, 8);
    }

    static String cycle(StudioCanvas c, String current, int step) {
        int index = step > 0 ? -1 : 0;
        for (var hint : ALL) if (hint.id.equals(current)) index = hint.ordinal();
        for (int i = 0; i < ALL.length; i++) {
            index = Math.floorMod(index + step, ALL.length);
            String id = ALL[index].id;
            if (c.find(id) != null) return id;
        }
        return "";
    }

    static void paint(StudioCanvas c, String hover, String focus) {
        var g = (Graphics2D) c.g.create();
        try {
            boolean keyboard = !focus.isEmpty();
            if (keyboard) {
                g.setColor(INK);
                g.fillRoundRect(371, 667, 397, 38, 19, 19);
                String action = c.find(focus) == null ? c.tr("ui.touchHints.letSTakeAShort") : c.tr("ui.touchHints.pressEnterToContinue");
                c.text(c.tr("ui.touchHints.selectTheStarIcon") + action + c.tr("ui.touchHints.escCancel"), 390, 693, 18, PAPER);
            }
            for (var hint : ALL) {
                if (c.find(hint.id) == null) continue;
                boolean hot = hint.id.equals(keyboard ? focus : hover);
                if (hot) hint.caption(c, g);
                g.setStroke(hot ? EDGE : LINE);
                g.setColor(INK);
                g.draw(hot ? hint.active : hint.glint);
                g.setColor(hot ? PAPER : GOLD);
                g.fill(hot ? hint.active : hint.glint);
            }
        } finally {
            g.dispose();
        }
    }

    private void caption(StudioCanvas c, Graphics2D g) {
        // The folded bookmark points up. The other three hints sit to the right of their objects.
        int tx = this == MARK ? x : left, ty = this == MARK ? top + HEIGHT : top + HEIGHT / 2;
        g.setStroke(EDGE);
        g.setColor(INK);
        g.drawLine(x, y, tx, ty);
        g.setStroke(LINE);
        g.setColor(GOLD);
        g.drawLine(x, y, tx, ty);
        g.setColor(SHADOW);
        g.fillRoundRect(left, top + 3, WIDTH, HEIGHT, 22, 22);
        g.setPaint(new GradientPaint(left, top, new Color(0x1d4b40), left, top + HEIGHT, INK));
        g.fillRoundRect(left, top, WIDTH, HEIGHT, 22, 22);
        g.setColor(GOLD);
        g.drawRoundRect(left + 1, top + 1, WIDTH - 2, HEIGHT - 2, 20, 20);
        icon(g, left + 24, top + HEIGHT / 2);
        c.text(c.caption(label), left + 45, top + 30, 21, PAPER);
    }

    private void icon(Graphics2D g, int cx, int cy) {
        switch (this) {
            case FACE -> {
                g.drawOval(cx - 13, cy - 5, 11, 11);
                g.drawOval(cx + 2, cy - 5, 11, 11);
                g.drawArc(cx - 2, cy - 2, 4, 4, 0, 180);
                g.drawLine(cx - 13, cy, cx - 15, cy - 3);
                g.drawLine(cx + 13, cy, cx + 15, cy - 3);
            }
            case CLIP -> {
                g.drawOval(cx - 10, cy - 6, 13, 13);
                g.drawOval(cx - 2, cy - 9, 13, 13);
                g.drawLine(cx - 9, cy + 3, cx - 14, cy + 5);
            }
            case BOOK -> {
                g.drawRoundRect(cx - 8, cy - 10, 16, 20, 4, 4);
                g.drawLine(cx - 4, cy - 9, cx - 4, cy + 6);
                g.drawLine(cx - 7, cy + 6, cx + 7, cy + 6);
                g.drawLine(cx, cy - 4, cx + 4, cy - 4);
            }
            case MARK -> {
                g.drawPolygon(new int[]{cx - 7, cx + 7, cx + 7, cx, cx - 7},
                        new int[]{cy - 10, cy - 10, cy + 10, cy + 6, cy + 10}, 5);
                g.fill(star(cx, cy - 3, 5, 1));
            }
        }
    }
}
