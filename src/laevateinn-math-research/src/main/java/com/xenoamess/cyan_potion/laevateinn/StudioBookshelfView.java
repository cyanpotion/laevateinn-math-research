package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioBookshelf.Item;
import com.xenoamess.cyan_potion.laevateinn.StudioBookshelf.Tab;
import com.xenoamess.cyan_potion.laevateinn.reading.ReadingShelf.Edition;
import java.awt.Color;
import java.awt.GradientPaint;
import java.util.Locale;

/** The catalog is a game-thread snapshot. No file probing or network access during painting. */
final class StudioBookshelfView {
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x85581D),
            FOIL = new Color(0xF5D28F), PAPER = new Color(0xFFF7E2), RULE = new Color(0xCBB184),
            WINE = new Color(0x762F3B), BLUE = new Color(0x364867), MUTED = new Color(0x52645A);

    private StudioBookshelfView() {}

    static void invitation(StudioCanvas c) {
        var g = c.g;
        g.setColor(new Color(7, 29, 25, 235));
        g.fillRoundRect(922, 557, 458, 181, 22, 22);
        g.setColor(FOIL);
        g.drawRoundRect(929, 564, 444, 167, 16, 16);
        c.boundedTitle(c.tr("bookshelf.title"), 954, 605, 27, 385, FOIL);
        c.boundedText(c.tr("bookshelf.invite"), 954, 640, 18, 385, PAPER);
        c.button("bookshelf_open", c.tr("bookshelf.enter"), 954, 662, 394, 47, true, false);
    }

    static void paint(StudioCanvas c, StudioBookshelf shelf) {
        c.button("bookshelf_papers", c.tr("bookshelf.papers"), 64, 113, 153, 43, false, false);
        c.boundedTitle(c.tr("bookshelf.title"), 241, 146, 29, 296, INK);
        connection(c, shelf.cloud);
        int x = 64, i = 0;
        int[] widths = {208, 171, 150, 140, 166};
        for (Tab tab : Tab.values()) {
            String name = tab.name().toLowerCase(Locale.ROOT);
            c.button("bookshelf_" + name, c.tr("bookshelf." + name), x, 179, widths[i], 43, tab == shelf.tab, false);
            x += widths[i++] + 11;
        }
        if (shelf.search.isBlank()) {
            c.boundedText(c.tr("bookshelf.searchHint"), 966, 207, 16, 263, MUTED);
        } else {
            c.boundedText(shelf.search, 966, 207, 17, 208, INK);
            c.button("bookshelf_clear", "×", 1180, 180, 43, 41, false, false);
        }
        c.button("bookshelf_search", c.tr("bookshelf.search"), 1235, 179, 141, 43, false, true);
        c.g.setColor(RULE);
        c.g.drawLine(65, 239, 1375, 239);
        c.g.drawLine(65, 766, 1375, 766);
        if (shelf.books.isEmpty()) empty(c, shelf);
        else rows(c, shelf);
        detail(c, shelf);
        footer(c, shelf);
    }

    private static void connection(StudioCanvas c, StudioBookshelfCloud cloud) {
        String key = cloud.connected() ? "connected" : cloud.remembered() ? "saved" : "offline";
        c.boundedText(join(c.tr("bookshelf." + key), cloud.username()), 560, 141, 18, 360, GOLD);
        if (cloud.busy()) {
            c.boundedText(cloud.progress(), 930, 141, 16, 300, INK);
            if (cloud.cancellable()) c.button("bookshelf_cancel", c.tr("ui.accountInput.cancel"), 1245, 113, 131, 43, false, true);
            return;
        }
        if (cloud.connected()) {
            c.button("bookshelf_sync", c.tr("bookshelf.sync"), 943, 113, 202, 43, false, true);
        } else if (cloud.configured()) {
            c.button("bookshelf_connect", c.tr("bookshelf.connect"), 943, 113, 202, 43, false, true);
        }
        if (cloud.connected() || cloud.remembered()) {
            c.button("bookshelf_disconnect", c.tr("bookshelf.disconnect"), 1156, 113, 220, 43, false, true);
        } else if (cloud.configured()) {
            c.button("bookshelf_remember", c.tr("bookshelf.remember"), 1156, 113, 220, 43, false, true);
        } else {
            c.boundedText(c.tr("bookshelf.offlineOnly"), 938, 141, 15, 438, MUTED);
        }
    }

    private static void empty(StudioCanvas c, StudioBookshelf shelf) {
        String empty = shelf.scanning() ? "scanning" : !shelf.search.isEmpty() ? "noResults"
                : "empty." + shelf.tab.name().toLowerCase(Locale.ROOT);
        c.boundedTitle(c.tr("bookshelf." + empty), 103, 431, 27, 704, INK);
        String hint = shelf.cloud.configured() ? shelf.tab == Tab.NOTES ? "aboutNotes" : "aboutLocal" : "aboutOffline";
        c.lines(c.tr("bookshelf." + hint),
                104, 481, 698, 20, 4, MUTED);
    }

    private static void rows(StudioCanvas c, StudioBookshelf shelf) {
        int start = shelf.listPage() * StudioBookshelf.ROWS;
        for (int slot = 0; slot < StudioBookshelf.ROWS && start + slot < shelf.books.size(); slot++) {
            Item item = shelf.books.get(start + slot);
            boolean selected = start + slot == shelf.selected;
            boolean online = item.local() == null;
            int y = 253 + 75 * slot;
            String id = "bookshelf_row_" + slot;
            var g = c.g;
            g.setColor(selected ? INK : c.hovered(id) ? new Color(0xF7E1B5) : PAPER);
            g.fillRoundRect(64, y, 802, 68, 12, 12);
            g.setColor(selected ? FOIL : RULE);
            g.drawRoundRect(64, y, 802, 68, 12, 12);
            g.setColor(item.notes() ? WINE : online ? BLUE : selected ? GOLD : INK);
            g.fillRoundRect(81, y + 11, 33, 46, 5, 5);
            g.setColor(FOIL);
            g.drawLine(86, y + 13, 86, y + 55);
            for (int dy : new int[]{18, 22, 48}) g.drawLine(90, y + dy, 110, y + dy);
            c.boundedText((item.favorite() ? "★  " : "") + title(c, item), 130, y + 28, 19, 545, selected ? PAPER : INK);
            String meta = item.sample() ? c.tr("bookshelf.sample") : item.author();
            if (online) meta = join(meta, c.tr("bookshelf.available"));
            else {
                Edition version = item.versions().get(selected ? shelf.edition : shelf.preferred(item));
                meta = join(meta, label(c, version));
                if (version.pages() > 0) meta = join(meta, (version.page() + 1) + " / " + version.pages());
            }
            c.boundedText(meta, 130, y + 53, 15, 545, selected ? FOIL : GOLD);
            String action = c.tr("bookshelf." + (online ? "download" : item.local().lastRead() > 0 ? "resume" : "read"));
            c.area(id, 64, y, 618, 68, false);
            if (online && !canDownload(shelf)) c.disabledButton(action, 688, y + 12, 165, 43);
            else c.button("bookshelf_open_" + slot, action, 688, y + 12, 165, 43, selected, online);
        }
        if (shelf.listPage() > 0) c.button("bookshelf_prev", c.tr("ui.accounts.prev"), 65, 712, 138, 40, false, false);
        if (shelf.listPage() + 1 < shelf.listPages())
            c.button("bookshelf_next", c.tr("ui.accounts.next"), 727, 712, 138, 40, false, false);
        String info = c.format("bookshelf.count", "count", shelf.books.size()) + "    ·    "
                + (shelf.listPage() + 1) + " / " + shelf.listPages();
        c.text(info, 465 - c.width(info, 17) / 2, 739, 17, GOLD);
    }

    private static String join(String a, String b) {
        return a.isBlank() ? b : b.isBlank() ? a : a + "   ·   " + b;
    }

    static String label(StudioCanvas c, Edition edition) {
        String language = switch (edition.language()) {
            case "zh-CN" -> c.tr("bookshelf.chinese");
            case "en" -> c.tr("bookshelf.english");
            default -> edition.language();
        };
        return join(language, edition.format().toUpperCase(Locale.ROOT));
    }

    static String title(StudioCanvas c, Item item) {
        String title = item.title();
        if (!item.notes() || !title.startsWith("Notes from the Study ")) return title;
        String number = title.substring(title.lastIndexOf(' ') + 1);
        if (!number.matches("[0-9]+")) return title;
        return c.format(item.sample() ? "bookshelf.sampleIssue" : "bookshelf.issue", "issue", number);
    }

    private static boolean canDownload(StudioBookshelf shelf) {
        return shelf.cloud.connected() && !shelf.cloud.busy() && !shelf.scanning();
    }

    private static void detail(StudioCanvas c, StudioBookshelf shelf) {
        Item item = shelf.item();
        boolean notes = item == null ? shelf.tab == Tab.NOTES : item.notes();
        var g = c.g;
        g.setPaint(new GradientPaint(893, 255, PAPER, 1330, 760, new Color(0xEFDEB9)));
        g.fillRoundRect(890, 253, 486, 498, 14, 14);
        g.setColor(RULE);
        g.drawRoundRect(891, 254, 484, 496, 14, 14);
        String name = item == null ? c.tr(notes ? "bookshelf.notes" : "bookshelf.title") : title(c, item);
        Color cloth = notes ? WINE : item != null && item.local() == null ? BLUE : INK;
        g.setColor(new Color(0x5539201B, true));
        g.fillRoundRect(1052, 283, 174, 183, 9, 9);
        g.setPaint(new GradientPaint(1046, 276, cloth.brighter(), 1220, 458, cloth.darker()));
        g.fillRoundRect(1046, 276, 174, 182, 7, 7);
        g.setColor(FOIL);
        g.drawRect(1063, 286, 148, 161);
        g.drawRect(1066, 289, 142, 155);
        g.drawLine(1056, 278, 1056, 455);
        for (int y : new int[]{312, 419}) {
            g.drawLine(1083, y, 1127, y);
            g.drawLine(1147, y, 1191, y);
            g.fillPolygon(new int[]{1137, 1142, 1137, 1132}, new int[]{y - 5, y, y + 5, y}, 4);
        }
        var lines = StudioLibrary.titleLines(g, name);
        int y = 372 - 10 * (lines.size() - 1);
        for (var line : lines) {
            String text = c.fitLabel(line, 16, 130);
            c.text(text, 1137 - c.width(text, 16) / 2, y, 16, PAPER);
            y += 20;
        }
        if (item == null) {
            c.boundedTitle(name, 923, 524, 25, 414, INK);
            c.lines(c.tr("bookshelf." + (notes ? "sampleHint" : "formats")), 925, 574, 408, 19, 5, GOLD);
            return;
        }
        c.boundedTitle(name, 918, 501, 23, 428, INK);
        String author = item.author().isBlank() && item.remote() != null ? item.remote().title() : item.author();
        c.boundedText(item.sample() ? join(c.tr("bookshelf.sample"), author) : author, 919, 532, 17, 427, GOLD);
        if (item.local() != null) {
            Edition edition = shelf.version();
            c.boundedText(edition.file().getFileName().toString(), 919, 567, 16, 423, MUTED);
            editions(c, shelf, 917, 586, 430);
            if (edition.pages() > 0) {
                c.boundedText(c.format("bookshelf.position", "page", edition.page() + 1, "total", edition.pages()),
                        919, 660, 17, 218, INK);
            }
            if (item.remote() != null && canDownload(shelf))
                c.button("bookshelf_download", c.tr("bookshelf.update"), 1144, 633, 201, 36, false, true);
            c.button("bookshelf_favorite", c.tr(item.favorite() ? "bookshelf.unfavorite" : "bookshelf.favorite"),
                    918, 686, 183, 44, false, false);
            c.button("bookshelf_read", c.tr(edition.pages() > 0 ? "bookshelf.resume" : "bookshelf.read"),
                    1112, 686, 234, 44, true, false);
        } else {
            var upload = item.remote();
            c.boundedText(upload.title(), 919, 569, 17, 424, INK);
            c.boundedText(upload.fileName(), 919, 600, 16, 424, MUTED);
            String size = upload.size() > 0 ? String.format(Locale.ROOT, "%.1f MiB", upload.size() / 1048576.0) : "";
            c.boundedText(join(size, c.tr("bookshelf.onDemand")), 919, 653, 16, 425, GOLD);
            if (canDownload(shelf))
                c.button("bookshelf_download", c.tr("bookshelf.download"), 918, 686, 428, 44, true, true);
        }
    }

    static void editions(StudioCanvas c, StudioBookshelf shelf, int x, int y, int width) {
        String label = label(c, shelf.version());
        int count = shelf.item().versions().size();
        if (count > 1) {
            c.button("bookshelf_edition_prev", "‹", x, y, 48, 40, false, false);
            c.button("bookshelf_edition_next", "›", x + width - 48, y, 48, 40, false, false);
            label = join(label, (shelf.edition + 1) + " / " + count);
        }
        label = c.fitLabel(label, 17, width - 112);
        c.text(label, x + (width - c.width(label, 17)) / 2, y + 27, 17, INK);
    }

    private static void footer(StudioCanvas c, StudioBookshelf shelf) {
        String[] actions = {"import", "folder", "refresh", "store"};
        int[] widths = {140, 147, 174, 223};
        int x = 64;
        for (int i = 0; i < actions.length; i++) {
            String caption = c.tr("bookshelf." + actions[i]);
            if (shelf.scanning() && i != 3) c.disabledButton(caption, x, 779, widths[i], 41);
            else c.button("bookshelf_" + actions[i], caption, x, 779, widths[i], 41, false, true);
            x += widths[i] + 11;
        }
        c.boundedText(c.tr("bookshelf.formats"), x + 15, 806, 17, 555, MUTED);
        String text = shelf.scanning() ? c.tr("bookshelf.scanning")
                : shelf.cloud.busy() ? shelf.cloud.progress() : shelf.notice;
        c.boundedText(text.isEmpty() ? c.tr("bookshelf.privacy") : text, 66, 852, 17, 1308, text.isEmpty() ? MUTED : GOLD);
    }
}
