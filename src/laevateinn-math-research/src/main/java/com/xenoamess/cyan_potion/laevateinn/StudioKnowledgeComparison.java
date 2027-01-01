package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;

/** Two verified excerpts, held only while their private report is open. */
final class StudioKnowledgeComparison {
    static final String TITLE = "跨篇对照";
    private static final Color INK = new Color(0x143e37), HONEY = new Color(0x794a15);
    private static final int WIDTH = 646, SIZE = 19;
    final Column left, right;

    StudioKnowledgeComparison(String target, String original) {
        left = new Column(target);
        right = new Column(original);
    }

    void paint(StudioCanvas c) {
        c.title(TITLE, 78, 156, 32, INK);
        c.text(c.tr("ui.knowledgeComparison.pleaseCheckEachItemIn"), 258, 153, 19, HONEY);
        c.button("knowledge_source", c.tr("ui.knowledge.backToTheResults"), 1035, 122, 166, 42, true, true);
        c.button("report_close", c.tr("ui.calendarView.close"), 1218, 122, 137, 42, false, false);
        left.paint(c, 64, "knowledge_left", c.tr("ui.knowledgeComparison.currentTarget"), new Color(0xfffaee));
        right.paint(c, 730, "knowledge_right", c.tr("ui.knowledgeComparison.sourceTheOriginalText"), new Color(0xeff5ea));
    }

    void turn(String id) {
        var column = id.startsWith("knowledge_left") ? left : right;
        column.page = Math.clamp(column.page + (id.endsWith("_next") ? 1 : -1), 0, column.pages.count() - 1);
    }

    static final class Column {
        final String text;
        private StudioOpeningPages pages;
        private int page;

        Column(String text) { this.text = text; }

        int page() { return page; }

        private void paint(StudioCanvas c, int x, String id, String title, Color background) {
            var metrics = c.metrics(SIZE);
            if (pages == null) pages = new StudioOpeningPages(text, WIDTH - 54, metrics);
            c.g.setColor(background);
            c.g.fillRoundRect(x, 181, WIDTH, 530, 20, 20);
            c.g.setColor(new Color(0xc39a62));
            c.g.drawRoundRect(x, 181, WIDTH, 530, 20, 20);
            c.g.drawLine(x + 22, 228, x + WIDTH - 22, 228);
            c.title(title, x + 24, 214, 24, INK);
            var rows = pages.rows(text, page, metrics);
            for (int i = 0; i < rows.size(); i++) {
                String row = rows.get(i);
                Color ink = switch (row) {
                    case "登记的结论原句", "适用前提", "证明方法", "原稿定位", "存档源码", "导入 PDF 的文字层" -> HONEY;
                    default -> INK;
                };
                c.text(row, x + 24, 255 + i * 25, SIZE, ink);
            }
            if (page > 0) c.button(id + "_prev", c.tr("ui.accounts.prev"), x + 24, 653, 136, 42, false, true);
            if (page + 1 < pages.count())
                c.button(id + "_next", c.tr("ui.accounts.next"), x + WIDTH - 160, 653, 136, 42, false, true);
            String position = (page + 1) + "  /  " + pages.count();
            c.text(position, x + (WIDTH - c.width(position, 18)) / 2, 681, 18, HONEY);
        }
    }
}
