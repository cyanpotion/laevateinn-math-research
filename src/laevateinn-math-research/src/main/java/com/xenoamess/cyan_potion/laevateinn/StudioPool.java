package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.LinearGradientPaint;
import java.awt.font.TextLayout;
import java.awt.font.TextMeasurer;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.text.BreakIterator;
import java.util.Locale;

/** Single-card view of the local thought pool and its recoverable trash. */
final class StudioPool {
    private static final Color INK = new Color(0x143E37);
    private static final Color GOLD = new Color(0x865416);
    private static final Color MUTED = new Color(0x53665B);
    private static final Color FOIL = new Color(0xF8E3AA);

    private StudioPool() { }

    static void paint(StudioCanvas c, ResearchSession s) {
        var queue = s.queue.view();
        if (queue != null) {
            StudioQueueView.paint(c, queue);
            return;
        }
        c.title("思维池", 87, 143, 34, INK);
        if (!s.trash) {
            if (s.progress.isEmpty()) c.button("reveal_replay", "重播揭牌", 238, 110, 144, 40, false, false);
            c.button("weights", "领域配比", 393, 110, 144, 40, false, true);
            c.button("add", "手录琉璃卡", 548, 110, 152, 40, true, true);
        }
        c.button("trash_view", s.trash ? "回到思维池" : "垃圾桶", 711, 110, 124, 40, false, false);

        boolean filtered = s.topicFilter.active();
        String count = (filtered ? "匹配 " + s.cards.size() + " 张，共 " : "共 ") + s.poolTotal + " 张";
        if (filtered && s.poolTotal > 9999) count = s.cards.size() + " / " + s.poolTotal + " 张";
        c.text((s.trash ? "垃圾桶" : "选题簿") + "   ·   " + count, 89, 183,
                s.poolTotal > 999 ? 15 : 18, filtered ? GOLD : MUTED);
        if (!s.trash) {
            if (!s.cards.isEmpty()) {
                var selected = s.cards.get(s.selected);
                if (!selected.started() && !selected.grade().equals("冻结")) {
                    if (s.queue.contains(selected.id())) c.text("已入队", 418, 183, 17, GOLD);
                    else if (!s.queue.active()) c.button("queue_add", "入队", 405, 159, 76, 34, false, false);
                }
            }
            c.button("queue_open", "研究队列", 491, 159, 116, 34, false, false);
        }
        if (filtered) c.button("clear_topic_filter", "清除筛选", 618, 159, 118, 34, false, false);
        c.button("topic_filter", "筛选", 747, 159, 88, 34, filtered, true);

        Graphics2D g = c.g;
        g.setColor(new Color(0xEDE4CD));
        g.fillRoundRect(87, 201, 748, 69, 14, 14);
        if (s.trash) {
            c.title("暂存的题目", 108, 244, 21, INK);
            c.text("恢复后，原有题目和审核记录会一同回到思维池。", 289, 243, 17, MUTED);
        } else {
            c.title("联网抽卡", 108, 244, 22, INK);
            c.text("数学大类二区至四区", 223, 242, 17, MUTED);
            if (s.progress.isEmpty()) {
                c.button("draw_10", "十连", 452, 214, 111, 43, true, true);
                c.button("draw_30", "三十连", 575, 214, 111, 43, true, true);
                c.button("draw_100", "一百连", 698, 214, 121, 43, true, true);
            } else {
                c.lines(s.progress, 453, 242, 362, 17, 1, INK);
            }
        }

        g.setColor(new Color(0xCFBC94));
        g.drawLine(88, 621, 834, 621);
        if (s.cards.isEmpty()) {
            plate(c, null, 448);
            if (filtered && s.poolTotal > 0) {
                c.title("没有匹配的题卡", 346, 376, 30, INK);
                c.lines("调整条件，或点「清除筛选」查看全部题卡。", 347, 427, 454, 20, 2, MUTED);
            } else if (s.trash) {
                c.title("暂时没有丢弃的卡片", 346, 376, 30, INK);
                c.lines("在思维池点「移入垃圾桶」后，可以在这里找回题卡。已开题的卡片留在思维池。",
                        347, 427, 454, 20, 3, MUTED);
            } else {
                c.title("从你的第一个问题开始", 346, 376, 30, INK);
                c.lines("不用登录也能开题。点「手录琉璃卡」，首行写题名，换行写下研究问题。",
                        347, 427, 454, 20, 3, MUTED);
                c.lines("想找灵感时，登录并授权后选上方的十连、三十连或一百连。确认资料后才会联网检索。",
                        347, 534, 454, 18, 3, GOLD);
            }
            c.text(s.trash ? "Tab   回到思维池" : "Ctrl + V   手录题目        Tab   查看垃圾桶", 89, 670, 17, MUTED);
            return;
        }

        Card card = s.cards.get(s.selected);
        boolean frozen = card.grade().equals("冻结");
        plate(c, card, 448);
        String state = status(card);
        g.setColor(card.started() ? INK : frozen || s.trash ? MUTED : new Color(0x246B64));
        g.fillRoundRect(321, 291, 104, 35, 10, 10);
        c.text(state, 321 + (104 - 18 * state.length()) / 2, 315, 18, Color.WHITE);
        String origin = card.manual() ? "手录" : "选题审核";
        String grade = card.grade().length() == 1 ? "评级 " + card.grade() : card.grade();
        excerpt(g, origin + "  ·  " + grade + (card.field().isBlank() ? "" : "  ·  " + preview(card.field())),
                438, 316, 222, 17, 1, GOLD, false);
        c.area("card_detail", 87, 282, 748, 330, false);
        boolean inspecting = "card_detail".equals(s.hovered);
        g.setColor(inspecting ? new Color(0x327064) : INK);
        g.fillRoundRect(681, 289, 154, 39, 14, 14);
        c.text("查看完整题目  ›", 698, 315, 18, Color.WHITE);
        excerpt(g, compact(card.title(), Integer.MAX_VALUE), 320, 357, 492, 25, 2, INK, true);
        c.text("问题", 321, 433, 18, GOLD);
        excerpt(g, preview(card.question()), 386, 433, 428, 19, 3, INK, false);
        if (frozen || card.grade().equals("D")) {
            c.text("暂缓原因", 321, 526, 17, GOLD);
            excerpt(g, card.reason().isBlank() ? "尚未登记" : preview(card.reason()), 407, 526, 407, 17, 2, MUTED, false);
            c.text("复评条件", 321, 591, 17, GOLD);
            excerpt(g, card.condition().isBlank() ? "尚未登记" : preview(card.condition()), 407, 591, 407, 17, 1, INK, false);
        } else {
            c.text("依据", 321, 526, 18, GOLD);
            String details = card.evidence().isBlank() && card.reason().isBlank() ? "尚无审核记录。开题前请先核对前作和重合风险。"
                    : card.reason() + "  " + card.evidence();
            excerpt(g, preview(details), 386, 526, 428, 17, 2, MUTED, false);
            c.text("来源", 321, 591, 18, GOLD);
            excerpt(g, card.source().isBlank() ? origin : preview(card.source()), 386, 591, 428, 16, 1, MUTED, false);
        }

        if (s.selected > 0) c.button("previous", "上一张", 87, 642, 103, 44, false, false);
        String number = (s.selected + 1) + " / " + s.cards.size();
        int size = number.length() > 11 ? 13 : 17;
        c.text(number, 253 - g.getFontMetrics(g.getFont().deriveFont((float) size)).stringWidth(number) / 2, 671, size, INK);
        if (s.selected + 1 < s.cards.size()) c.button("next", "下一张", 315, 642, 103, 44, false, false);
        if (s.trash) {
            c.button("restore", "放回思维池", 682, 642, 153, 44, true, false);
        } else {
            if (!card.started()) c.button("trash", "移入垃圾桶", 526, 642, 144, 44, false, false);
            if (!frozen) c.button("start", card.started() ? "回到论文" : "写论文", 682, 642, 153, 44, true, false);
            else c.text("冻结待复评", 711, 671, 17, GOLD);
        }
        c.lines(hint(card), 89, 718, 736, 17, 1, MUTED);
    }

