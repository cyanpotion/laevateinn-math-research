package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioThreadPanel.Page;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Snapshot;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;

import java.awt.Color;
import java.awt.GradientPaint;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.StudioThreadPanel.ROWS;

/** Match the chat notebook. Control IDs are local row numbers, never native IDs or text. */
final class StudioThreadView {
    private static final Color INK = new Color(0x153f38), RULE = new Color(0xd8c299),
            MUTE = new Color(0x50675c), WARM = new Color(0x89501e), LIGHT = new Color(0xfffcf3);

    private StudioThreadView() { }

    static void paint(StudioCanvas c, Page page, List<Turn> turns, Snapshot snapshot, int first, int selected,
                      int count, boolean nativeReady, boolean busy, boolean writing, boolean stale,
                      String hint, boolean desk) {
        c.controls.clear();
        var g = c.g;
        g.setColor(new Color(4, 22, 16, 110));
        g.fillRoundRect(38, 38, 829, 843, 41, 41);
        g.setPaint(new GradientPaint(45, 150, LIGHT, 840, 864, new Color(0xf5e9d1)));
        g.fillRoundRect(32, 28, 824, 844, 38, 38);
        g.setColor(RULE);
        g.drawRoundRect(32, 28, 824, 844, 38, 38);
        g.drawLine(64, 123, 823, 123);
        g.drawLine(64, 759, 823, 759);
        String title = switch (page) {
            case HOME -> desk ? "threads.deskTitle" : "threads.title";
            case LOCAL -> "threads.local";
            case NATIVE -> "threads.native";
            case QUEUE -> "threads.queue";
            case REMOVE -> "threads.remove";
            case REVERT -> "threads.confirmTitle";
            case RESET -> "threads.reset";
        };
        c.boundedTitle(c.tr(title), 70, 89, 31, 550, INK);
        if (!writing) c.button("threads_back", c.tr(page == Page.HOME || busy ? "threads.close" : "threads.back"),
                651, 54, 166, 45, false, true);
        if (busy) {
            c.lines(c.tr("threads.checking"), 72, 198, 734, 21, 3, MUTE);
            return;
        }
        if (stale) {
            c.lines(c.tr(hint), 72, 198, 734, 21, 4, WARM);
            return;
        }
        switch (page) {
            case HOME -> home(c, turns.size(), nativeReady, desk);
            case RESET -> {
                c.lines(c.tr("threads.resetWarn"), 72, 192, 730, 20, 8, MUTE);
                c.button("threads_cancel", c.tr("threads.cancel"), 76, 664, 200, 50, false, true);
                c.button("threads_confirm", c.tr("threads.reset"), 446, 664, 300, 50, true, true);
            }
            case QUEUE, LOCAL, NATIVE -> {
                boolean queue = page == Page.QUEUE;
                c.boundedText(c.format(queue ? "threads.entries" : "threads.turns", "count", count),
                        72, 176, 20, queue ? 330 : 735, INK);
                if (queue) {
                    c.button("threads_refresh", c.tr("threads.refresh"), 460, 142, 154, 42, false, true);
                    c.button("threads_add", c.tr("threads.add"), 626, 142, 191, 42, true, true);
                }
                if (count == 0) c.lines(c.tr(queue ? "threads.emptyQueue" : "threads.empty"),
                        72, 249, 734, 20, 3, MUTE);
                for (int row = first; row < count && row - first < ROWS; row++) {
                    int y = 204 + (row - first) * 94;
                    g.setColor(LIGHT);
                    g.fillRoundRect(66, y, 755, 84, 17, 17);
                    g.setColor(RULE);
                    g.drawRoundRect(66, y, 755, 84, 17, 17);
                    if (queue) queueRow(c, snapshot, row, y, desk);
                    else {
                        int number = (desk ? count : turns.size()) - row;
                        c.boundedText(c.format("threads.turn", "number", number), 82, y + 30, 18, 490, WARM);
                        String detail = desk ? c.tr("threads.deskTurn") : turns.get(number - 1).question();
                        c.boundedText(StudioPool.preview(detail), 82, y + 62, 19, 500, INK);
                        c.button("threads_turn_" + row, c.tr("threads.choose"), 594, y + 19, 212, 46, false, true);
                    }
                }
                if (count > ROWS) {
                    if (first > 0) c.button("threads_prev", c.tr("ui.accounts.prev"), 72, 695, 155, 42, false, true);
                    if (count - first > ROWS) c.button("threads_next", c.tr("ui.accounts.next"), 662, 695, 155, 42, false, true);
                    var label = (1 + first / ROWS) + " / " + Math.ceilDiv(count, ROWS);
                    c.text(label, 444 - c.width(label, 18) / 2, 724, 18, MUTE);
                }
                if (hint.isEmpty()) hint = queue ? (desk ? "threads.deskQueueHint" : "threads.queueHint") : "threads.chooseHint";
            }
            case REVERT, REMOVE -> {
                boolean remove = page == Page.REMOVE;
                int size = desk ? snapshot.turnIds().size() : turns.size();
                String action = remove ? c.format("threads.removeNumber", "number", selected + 1)
                        : c.format("threads.revertCount", "first", selected + 1, "last", size);
                c.boundedTitle(action, 72, 200, 25, 730, INK);
                String detail = remove ? safeText(c, snapshot.queue().get(selected).text())
                        : desk ? c.tr("threads.deskTurn") : turns.get(selected).question();
                c.lines(detail, 72, 260, 730, 19, 7, MUTE);
                c.lines(c.tr(remove ? "threads.removeHint" : desk ? "threads.deskWarn" : "threads.branchWarn"),
                        72, 482, 730, 19, 5, WARM);
                c.button("threads_cancel", c.tr("threads.cancel"), 76, 664, 200, 50, false, true);
                c.button("threads_confirm", c.tr(remove ? "threads.remove" : "threads.confirm"), 446, 664, 266, 50, true, true);
            }
        }
        if (!hint.isEmpty()) c.lines(c.tr(hint), 72, 797, 735, 17, 3, WARM);
    }

