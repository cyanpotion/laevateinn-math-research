package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.reading.BookReader;
import com.xenoamess.cyan_potion.laevateinn.reading.ReadingShelf;
import com.xenoamess.cyan_potion.laevateinn.reading.ReadingShelf.Edition;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;

/** A document belongs to this visit only. The decoder and close run on the same worker. */
final class StudioBookReader implements AutoCloseable {
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x89591C);
    private final ResearchSession room;
    private final Edition edition;
    private final BiConsumer<Integer, Integer> save;
    private final ExecutorService decoding =
            Executors.newSingleThreadExecutor(Thread.ofVirtual().name("bookshelf-page").factory());
    private BookReader document; // Worker only.
    private Future<?> pending;
    private boolean closed, failed, whole;
    private BufferedImage image;
    int page, pages, offset, zoom = 80;

    StudioBookReader(ResearchSession room, Edition edition, int initialPage, BiConsumer<Integer, Integer> save) {
        this.room = room;
        this.edition = edition;
        this.save = save;
        load(initialPage);
    }

    boolean busy() { return pending != null; }

    private void load(int target) {
        if (busy() || closed || pages != 0 && (target < 0 || target >= pages || target == page)) return;
        failed = false;
        pending = decoding.submit(() -> {
            try {
                if (document == null) document = BookReader.open(ReadingShelf.checkedFile(edition.file()));
                int total = document.pageCount();
                int index = Math.clamp(target, 0, total - 1);
                BufferedImage rendered = document.render(index, 1080);
                room.accountUpdate(() -> {
                    if (closed || room.quitting()) return;
                    pending = null;
                    image = rendered;
                    page = index;
                    pages = total;
                    offset = 0;
                    if (whole) zoom = StudioReader.wholeZoom(image);
                    save.accept(index, total);
                });
            } catch (IOException | RuntimeException unavailable) {
                room.accountUpdate(() -> {
                    pending = null;
                    failed = true;
                });
            }
        });
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (pending != null) pending.cancel(true);
        decoding.execute(() -> {
            if (document != null) document.close();
        });
        decoding.shutdown();
        image = null;
    }

    boolean action(String id) {
        if (image == null) return false;
        int limit = StudioReader.maxOffset(image, zoom);
        switch (id) {
            case "bookshelf_page_prev" -> load(page - 1);
            case "bookshelf_page_next" -> load(page + 1);
            case "bookshelf_up" -> offset = Math.max(0, offset - StudioReader.STRIDE);
            case "bookshelf_down" -> offset = Math.min(limit, offset + StudioReader.STRIDE);
            case "bookshelf_zoom_in" -> zoom(zoom + 10);
            case "bookshelf_zoom_out" -> zoom(zoom - 10);
            case "bookshelf_fit" -> zoom(100);
            case "bookshelf_whole" -> {
                whole = true;
                zoom = StudioReader.wholeZoom(image);
                offset = 0;
            }
            case "HOME" -> load(0);
            case "END" -> load(pages - 1);
            default -> { return false; }
        }
        return true;
    }

    private void zoom(int target) {
        whole = false;
        int next = Math.clamp(target, Math.min(10, StudioReader.wholeZoom(image)), 100);
        offset = StudioReader.zoomOffset(image, zoom, offset, next);
        zoom = next;
    }

    void paint(StudioCanvas c, String title, String label, String warning) {
        c.button("bookshelf_close", c.tr("bookshelf.back"), 61, 112, 110, 42, false, false);
        c.boundedTitle(title, 185, 142, 25, 781, INK);
        c.boundedText(label, 988, 141, 18, 390, GOLD);
        c.g.setColor(new Color(0xC9AE7D));
        c.g.drawLine(61, 799, 1378, 799);
        if (image != null) {
            StudioReader.viewport(c, image, zoom, offset, -1, 168, value -> offset = (int) Math.round(value));
            int end = StudioReader.maxOffset(image, zoom);
            c.boundedTitle(c.format("reader.page", "number", page + 1), 62, 278, 21, 104, INK);
            c.boundedText(c.format("reader.total", "count", pages), 62, 309, 16, 104, GOLD);
            if (!busy() && page > 0)
                c.button("bookshelf_page_prev", c.tr("ui.accounts.prev"), 60, 354, 104, 40, false, false);
            if (!busy() && page + 1 < pages)
                c.button("bookshelf_page_next", c.tr("ui.accounts.next"), 1276, 354, 104, 40, false, false);
            if (offset > 0)
                c.button("bookshelf_up", c.tr("ui.accounts.moveUp"), 1276, 408, 48, 36, false, false);
            if (offset < end)
                c.button("bookshelf_down", c.tr("ui.accounts.moveDown"), 1332, 408, 48, 36, false, false);
            c.text(zoom + "%", 1303, 484, 19, INK);
            if (zoom > Math.min(10, StudioReader.wholeZoom(image)))
                c.button("bookshelf_zoom_out", "−", 1276, 496, 48, 36, false, false);
            else c.disabledButton("−", 1276, 496, 48, 36);
            if (zoom < 100)
                c.button("bookshelf_zoom_in", "+", 1332, 496, 48, 36, false, false);
            else c.disabledButton("+", 1332, 496, 48, 36);
            c.button("bookshelf_fit", c.tr("ui.reader.suitableWidth100"), 1276, 543, 104, 36, !whole && zoom == 100, false);
            c.button("bookshelf_whole", c.tr("ui.reader.entirePage"), 1276, 590, 104, 36, whole, false);
            c.boundedText(c.tr("ui.reader.ctrlScrollWheelForZooming"), 1276, 658, 15, 104, GOLD);
        }
        String status = failed ? c.tr("bookshelf.unreadable") : busy() ? c.tr("bookshelf.rendering")
                : !warning.isEmpty() ? warning : c.tr("bookshelf.keys");
        c.boundedText(status, 65, 841, 18, 920, failed || !warning.isEmpty() ? new Color(0x933A24) : INK);
    }
}