    static String status(Card card) {
        if (card.trashed()) return "已丢弃";
        if (card.started()) return "已开题";
        return switch (card.grade()) {
            case "冻结" -> "暂缓开题";
            case "D" -> "建议暂缓";
            default -> "可复用";
        };
    }

    private static String hint(Card card) {
        if (card.started()) return "已关联原稿。回到论文会打开原有记录，后续抽卡会排除此题。";
        if (card.grade().equals("冻结")) return "本题已冻结。请在「查看完整题目」中核对理由与复评条件。";
        if (card.trashed()) return "垃圾桶中的题卡不参与复用。放回思维池后，原有资料会保留。";
        if (card.grade().length() == 1) return StudioCard.guidance(card) + "。点卡片查看来源和完整审核记录。";
        return "未开题的旧题可在复评后复用。写作前仍须排查前作和本机论文是否重合。";
    }

    // Use the detailed reader's actual font runs. A symbol rendered through Dialog can be
    // much wider than the missing-glyph box measured by the primary CJK font.
    static void excerpt(Graphics2D g, String text, int x, int y, int width, int size, int lines,
                        Color color, boolean keepEnding) {
        if (text.isEmpty()) return;
        var font = g.getFont().deriveFont(Font.PLAIN, (float) size);
        var context = g.getFontRenderContext();
        var measure = new TextMeasurer(StudioCard.styled(font, text).getIterator(), context);
        var clusters = BreakIterator.getCharacterInstance(Locale.ROOT);
        clusters.setText(text);
        var area = (Graphics2D) g.create();
        try {
            area.clipRect(x, y - size - 3, width, (size + 8) * lines + 4);
            area.setColor(color);
            int start = 0;
            for (int row = 0; row < lines && start < text.length(); row++) {
                int end = fit(measure, clusters, start, width - 4);
                String visible = text.substring(start, end);
                if (row + 1 == lines && end < text.length()) {
                    float room = width - 4 - new TextLayout(StudioCard.styled(font, "…").getIterator(), context).getAdvance();
                    if (keepEnding) {
                        // Similar titles often differ only in a final case or parameter.
                        int head = lines == 1 ? fit(measure, clusters, start, room * .65f) : start;
                        if (head > start) room -= measure.getAdvanceBetween(start, head);
                        int tail = text.length();
                        while (tail > head) {
                            int prev = clusters.preceding(tail);
                            if (measure.getAdvanceBetween(prev, text.length()) > room) break;
                            tail = prev;
                        }
                        visible = text.substring(start, head).stripTrailing() + "…" + text.substring(tail).stripLeading();
                    } else {
                        visible = text.substring(start, fit(measure, clusters, start, room)).stripTrailing() + "…";
                    }
                }
                area.drawString(StudioCard.styled(font, visible).getIterator(), x, y + row * (size + 8));
                start = end;
            }
        } finally {
            area.dispose();
        }
    }

