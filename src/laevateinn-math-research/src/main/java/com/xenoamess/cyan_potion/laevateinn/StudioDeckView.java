package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.TextLayout;
import java.awt.geom.RoundRectangle2D;
import java.util.Arrays;
import java.util.Locale;

/** One paper sheet of the local topic catalogue. Every entry opens as a single target. */
final class StudioDeckView {
    private static final Color INK = new Color(0x143E37), MUTED = new Color(0x53665B), GOLD = new Color(0x865416);
    private static final Color PAPER = new Color(0xFFFBED), EDGE = new Color(0xD5C39D);
    private static final Color JADE = new Color(0x246B60), HONEY = new Color(0xFFDD95);
    private static final int LEFT = 66, WIDTH = 790, TOP = 217, STEP = 74, HEIGHT = 68;

    private StudioDeckView() { }

    static void paint(StudioCanvas c, StudioDeck deck, StudioCardSkin skin) {
        paint(c, deck, skin, true);
    }

    static void paint(StudioCanvas c, StudioDeck deck, StudioCardSkin skin, boolean canReplay) {
        paint(c, deck, skin, canReplay, "");
    }

    static void paint(StudioCanvas c, StudioDeck deck, StudioCardSkin skin, boolean canReplay, String drawLabel) {
        var parent = c.g;
        try {
            c.g = (Graphics2D) parent.create();
            c.g.clipRect(51, 102, 820, 627);
            c.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            c.g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            header(c, deck, skin);
            var rows = deck.rows();
            if (rows.isEmpty()) empty(c, deck, skin);
            for (int i = 0; i < rows.size(); i++) row(c, rows.get(i), i, skin);
            footer(c, deck, canReplay, drawLabel);
        } finally {
            c.g.dispose();
            c.g = parent;
        }
    }

    private static void header(StudioCanvas c, StudioDeck deck, StudioCardSkin skin) {
        StudioPool.stack(c, skin, null, 86, 135, .145);
        c.title(c.tr("ui.deckView.ideaPool"), 119, 146, 32, INK);
        String count = c.format(deck.filtered() ? "deck.matches" : "deck.count", "count", deck.count());
        c.text(count, 290, 144, fit(c, count, deck.filtered() ? 110 : 198, 18), GOLD);
        if (deck.filtered()) c.button("deck_clear", c.tr("ui.deckView.clear"), 407, 114, 91, 40, false, false);
        c.button("deck_filter", deck.filtered() ? c.tr("ui.deckView.editFilter") : c.tr("ui.deckView.filter"), 505, 114, 91, 40, false, true);
        c.button("add", c.tr("ui.deckView.addTopic"), 603, 114, 144, 40, false, true);
        c.button("deck_draw", c.tr("caption.execution.draw"), 754, 114, 102, 40, true, false);

        var tabs = Arrays.stream(StudioDeck.Tab.values())
                .filter(tab -> tab != StudioDeck.Tab.PENDING || deck.hasPending()).toList();
        var g = c.g;
        g.setColor(new Color(0xEAE0C5));
        g.fillRoundRect(LEFT, 166, WIDTH, 41, 13, 13);
        for (int i = 0; i < tabs.size(); i++) {
            var tab = tabs.get(i);
            String id = "deck_tab_" + tab.name().toLowerCase(Locale.ROOT);
            int x = LEFT + i * WIDTH / tabs.size();
            int width = LEFT + (i + 1) * WIDTH / tabs.size() - x;
            boolean active = tab == deck.tab();
            c.area(id, x, 166, width, 41, false);
            if (active || c.hovered(id)) {
                g.setPaint(new GradientPaint(x, 166, active ? JADE : PAPER, x, 207, active ? INK : HONEY));
                g.fillRoundRect(x, 166, width, 41, 13, 13);
            } else if (i > 0 && tabs.get(i - 1) != deck.tab()) {
                g.setColor(EDGE);
                g.drawLine(x, 176, x, 197);
            }
            String number = Integer.toString(deck.total(tab));
            int size = fit(c, c.caption(tab.label) + "  " + number, width - 16, 18);
            int start = x + (width - c.width(c.caption(tab.label), size) - 10 - c.width(number, size)) / 2;
            c.text(c.caption(tab.label), start, 193, size, active ? PAPER : INK);
            c.text(number, start + c.width(c.caption(tab.label), size) + 10, 193, size, active ? HONEY : GOLD);
        }
    }