    private static void home(StudioCanvas c, int count, boolean ready, boolean desk) {
        c.boundedTitle(c.tr(desk ? "threads.writer" : "threads.localHistory"), 72, 180, 24, 736, INK);
        if (desk) {
            c.lines(c.tr("threads.deskScope"), 72, 225, 725, 19, 3, MUTE);
            button(c, "reset", "reset", 72, 301, 300, ready);
        }
        else {
            c.lines(c.format("threads.localHint", "count", count), 72, 225, 725, 19, 3, MUTE);
            button(c, "local", "local", 72, 301, 283, count > 0);
        }
        c.g.setColor(RULE);
        c.g.drawLine(72, 379, 812, 379);
        c.boundedTitle(c.tr("threads.codex"), 72, 434, 24, 736, INK);
        c.lines(c.tr(ready ? (desk ? "threads.deskRestore" : "threads.nativeHint")
                : desk ? "threads.noWriter" : "threads.unavailable"), 72, 479, 725, 19, 5, MUTE);
        button(c, "resume", desk ? "verify" : "resume", 72, 642, 230, ready);
        button(c, "native", "native", 314, 642, 243, ready);
        button(c, "queue", "queue", 569, 642, 242, ready);
    }

    private static void button(StudioCanvas c, String id, String key, int x, int y, int width, boolean enabled) {
        if (enabled) c.button("threads_" + id, c.tr("threads." + key), x, y, width, 48, false, true);
        else c.disabledButton(c.tr("threads." + key), x, y, width, 48);
    }

    private static String safeText(StudioCanvas c, String text) {
        return StudioDialogue.safe(text) ? text : c.tr("threads.redacted");
    }

    private static void queueRow(StudioCanvas c, Snapshot snapshot, int row, int y, boolean desk) {
        String text = snapshot.queue().get(row).text();
        c.boundedText((row + 1) + "   " + StudioPool.preview(safeText(c, text)), 82, y + 28, 18, 708, INK);
        if (StudioDialogue.safe(text)) {
            c.button("threads_take_" + row, c.tr(desk ? "threads.copy" : "threads.take"), 82, y + 39, 197, 35, true, true);
            c.button("threads_edit_" + row, c.tr("threads.edit"), 289, y + 39, 113, 35, false, true);
        }
        if (row > 0) c.button("threads_up_" + row, c.tr("threads.up"), 412, y + 39, 118, 35, false, true);
        if (row + 1 < snapshot.queue().size())
            c.button("threads_down_" + row, c.tr("threads.down"), 540, y + 39, 129, 35, false, true);
        c.button("threads_remove_" + row, c.tr("threads.remove"), 679, y + 39, 125, 35, false, true);
    }
}
