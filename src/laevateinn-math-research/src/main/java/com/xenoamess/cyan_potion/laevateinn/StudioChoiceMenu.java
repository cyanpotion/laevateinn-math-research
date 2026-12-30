package com.xenoamess.cyan_potion.laevateinn;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Rectangle;
import java.util.List;
import java.util.Objects;
import java.util.function.IntConsumer;

/** One local choice list for the settings sheet and chat composer. Rows use catalog indices. */
final class StudioChoiceMenu {
    private static final int ROW = 42, HEADER = 48, PAD = 8, PAGE = 7;
    private static final Color INK = new Color(0x143e37), PAPER = new Color(0xfffaec),
            GOLD = new Color(0xffdd95), RULE = new Color(0xc49a5c), MINT = new Color(0xdce9df);
    private List<String> labels = List.of();
    private String title;
    private Rectangle anchor;
    private int selected, focus, first, rows;
    private boolean preferBelow;
    private IntConsumer choose;

    void open(String title, List<String> labels, int selected, int x, int y, int w, int h, IntConsumer choose) {
        clear();
        if (labels.isEmpty()) return;
        this.title = title;
        this.labels = List.copyOf(labels);
        this.selected = selected;
        anchor = new Rectangle(x, y, w, h);
        rows = Math.min(PAGE, labels.size());
        focus = Math.clamp(selected, 0, labels.size() - 1);
        first = Math.clamp(focus - rows / 2, 0, labels.size() - rows);
        this.choose = Objects.requireNonNull(choose);
    }

    void dropdown(String title, List<String> labels, int selected, StudioCanvas.Control control, IntConsumer choose) {
        open(title, labels, selected, control.x(), control.y(), control.w(), control.h(), choose);
        preferBelow = true;
    }

    boolean showing() { return choose != null; }

    void clear() {
        choose = null;
        labels = List.of();
        preferBelow = false;
    }

    private void confirm(int index) {
        var action = choose;
        clear();
        action.accept(index);
    }

    void press(String id) {
        if (!showing()) return;
        switch (id) {
            case "" -> clear();
            case "choice_prev" -> { if (first > 0) move(-rows); }
            case "choice_next" -> { if (first + rows < labels.size()) move(rows); }
            default -> {
                // A stale row from a previous viewport must never choose a different model.
                for (int i = first; i < first + rows; i++) {
                    if (id.equals("choice_" + i)) {
                        confirm(i);
                        return;
                    }
                }
            }
        }
    }

    void key(String key) {
        if (!showing()) return;
        switch (key) {
            case "ESCAPE" -> clear();
            case "ENTER", "SPACE" -> confirm(focus);
            case "UP" -> move(-1);
            case "DOWN" -> move(1);
            case "LEFT" -> move(-rows);
            case "RIGHT" -> move(rows);
        }
    }

    private void move(int delta) {
        focus = Math.clamp((long) focus + delta, 0, labels.size() - 1);
        if (Math.abs(delta) == rows) first = Math.clamp((long) first + delta, 0, labels.size() - rows);
        first = Math.clamp(first, Math.max(0, focus - rows + 1), focus);
    }

    void scroll(double offset) {
        if (!showing() || !Double.isFinite(offset) || offset == 0) return;
        int steps = Math.max(1, (int) Math.abs(offset));
        int delta = offset > 0 ? -steps : steps;
        first = Math.clamp((long) first + delta, 0, labels.size() - rows);
        focus = Math.clamp((long) focus + delta, first, first + rows - 1);
    }