    private static void row(StudioCanvas c, StudioDeck.Row row, int index, StudioCardSkin skin) {
        String id = "deck_row_" + index;
        int y = TOP + index * STEP;
        c.area(id, LEFT, y, WIDTH, HEIGHT, false);
        var g = c.g;
        boolean hot = c.hovered(id);
        g.setColor(new Color(0x195B3814, true));
        g.fillRoundRect(LEFT, y + 2, WIDTH, HEIGHT, 14, 14);
        g.setPaint(new GradientPaint(LEFT, y, row.selected() ? new Color(0xD9ECDA) : PAPER,
                LEFT + WIDTH, y, hot ? new Color(0xFFE6A9) : row.selected() ? new Color(0xF2F6E2) : new Color(0xFAF2DC)));
        g.fillRoundRect(LEFT, y, WIDTH, HEIGHT, 14, 14);
        g.setColor(row.selected() ? JADE : hot ? GOLD : EDGE);
        g.drawRoundRect(LEFT, y, WIDTH - 1, HEIGHT - 1, 14, 14);
        var card = row.card();
        thumbnail(g, skin, card, LEFT + 7, y + 6);
        title(c, card.title(), y);
        g.setColor(row.selected() ? new Color(0xA0BFA5) : EDGE);
        g.drawLine(634, y + 11, 634, y + 56);
        String field = card.field().isBlank() ? c.tr("ui.deckView.noSubject") : StudioPool.preview(card.field());
        StudioPool.excerpt(g, field, 650, y + 26, 162, 17, 1, INK, false);
        metadata(c, row, y + 35);

        g.setColor(row.selected() || hot ? JADE : new Color(0xEAE2C7));
        g.fillOval(816, y + 21, 26, 26);
        g.setColor(row.selected() || hot ? PAPER : INK);
        var stroke = g.getStroke();
        g.setStroke(new BasicStroke(2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.drawPolyline(new int[]{827, 832, 827}, new int[]{y + 29, y + 34, y + 39}, 3);
        g.setStroke(stroke);
    }

    // Keep the original skin for unmatched cards, including the X face of a reappraised manual card.
    private static void thumbnail(Graphics2D parent, StudioCardSkin skin, Card card, int x, int y) {
        var g = (Graphics2D) parent.create();
        try {
            g.translate(x, y);
            g.clip(new RoundRectangle2D.Float(0, 0, 88, 56, 9, 9));
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            var portrait = StudioSubjectArt.portrait(card);
            if (portrait != null) {
                g.drawImage(portrait, -18, 0, 112, 56, null);
                return;
            }
            double scale = 88.0 / StudioSkinAtlas.WIDTH;
            g.scale(scale, scale);
            String badge = card.pendingReview() ? "" : card.badge();
            StudioSkinAtlas.draw(g, skin, badge, 0, badge.length() == 1 ? 0 : -66);
        } finally {
            g.dispose();
        }
    }

    private static void title(StudioCanvas c, String raw, int y) {
        String text = StudioPool.compact(raw, Integer.MAX_VALUE);
        if (text.isEmpty()) text = c.tr("ui.deckView.untitledCard");
        var font = c.metrics(20).getFont();
        var layout = new TextLayout(StudioCard.styled(font, text).getIterator(), c.g.getFontRenderContext());
        c.g.setFont(font);
        StudioPool.excerpt(c.g, text, 176, y + (layout.getAdvance() > 440 ? 27 : 41), 444, 20, 2, INK, true);
    }

    private static void metadata(StudioCanvas c, StudioDeck.Row row, int y) {
        var card = row.card();
        String grade = card.pendingReview() ? c.tr("ui.deckView.unrated") : card.grade();
        if (card.manual()) grade = grade.isBlank() ? c.tr("ui.card.manual") : c.tr("ui.deckView.manual") + grade;
        if (grade.isBlank()) grade = c.tr("ui.deckView.unrated");
        Color ink = card.pendingReview() ? StudioCardArt.PENDING_INK
                : "F".equals(card.grade()) ? new Color(0x833C33) : StudioPool.metal(card.badge()).darker();
        int w = Math.clamp(c.width(grade, 15) + 16, 31, 78);
        c.g.setColor(ink);
        c.g.fillRoundRect(650, y, w, 24, 9, 9);
        int size = fit(c, grade, w - 6, 15);
        c.text(grade, 650 + (w - c.width(grade, size)) / 2, y + 18, size, PAPER);
        StudioPool.excerpt(c.g, c.caption(row.status()), 659 + w, y + 18, 153 - w, 16, 1,
                card.pendingReview() ? StudioCardArt.PENDING_INK : card.started() ? JADE : MUTED, false);
    }

    private static int fit(StudioCanvas c, String text, int width, int size) {
        while (size > 11 && c.width(text, size) > width) size--;
        return size;
    }

    private static void empty(StudioCanvas c, StudioDeck deck, StudioCardSkin skin) {
        StudioPool.stack(c, skin, null, 233, 430, .65);
        boolean blank = deck.total(StudioDeck.Tab.ALL) == 0;
        String label = deck.filtered() ? c.tr("ui.deckView.noMatchingCards") : blank ? c.tr("ui.deckView.yourDeckIsEmpty") : c.tr("ui.deckView.noCardsHereYet");
        String hint = deck.filtered() ? c.tr("ui.deckView.changeTheFilterOrTry")
                : blank ? c.tr("ui.deckView.selectAddTopicOrDraw") : c.tr("ui.deckView.selectATabAboveTo");
        c.title(label, 355, 411, 30, INK);
        c.lines(hint, 356, 454, 452, 19, 2, MUTED);
    }

    private static void footer(StudioCanvas c, StudioDeck deck, boolean canReplay, String drawLabel) {
        c.g.setColor(EDGE);
        c.g.drawLine(LEFT, 665, LEFT + WIDTH, 665);
        c.button("queue_open", c.tr("ui.deckView.queue"), LEFT, 676, 104, 40, false, false);
        c.button("card_skins", c.tr("ui.deckView.cardArt"), 178, 676, 104, 40, false, false);
        if (canReplay) c.button("reveal_replay", c.tr("ui.deckView.replay"), 290, 676, 104, 40, false, false);
        else c.disabledButton(c.tr("ui.deckView.replay"), 290, 676, 104, 40);
        if (!drawLabel.isEmpty()) c.button("draw_view", c.caption(drawLabel), 402, 676, 104, 40, true, true);
        if (deck.page() == 0) c.disabledButton(c.tr("ui.accounts.prev"), 524, 676, 87, 40);
        else c.button("deck_prev", c.tr("ui.accounts.prev"), 524, 676, 87, 40, false, false);
        String pages = (deck.page() + 1) + " / " + deck.pages();
        int size = fit(c, pages, 146, 18);
        c.text(pages, 690 - c.width(pages, size) / 2, 702, size, INK);
        if (deck.page() + 1 == deck.pages()) c.disabledButton(c.tr("ui.accounts.next"), 769, 676, 87, 40);
        else c.button("deck_next", c.tr("ui.accounts.next"), 769, 676, 87, 40, false, false);
    }
}
