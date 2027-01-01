package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;
import java.util.List;

/** Draw the local batch snapshot. No lookup or scheduling happens during painting. */
final class StudioQueueView {
    static final int PAGE_SIZE = 5;
    private static final Color INK = new Color(0x143E37);
    private static final Color GOLD = new Color(0x865416);
    private static final Color MUTED = new Color(0x53665B);
    private static final Color PAPER = new Color(0xFFFAED);
    private static final Color BAND = new Color(0xEDE4CD);

    record Row(String title, String badge, int goal, String status, boolean linked) { }

    record Page(List<Row> rows, int page, int running, int capacity, boolean active,
                boolean canAddAll, boolean canStart) {
        Page {
            rows = List.copyOf(rows);
            page = Math.clamp(page, 0, (rows.size() - 1) / PAGE_SIZE);
        }

        String load() {
            return "研究室并行 " + running + " 篇   ·   " + (capacity < 0 ? "并行篇数不限" : "上限 " + capacity + " 篇");
        }
    }

    private StudioQueueView() { }

    static void paint(StudioCanvas c, Page page) {
        int count = page.rows().size();
        c.title(c.tr("ui.deckView.queue"), 87, 148, 32, INK);
        c.text(c.format("queue.count", "count", count), 236, 146, 18, GOLD);
        c.button("queue_refresh", c.tr("ui.queueView.refresh"), 601, 116, 88, 40, false, false);
        c.button("queue_back", c.tr("ui.queueView.backToTheTopicList"), 700, 116, 135, 40, false, false);

        c.g.setColor(BAND);
        c.g.fillRoundRect(87, 168, 748, 57, 14, 14);
        String load = c.format(page.capacity() < 0 ? "queue.unlimited" : "queue.capacity",
                "running", page.running(), "limit", page.capacity());
        c.text(load, 103, 203, load.length() > 30 ? 15 : 18, INK);
        if (page.active()) {
            c.text(c.tr("ui.queueView.thePostponedItemsRemainIn"), 680, 203, 17, GOLD);
        } else {
            if (page.canAddAll()) c.button("queue_add_all", c.tr("ui.queueView.addFilteredResults"), 508, 177, 164, 38, false, false);
            if (count > 0) c.button("queue_edit", c.tr("ui.queueView.editingQueue"), 683, 177, 136, 38, false, true);
        }

        if (count == 0) {
            c.title(c.tr("ui.queueView.theQueueIsStillEmpty"), 112, 354, 28, INK);
            c.lines(page.canAddAll()
                            ? c.tr("ui.queueView.clickAddToFilterResults")
                            : c.tr("ui.queueView.returnToTheTopicCard"),
                    113, 408, 677, 20, 2, INK);
            c.text(c.tr("ui.queueView.joiningTheTeamOnlyRecords"), 113, 477, 18, GOLD);
        } else {
            int first = page.page() * PAGE_SIZE;
            for (int slot = 0; slot < PAGE_SIZE && first + slot < count; slot++) {
                row(c, page.rows().get(first + slot), first + slot + 1, slot);
            }
            int pages = 1 + (count - 1) / PAGE_SIZE;
            if (page.page() > 0) c.button("queue_prev", c.tr("ui.accounts.prev"), 87, 635, 103, 43, false, false);
            String position = (page.page() + 1) + " / " + pages;
            int size = position.length() > 12 ? 13 : 17;
            int width = c.g.getFontMetrics(c.g.getFont().deriveFont((float) size)).stringWidth(position);
            c.text(position, 280 - width / 2, 663, size, INK);
            if (page.page() + 1 < pages) c.button("queue_next", c.tr("ui.accounts.next"), 370, 635, 103, 43, false, false);
        }

        c.g.setColor(new Color(0xCFBC94));
        c.g.drawLine(88, 619, 834, 619);
        if (page.active()) {
            // A second click at the original Start position must not pause the new batch.
            c.button("queue_pause", c.tr("ui.queueView.suspendReplacement"), 500, 635, 160, 43, true, false);
            c.text(c.tr("ui.queueView.automaticallyReplaceOtherTopicCards"), 89, 715, 17, MUTED);
        } else if (count > 0) {
            if (page.canStart()) c.button("queue_start", c.tr("ui.paperHeader.startResearch"), 675, 635, 160, 43, true, true);
            c.text(c.tr("ui.queueView.theResearchProcessWillConsume"), 89, 715, 17, MUTED);
        }
    }

    private static void row(StudioCanvas c, Row row, int number, int slot) {
        int y = 236 + 76 * slot;
        c.g.setColor(PAPER);
        c.g.fillRoundRect(87, y, 748, 68, 14, 14);
        c.g.setColor(StudioPool.metal(row.badge()).darker());
        c.g.fillRoundRect(102, y + 12, 46, 44, 12, 12);
        if (row.badge().length() == 1) c.title(row.badge(), 117, y + 42, 22, Color.WHITE);
        else StudioPool.excerpt(c.g, StudioPool.preview(row.badge()), 108, y + 40, 38, 15, 1, Color.WHITE, false);

        int width = row.linked() ? 519 : 650;
        String title = row.title();
        // Bound layout work on long titles without dropping the distinguishing final case or parameter.
        if (title.length() > 512) {
            title = title.substring(0, title.offsetByCodePoints(0, 160)) + "…"
                    + title.substring(title.offsetByCodePoints(title.length(), -64));
        }
        c.text(c.tr("ui.queueView.target") + row.goal() + "%", 164, y + 54, 16, GOLD);
        StudioPool.excerpt(c.g, number + ".  " + StudioPool.compact(title, Integer.MAX_VALUE),
                164, y + 27, width, 19, 1, INK, true);
        StudioPool.excerpt(c.g, c.caption(StudioPool.preview(row.status())), 268, y + 54, width - 104, 16, 1, MUTED, false);
        if (row.linked()) c.button("queue_paper_" + slot, c.tr("ui.queueView.openThePaper"), 698, y + 14, 121, 39, false, false);
    }
}
