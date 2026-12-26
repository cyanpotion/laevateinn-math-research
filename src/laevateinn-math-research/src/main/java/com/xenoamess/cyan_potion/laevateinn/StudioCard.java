package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.text.AttributedString;
import java.util.ArrayList;
import java.util.List;

/** Paginated reading view. The provenance and research grade remain visible on every page. */
final class StudioCard {
    private static final Color INK = new Color(0x143E37);
    private static final Color GOLD = new Color(0x734711);
    private static final Color RULE = new Color(0xD9C7A3);
    private static final int ROWS = 14;
    private static final int TEXT_WIDTH = 842;

    private StudioCard() { }

    /** Paint a zero-based page and return the total page count. */
    static int paint(StudioCanvas c, Card card, int page) {
        Graphics2D g = c.g;
        g.setColor(RULE);
        g.drawLine(339, 129, 339, 707);
        g.drawLine(372, 650, 1353, 650);
        c.title("选题档案", 121, 164, 36, INK);
        StudioPool.plate(c, card, 349);
        String status = card.trashed() ? "垃圾桶" : card.started() ? "已开题" : "未开题";
        c.text((card.manual() ? "手录" : "抽取") + "    ·    " + status, 118, 545, 20, INK);
        c.text("研究评级    " + card.grade(), 118, 588, 20, GOLD);
        Font body = g.getFont();
        c.button("card_close", "收起详情", 102, 655, 182, 48, true, false);

        List<Line> lines = new ArrayList<>();
        section(lines, g, body.deriveFont(Font.BOLD, 23f), "题名", card.title());
        section(lines, g, body, "主领域", card.field().isBlank() ? "未指定" : card.field());
        section(lines, g, body, "研究问题", card.question());
        section(lines, g, body, "来源", card.source());
        section(lines, g, body, "取舍依据", card.reason());
        section(lines, g, body, "证据", card.evidence());
        section(lines, g, body, "复评条件", card.condition());
        if (!card.batchId().isBlank()) section(lines, g, body, "审核批次", card.batchId());
        if (card.started()) section(lines, g, body, "关联论文", card.paperId());

        int pages = Math.ceilDiv(lines.size(), ROWS);
        page = Math.clamp(page, 0, pages - 1);
        int first = page * ROWS;
        for (int i = first; i < Math.min(lines.size(), first + ROWS); i++) {
            int y = 160 + 35 * (i - first);
            Line line = lines.get(i);
            if (i == first || line.first()) {
                if (i != first) {
                    g.setColor(RULE);
                    g.drawLine(373, y - 25, 1352, y - 25);
                }
                c.text(line.label() + (line.first() ? "" : " · 续"), 374, y, 19, GOLD);
            }
            g.setColor(INK);
            g.setFont(line.font());
            g.drawString(line.text(), 506, y);
        }
        if (page > 0) c.button("card_prev", "上一页", 374, 665, 143, 43, false, false);
        c.text((page + 1) + "   /   " + pages, 826, 694, 19, INK);
        if (page + 1 < pages) c.button("card_next", "下一页", 1207, 665, 144, 43, false, false);
        return pages;
    }

    private record Line(String label, String text, Font font, boolean first) { }

    private static void section(List<Line> lines, Graphics2D g, Font font, String label, String text) {
        boolean first = true;
        String value = text.isBlank() ? "暂无记录" : text.replace("\t", "    ");
        for (String paragraph : value.split("\\R", -1)) {
            if (paragraph.isEmpty()) {
                lines.add(new Line(label, "", font, first));
                first = false;
                continue;
            }
            AttributedString source = new AttributedString(paragraph);
            source.addAttribute(TextAttribute.FONT, font);
            var measurer = new LineBreakMeasurer(source.getIterator(), g.getFontRenderContext());
            while (measurer.getPosition() < paragraph.length()) {
                int start = measurer.getPosition();
                int end = measurer.nextOffset(TEXT_WIDTH);
                lines.add(new Line(label, paragraph.substring(start, end), font, first));
                measurer.setPosition(end);
                first = false;
            }
        }
    }
}