    private static int fit(TextMeasurer measure, BreakIterator clusters, int start, float width) {
        int end = measure.getLineBreakIndex(start, width);
        if (!clusters.isBoundary(end)) end = clusters.preceding(end);
        return end > start ? end : clusters.following(start);
    }

    // Keep the original paragraphs in the full card. A long blank paragraph must not bury the question.
    static String preview(String text) {
        return compact(text, 256);
    }

    static String compact(String text, int limit) {
        var result = new StringBuilder();
        boolean space = false;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                space = !result.isEmpty();
                continue;
            }
            if (result.length() >= limit) return result.append('…').toString();
            if (space) result.append(' ');
            result.appendCodePoint(cp);
            space = false;
        }
        return result.toString();
    }

    static Color metal(String badge) {
        return switch (badge) {
            case "A" -> new Color(0xBD8228);
            case "B" -> new Color(0x748797);
            case "C" -> new Color(0x995B38);
            case "D" -> new Color(0x474B4F);
            case "X" -> new Color(0x3C8D8B);
            default -> INK;
        };
    }

    /** Align the visible letter rather than the font's advance box, including the italic X. */
    static void emblem(Graphics2D g, String badge, Font font, int x, int y) {
        var glyph = font.createGlyphVector(g.getFontRenderContext(), badge);
        var bounds = glyph.getVisualBounds();
        g.drawGlyphVector(glyph, (float) (x - bounds.getCenterX()), (float) (y - bounds.getCenterY()));
    }

    /** The pool and paginated reader keep the X on manual cards after reassessment. */
    static void plate(StudioCanvas c, Card card, int centerY) {
        String badge = card == null ? "" : card.badge();
        Color metal = metal(badge);
        Graphics2D g = (Graphics2D) c.g.create();
        try {
            g.translate(193, centerY);
            for (int i = 2; i >= 0; i--) {
                g.rotate(Math.toRadians(-3 * i));
                g.setColor(new Color(0x221D190B, true));
                g.fillRoundRect(-86, -135, 182, 284, 18, 18);
                g.setPaint(new GradientPaint(-80, -138, metal.brighter(), 83, 118, metal.darker()));
                g.fillRoundRect(-91, -142, 182, 284, 18, 18);
                g.setColor(FOIL);
                g.drawRoundRect(-85, -136, 170, 272, 14, 14);
                g.rotate(Math.toRadians(3 * i));
            }
            switch (badge) {
                case "A" -> {
                    g.setPaint(new LinearGradientPaint(-80, -138, 83, 118, new float[]{0, .24f, .4f, .8f, 1},
                            new Color[]{new Color(0x9B5811), new Color(0xFFDE79), metal, metal.darker(), metal}));
                    g.fillRoundRect(-83, -134, 166, 268, 13, 13);
                    g.setColor(FOIL);
                    g.drawRoundRect(-80, -131, 160, 262, 11, 11);
                    rosette(g, 16, 73);
                    rosette(g, 8, 57);
                }
                case "B" -> {
                    g.setColor(new Color(255, 255, 255, 32));
                    for (int y = -128; y < 132; y += 4) g.drawLine(-81, y, 81, y - 4);
                    rosette(g, 10, 70);
                }
                case "C" -> {
                    g.setColor(new Color(0x78462D));
                    g.setStroke(new BasicStroke(3f));
                    g.drawRoundRect(-82, -133, 164, 266, 11, 11);
                    g.setStroke(new BasicStroke(1f));
                    rosette(g, 3, 64);
                }
                case "D" -> {
                    g.setColor(metal.darker());
                    g.fillRoundRect(-84, -135, 168, 270, 14, 14);
                    for (int x : new int[]{-70, 70}) for (int y : new int[]{-119, 119}) {
                        g.setPaint(new GradientPaint(x, y - 5, Color.LIGHT_GRAY, x, y + 6, Color.BLACK));
                        g.fillOval(x - 5, y - 5, 10, 10);
                    }
                }
                case "X" -> glass(g);
                default -> rosette(g, 12, 71);
            }
            if (!badge.equals("X")) jewels(g, badge);
            if (!badge.isEmpty()) {
                if (badge.equals("A")) {
                    g.setPaint(new GradientPaint(0, -40, Color.WHITE, 0, 42, GOLD));
                    g.fillOval(-41, -41, 82, 82);
                }
                g.setColor(INK);
                g.fillOval(-36, -36, 72, 72);
                g.setColor(FOIL);
                g.drawOval(-36, -36, 72, 72);
                if (badge.length() == 1) {
                    emblem(g, badge, new Font(Font.SERIF, badge.equals("X") ? Font.ITALIC : Font.BOLD, 47), 0, 0);
                }
            }
        } finally {
            g.dispose();
        }
        if (badge.equals("冻结")) c.title("冻结", 173, centerY + 7, 20, FOIL);
    }

    private static void rosette(Graphics2D g, int petals, int radius) {
        var transform = g.getTransform();
        g.setColor(new Color(255, 244, 210, 163));
        var petal = new Ellipse2D.Double(-radius, -34, 2 * radius, 68);
        for (int i = 0; i < petals; i++) {
            g.draw(petal);
            g.rotate(Math.PI / petals);
        }
        g.setTransform(transform);
    }

    private static void jewels(Graphics2D g, String badge) {
        boolean ornate = badge.equals("A");
        int size = ornate ? 10 : 6;
        g.setColor(FOIL);
        for (int y : new int[]{-99, 99}) {
            g.fillPolygon(new int[]{0, size / 2, 0, -size / 2}, new int[]{y - size, y, y + size, y}, 4);
            for (int side : new int[]{1, -1}) {
                g.drawLine(9 * side, y, 32 * side, y);
                if (ornate) g.fillOval(39 * side - 2, y - 2, 4, 4);
            }
        }
    }

    private static void glass(Graphics2D g) {
        g.setColor(new Color(219, 255, 248, 84));
        g.fillPolygon(new int[]{-82, 37, -82}, new int[]{-133, -133, 66}, 3);
        g.fillPolygon(new int[]{-82, 82, 82}, new int[]{133, -52, 15}, 3);
        g.setColor(new Color(229, 255, 253, 198));
        g.drawLine(-82, 93, 54, -133);
        g.drawLine(-82, 113, 82, -72);
        Path2D feather = new Path2D.Double();
        feather.moveTo(-15, -71);
        feather.quadTo(-12, -103, 23, -119);
        feather.lineTo(18, -95);
        feather.lineTo(8, -91);
        feather.lineTo(16, -90);
        feather.quadTo(10, -77, -15, -71);
        var transform = g.getTransform();
        g.setStroke(new BasicStroke(2f));
        for (int i = 0; i < 2; i++) {
            g.setColor(INK);
            g.fill(feather);
            g.setColor(FOIL);
            g.drawLine(-23, -61, 14, -107);
            g.rotate(Math.PI);
        }
        g.setTransform(transform);
    }
}
