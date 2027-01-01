package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.geom.Point2D;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.StudioAccounts.*;

/** One native pointer gesture. The preview never rearranges controls or changes account order. */
final class StudioAccountDrag {
    private static final int THRESHOLD = 5, CARD_WIDTH = 244, CARD_HEIGHT = 58;
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0xFFDD95),
            PAPER = new Color(0xFFF9E9), JADE = new Color(0x15705B);
    private static final BasicStroke DASH = new BasicStroke(2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
            1, new float[]{5, 6}, 0);
    private final List<Profile> rows;
    private final int page, source;
    private int x, y, hover = -1;
    private boolean active;

    StudioAccountDrag(UUID id, List<Profile> rows, int page, int pressedIndex) {
        this(id, rows, page, pressedIndex, LEFT + 32, top(pressedIndex) + HEIGHT / 2);
    }

    StudioAccountDrag(UUID id, List<Profile> rows, int page, int pressedIndex, int x, int y) {
        this.rows = List.copyOf(rows);
        this.page = page;
        this.source = pressedIndex;
        anchor(x, y);
        if (source < 0 || source >= rows.size() || source / PAGE_SIZE != page || !id().equals(id)) {
            throw new IllegalArgumentException();
        }
    }

    UUID id() { return rows.get(source).id(); }
    List<Profile> rows() { return rows; }
    int page() { return page; }
    boolean active() { return active; }

    void anchor(int x, int y) {
        if (active) return;
        this.x = x;
        this.y = y;
    }

    boolean pointerMove(int x, int y) {
        if (this.x == x && this.y == y) return false;
        // Until lift-off keep the press coordinates so even very slow motion accumulates.
        if (!active && Point2D.distanceSq(this.x, this.y, x, y) < THRESHOLD * THRESHOLD) return false;
        active = true;
        this.x = x;
        this.y = y;
        hover = dropIndex(x, y, rows.size(), page);
        return true;
    }

    int target() { return hover == source ? -1 : hover; }

    private static int top(int index) {
        return TOP + index % PAGE_SIZE * STEP;
    }

    void paint(StudioCanvas c) {
        if (!active) return;
        int to = target();
        Graphics2D g = (Graphics2D) c.g.create();
        try {
            int from = top(source);
            g.setColor(new Color(255, 249, 233, 165));
            g.fillRoundRect(LEFT, from, RIGHT - LEFT, HEIGHT, 13, 13);
            g.setColor(new Color(0xA38249));
            g.setStroke(DASH);
            g.drawRoundRect(LEFT, from, RIGHT - LEFT, HEIGHT, 13, 13);
            if (to >= 0) insertion(g, to);
            card(c, g, to);
        } finally {
            g.dispose();
        }
    }

    private void insertion(Graphics2D g, int to) {
        int row = top(to);
        g.setColor(new Color(21, 112, 91, 34));
        g.fillRoundRect(LEFT, row, RIGHT - LEFT, HEIGHT, 13, 13);
        g.setColor(JADE);
        g.setStroke(new BasicStroke(2));
        g.drawRoundRect(LEFT, row, RIGHT - LEFT, HEIGHT, 13, 13);
        // Moving down inserts after the target. Moving up inserts before it.
        int gap = (STEP - HEIGHT) / 2;
        int line = to > source ? row + HEIGHT + gap : row - gap;
        g.fillRoundRect(LEFT, line - 2, RIGHT - LEFT, 4, 4, 4);
        for (int end : new int[]{LEFT, RIGHT}) {
            g.fillOval(end - 6, line - 6, 12, 12);
            g.setColor(GOLD);
            g.fillOval(end - 3, line - 3, 6, 6);
            g.setColor(JADE);
        }
    }

    private void card(StudioCanvas c, Graphics2D g, int to) {
        int left = Math.clamp((long) x + 16, 10, c.frame.getWidth() - CARD_WIDTH - 10);
        // Beside the centre of a handle, keep this row's and the next row's aliases readable.
        int top = Math.clamp((long) y - 10, 10, c.frame.getHeight() - CARD_HEIGHT - 14);
        boolean outside = hover < 0;
        String hint = outside ? c.tr("ui.accountDrag.releaseToCancel") : to < 0 ? c.tr("ui.accountDrag.dragToTheTargetRow") : c.tr("ui.accountDrag.releaseAndMoveToThe") + (to + 1) + c.tr("ui.accountDrag.bit");
        g.setColor(new Color(18, 10, 6, 35));
        for (int spread = 6; spread >= 0; spread -= 2) {
            g.fillRoundRect(left - spread, top + 6 - spread, CARD_WIDTH + spread * 2,
                    CARD_HEIGHT + spread * 2, 18 + spread, 18 + spread);
        }
        g.setPaint(new GradientPaint(left, top, outside ? new Color(0x963F2A) : new Color(0x286955),
                left, top + CARD_HEIGHT, outside ? new Color(0x582A22) : INK));
        g.fillRoundRect(left, top, CARD_WIDTH, CARD_HEIGHT, 16, 16);
        g.setStroke(new BasicStroke(1.5f));
        g.setColor(GOLD);
        g.drawRoundRect(left, top, CARD_WIDTH, CARD_HEIGHT, 16, 16);
        for (int dx : new int[]{13, 20}) {
            for (int dy : new int[]{20, 27, 34}) g.fillOval(left + dx, top + dy, 4, 4);
        }
        String name = accountAlias(rows.get(source), c.metrics(20));
        c.text(name.isEmpty() ? c.tr("caption.accounts.aliasIsHidden") : name, left + 39, top + 24, 20, PAPER);
        c.text(hint, left + 39, top + 46, 16, GOLD);
    }
}