    void paint(StudioCanvas c) {
        if (!showing()) return;
        c.controls.clear();
        int width = Math.clamp(anchor.width, rows < labels.size() ? 256 : 184, c.frame.getWidth() - 2 * PAD);
        int height = HEADER + rows * ROW + PAD;
        int x = Math.clamp(anchor.x, PAD, c.frame.getWidth() - width - PAD);
        int y = anchor.y - height - PAD;
        int below = anchor.y + anchor.height + PAD;
        int bottom = c.frame.getHeight() - height - PAD;
        if (y < PAD || preferBelow && below <= bottom) y = Math.clamp(below, PAD, bottom);
        var g = c.g;
        g.setColor(new Color(7, 29, 24, 25));
        g.fillRoundRect(x - 4, y - 2, width + 8, height + 9, 23, 23);
        g.setColor(new Color(7, 29, 24, 65));
        g.fillRoundRect(x + 2, y + 5, width + 1, height, 19, 19);
        g.setColor(PAPER);
        g.fillRoundRect(x, y, width, height, 18, 18);
        g.setPaint(new GradientPaint(x, y, INK, x + width, y + HEADER, new Color(0x28574d)));
        g.fillRoundRect(x, y, width, HEADER - 4, 18, 18);
        g.fillRect(x, y + 20, width, HEADER - 24);
        g.setColor(RULE);
        g.drawRoundRect(x, y, width, height, 18, 18);
        g.drawLine(x, y + HEADER - 4, x + width, y + HEADER - 4);
        g.drawRoundRect(anchor.x - 2, anchor.y - 2, anchor.width + 4, anchor.height + 4, 15, 15);

        int right = x + width - 16;
        if (rows < labels.size()) {
            arrow(c, right - 63, y + 4, true, first > 0);
            arrow(c, right - 25, y + 4, false, first + rows < labels.size());
            String position = (focus + 1) + " / " + labels.size();
            right -= 74 + c.width(position, 16);
            c.text(position, right, y + 28, 16, GOLD);
            right -= PAD;
        }
        int available = right - x - 16;
        int size = 19;
        while (size > 15 && c.width(title, size) > available - 6) size--;
        c.lines(title, x + 16, y + 29, available, size, 1, PAPER);
        for (int row = 0; row < rows; row++) {
            item(c, first + row, x + PAD, y + HEADER + row * ROW, width - 2 * PAD);
        }
    }

    private void arrow(StudioCanvas c, int x, int y, boolean up, boolean enabled) {
        String id = up ? "choice_prev" : "choice_next";
        var g = c.g;
        if (enabled) {
            c.area(id, x, y, 36, 36, true);
            if (c.hovered(id)) {
                g.setColor(new Color(255, 255, 255, 45));
                g.fillRoundRect(x, y, 36, 36, 10, 10);
            }
        }
        g.setColor(enabled ? PAPER : new Color(255, 255, 255, 82));
        int dy = up ? 3 : -3;
        g.fillPolygon(new int[]{x + 11, x + 18, x + 25},
                new int[]{y + 18 + dy, y + 18 - dy, y + 18 + dy}, 3);
    }

    private void item(StudioCanvas c, int index, int x, int y, int width) {
        String id = "choice_" + index;
        c.area(id, x, y, width, ROW, true);
        var g = c.g;
        boolean active = index == focus;
        if (active || c.hovered(id)) {
            g.setColor(active ? INK : MINT);
            g.fillRoundRect(x, y + 1, width, ROW - 2, 10, 10);
        }
        if (index == selected) {
            var stroke = g.getStroke();
            g.setStroke(new BasicStroke(2.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(active ? GOLD : INK);
            g.drawPolyline(new int[]{x + 11, x + 16, x + 25}, new int[]{y + 21, y + 26, y + 16}, 3);
            g.setStroke(stroke);
        }
        c.text(fit(c, labels.get(index), width - 48), x + 36, y + 28, 18, active ? PAPER : INK);
    }

    /** Keep the suffix that distinguishes versions with the same long model name. */
    private static String fit(StudioCanvas c, String value, int width) {
        if (value.length() < 256 && c.width(value, 18) <= width) return value;
        int left = 0, right = value.length();
        String result = "…";
        for (int i = 0; left < right && i < 128; i++) {
            if (i % 2 == 0) left = value.offsetByCodePoints(left, 1);
            else right = value.offsetByCodePoints(right, -1);
            String next = value.substring(0, left) + "…" + value.substring(right);
            if (c.width(next, 18) > width) break;
            result = next;
        }
        return result;
    }
}
