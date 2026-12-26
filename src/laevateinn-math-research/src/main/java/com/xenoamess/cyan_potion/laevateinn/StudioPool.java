package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;

/** Single-card view of the local thought pool and its recoverable trash. */
final class StudioPool {
    private static final Color INK = new Color(0x143E37);
    private static final Color GOLD = new Color(0xA76E27);
    private static final Color MUTED = new Color(0x53665B);
    private static final Color FOIL = new Color(0xF8E3AA);

    private StudioPool() { }

    static void paint(StudioCanvas c, ResearchSession s) {
        c.title("思维池", 87, 170, 36, INK);
        c.text(s.trash ? "垃圾桶" : "选题簿", 213, 167, 18, GOLD);
        if (!s.trash) {
            c.button("weights", "领域配比", 393, 136, 144, 44, false, true);
            c.button("add", "手录琉璃卡", 548, 136, 152, 44, true, true);
        }
        c.button("trash_view", s.trash ? "回到思维池" : "垃圾桶", 711, 136, 124, 44, false, false);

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
            c.title(s.trash ? "垃圾桶是空的" : "从一个问题开始", 346, 376, 30, INK);
            c.lines(s.trash ? "移入垃圾桶的卡片会留在这里，随时可以放回去。"
                            : "点「手录琉璃卡」，第一行写题名，换行写下你想研究的问题。手录时不需要登录。",
                    347, 427, 454, 20, 3, MUTED);
            if (!s.trash) {
                c.lines("也可以选一次连抽，填入研究方向，预览要发送的资料后再决定是否检索。",
                        347, 534, 454, 18, 3, GOLD);
            }
            c.text(s.trash ? "Tab   回到思维池" : "Ctrl + V   手录题目        Tab   查看垃圾桶", 89, 670, 17, MUTED);
            return;
        }

        Card card = s.cards.get(s.selected);
        boolean frozen = card.grade().equals("冻结");
        plate(c, card, 448);
        String state = card.started() ? "已开题" : frozen ? "冻结" : card.grade().equals("待评")
                ? "待评" : "评级 " + card.grade();
        String origin = card.manual() ? "手录" : "选题审核";
        c.lines(origin + "   ·   " + state + (card.field().isBlank() ? "" : "   ·   " + card.field()),
                321, 317, 338, 17, 1, GOLD);
        c.button("card_detail", "查看完整题目", 681, 289, 154, 39, false, false);
        c.lines(card.title(), 320, 357, 507, 25, 2, INK);
        c.text("问题", 321, 433, 18, GOLD);
        c.lines(card.question(), 386, 433, 442, 19, 3, INK);
        c.text("依据", 321, 526, 18, GOLD);
        String details = card.evidence().isBlank() ? "尚无审核记录。开题前请先核对前作和重合风险。"
                : card.reason() + "  " + card.evidence();
        c.lines(details, 386, 526, 442, 17, 2, MUTED);
        c.text("来源", 321, 591, 18, GOLD);
        c.lines(card.source().isBlank() ? origin : card.source(), 386, 591, 442, 16, 1, MUTED);

        if (s.selected > 0) c.button("previous", "上一张", 87, 642, 103, 44, false, false);
        c.text((s.selected + 1) + " / " + s.cards.size(), 210, 671, 17, INK);
        if (s.selected + 1 < s.cards.size()) c.button("next", "下一张", 315, 642, 103, 44, false, false);
        if (s.trash) {
            c.button("restore", "放回思维池", 682, 642, 153, 44, true, false);
        } else {
            if (!card.started()) c.button("trash", "移入垃圾桶", 526, 642, 144, 44, false, false);
            if (!frozen) c.button("start", card.started() ? "回到论文" : "写论文", 682, 642, 153, 44, true, false);
            else c.text("冻结待复评", 711, 671, 17, GOLD);
        }
    }

    /** A foil-stamped card with a geometric rosette. Empty views only show the reverse. */
    static void plate(StudioCanvas c, Card card, int centerY) {
        String badge = card == null ? "" : card.badge();
        String material = switch (badge) {
            case "X" -> "琉璃";
            case "A" -> "黄金";
            case "B" -> "白银";
            case "C" -> "青铜";
            case "D" -> "黑铁";
            case "" -> "";
            default -> "冻结";
        };
        Color metal = switch (badge) {
            case "A" -> new Color(0xBD8228);
            case "B" -> new Color(0x748797);
            case "C" -> new Color(0x995B38);
            case "D" -> new Color(0x474B4F);
            case "X" -> new Color(0x3C8D8B);
            default -> INK;
        };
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
            g.setStroke(new BasicStroke(1.2f));
            g.drawRoundRect(-81, -132, 162, 264, 11, 11);
            g.translate(0, -9);
            g.setColor(new Color(255, 240, 188, 130));
            for (int i = 0; i < 12; i++) {
                g.draw(new Ellipse2D.Double(-71, -34, 142, 68));
                g.rotate(Math.PI / 12);
            }
            g.rotate(-Math.PI);
            g.setColor(FOIL);
            for (int y : new int[]{-91, 91}) {
                Path2D star = new Path2D.Double();
                star.moveTo(0, y - 13);
                star.lineTo(5, y);
                star.lineTo(0, y + 13);
                star.lineTo(-5, y);
                star.closePath();
                g.fill(star);
                g.drawLine(-36, y, 36, y);
            }
            if (badge.length() == 1) {
                g.setColor(INK);
                g.fillOval(-36, -36, 72, 72);
                g.setColor(FOIL);
                g.drawOval(-36, -36, 72, 72);
                g.setFont(new Font(Font.SERIF, Font.BOLD, 47));
                g.drawString(badge, -g.getFontMetrics().stringWidth(badge) / 2, 17);
            }
        } finally {
            g.dispose();
        }
        if (!material.isEmpty()) c.title(material, 173, centerY + 117, 20, FOIL);
    }
}
