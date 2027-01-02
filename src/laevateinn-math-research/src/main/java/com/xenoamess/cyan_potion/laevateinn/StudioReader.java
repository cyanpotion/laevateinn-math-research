package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;

/** The page fits the reader's width at 100%. All scroll offsets are in displayed pixels. */
final class StudioReader {
    private static final int WIDTH = 1080, HEIGHT = 620, TOP = 109, DESK_TOP = 170;
    private static final int FIT = 100, ZOOM_STEP = 10;
    static final int STRIDE = 40;
    private static final Color INK = new Color(0x143E37);
    private static final Color GOLD = new Color(0xA76E27);
    private static final Color RULE = new Color(0xD0BD95);

    private StudioReader() { }

    private record Page(int width, int height) {
        static Page scaled(BufferedImage pdf, int zoom) {
            double width = Math.min(WIDTH, pdf.getWidth()) * zoom / 100.0;
            return new Page(Math.max(1, (int) Math.round(width)),
                    Math.max(1, (int) Math.round(pdf.getHeight() * width / pdf.getWidth())));
        }

        int limit() { return Math.max(0, height - HEIGHT); }
        int visible() { return Math.min(height, HEIGHT); }
        int row(float baseline) { return Math.min(height - 1, Math.round(baseline * height)); }
    }

    static int maxOffset(BufferedImage pdf, int zoom) {
        return pdf == null ? 0 : Page.scaled(pdf, zoom).limit();
    }

    static int matchOffset(BufferedImage pdf, int zoom, float baseline) {
        var page = Page.scaled(pdf, zoom);
        return Math.clamp(page.row(baseline) - HEIGHT / 2, 0, page.limit());
    }

    static int wholeZoom(BufferedImage pdf) {
        // A tall page may need less than one manual zoom step to fit.
        long height = (long) pdf.getHeight() * Math.min(WIDTH, pdf.getWidth());
        int zoom = Math.clamp((long) HEIGHT * FIT * pdf.getWidth() / height, 1, FIT);
        // The displayed height rounds to a whole pixel, as in Page.scaled.
        return zoom < FIT && Page.scaled(pdf, zoom + 1).limit() == 0 ? zoom + 1 : zoom;
    }

    static void whole(ResearchSession s) {
        if (s.pdf == null || s.reading != null) return;
        s.readZoom = wholeZoom(s.pdf);
        s.readOffset = 0;
    }

    static void zoom(ResearchSession s, int direction) {
        if (s.pdf == null || s.reading != null) return;
        int min = StudioDeskPdf.active(s) ? Math.min(wholeZoom(s.pdf), ZOOM_STEP) : ZOOM_STEP;
        int zoom = direction == 0 ? FIT : Math.clamp(s.readZoom + Integer.signum(direction) * ZOOM_STEP, min, FIT);
        s.readOffset = zoomOffset(s.pdf, s.readZoom, s.readOffset, zoom);
        s.readZoom = zoom;
    }

    static int zoomOffset(BufferedImage image, int oldZoom, int offset, int zoom) {
        var before = Page.scaled(image, oldZoom);
        var after = Page.scaled(image, zoom);
        // When the whole page is visible, its centre is also the centre of the viewport.
        double center = (Math.clamp(offset, 0, before.limit()) + before.visible() / 2.0) / before.height();
        return Math.clamp(Math.round(center * after.height() - after.visible() / 2.0), 0, after.limit());
    }

    static String position(int offset, int limit) {
        if (limit <= 0) return "整页可见";
        if (offset <= 0) return "页首";
        if (offset >= limit) return "页底";
        return "本页 " + (100L * offset / limit) + "%";
    }

    static void paint(StudioCanvas c, ResearchSession s) {
        if (s.reading != null) {
            s.reading.paint(c, s);
            return;
        }
        boolean desk = StudioDeskPdf.active(s);
        boolean visible = s.pdf != null && s.page >= 0 && s.page < s.pages;
        if (desk) StudioDeskPdf.paint(c, s, visible);
        else {
            c.button("reader_close", c.tr("ui.reader.disableReading"), 1276, 113, 104, 40, true, false);
            if (s.paper != null) c.button("paper_rename", c.tr("ui.accounts.rename"), 60, 103, 104, 36, false, true);
            else c.title(c.tr("ui.reader.paperReading"), 64, 135, 22, INK);
            if (!visible) c.text(c.tr("ui.reader.thereAreNoPagesTo"), 610, 426, 20, INK);
        }
        if (!visible) return;

        int limit = maxOffset(s.pdf, s.readZoom);
        int offset = Math.clamp(s.readOffset, 0, limit);
        int origin = desk ? DESK_TOP : TOP;
        viewport(c, s.pdf, s.readZoom, offset, s.readTools.baseline(s.page), origin,
                value -> s.readOffset = (int) Math.round(value));
        c.text(c.format("reader.version", "number", s.edition), 64, 217, 16, INK);
        c.g.setColor(RULE);
        for (int y : new int[]{193, 259, 495, 654}) c.g.drawLine(61, y, 163, y);
        for (int y : new int[]{348, 447, 563}) c.g.drawLine(1277, y, 1379, y);
        c.title(c.format("reader.page", "number", s.page + 1), 64, 286, 20, INK);
        c.text(c.format("reader.total", "count", s.pages), 64, 310, 16, GOLD);
        c.text(offset > 0 && offset < limit && c.language.english() ? (100L * offset / limit) + "%" : c.caption(position(offset, limit)), 64, 336, 16, INK);
        if (s.page > 0) c.button("previous", c.tr("ui.accounts.prev"), 60, 354, 104, 38, false, false);
        if (s.page + 1 < s.pages) c.button("next", c.tr("ui.accounts.next"), 1276, 354, 104, 38, false, false);
        if (offset > 0) c.button("scroll_up", c.tr("ui.accounts.moveUp"), 1276, 400, 48, 38, false, false);
        if (offset < limit) c.button("scroll_down", c.tr("ui.accounts.moveDown"), 1332, 400, 48, 38, false, false);
        zoomTools(c, s.readZoom, desk ? wholeZoom(s.pdf) : 0);
        if (!desk) editionTools(c, s);
        s.readTools.paint(c, s);
    }

    private static void zoomTools(StudioCanvas c, int zoom, int whole) {
        String label = c.tr("ui.reader.scaling") + zoom + "%";
        c.text(label, 1328 - c.width(label, 17) / 2, 467, 17, INK);
        int min = whole > 0 ? Math.min(whole, ZOOM_STEP) : ZOOM_STEP;
        if (zoom > min) c.button("reader_zoom_out", "−", 1276, 474, 48, 36, false, false);
        else c.disabledButton("−", 1276, 474, 48, 36);
        if (zoom < FIT) c.button("reader_zoom_in", "+", 1332, 474, 48, 36, false, false);
        else c.disabledButton("+", 1332, 474, 48, 36);
        if (whole > 0) {
            c.button("reader_fit", c.tr("ui.reader.suitableWidth"), 1276, 518, 48, 36, zoom == FIT, false);
            c.button("reader_whole", c.tr("ui.reader.entirePage"), 1332, 518, 48, 36, zoom == whole && zoom != FIT, false);
        } else c.button("reader_fit", c.tr("ui.reader.suitableWidth100"), 1276, 518, 104, 36, zoom == FIT, false);
        c.text(c.tr("ui.reader.ctrlScrollWheelForZooming"), 62, 514, 15, INK);
    }

    private static void editionTools(StudioCanvas c, ResearchSession s) {
        if (s.paper == null || s.edition < 1 || s.edition > s.paper.versions().size()) return;
        var versions = s.paper.versions();
        int index = s.edition - 1;
        var clip = c.g.getClip();
        try {
            // Combining marks and fallback glyphs can extend past a measured line.
            c.g.clipRect(60, 143, 110, 47);
            c.lines(StudioPool.preview(s.displayTitle(s.paper)), 61, 159, 102, 15, 2, INK);
        } finally {
            c.g.setClip(clip);
        }
        boolean imported = s.kind == Notebook.Kind.IMPORTED;
        boolean older = index > 0;
        boolean newer = index + 1 < versions.size();
        String status = imported ? c.tr("ui.reader.importingReplicas") : index + 1 < versions.size() ? c.tr("caption.assistants.historicalVersionIsReadOnly") : c.tr("ui.deskPdf.latestArchives");
        c.text(status, 64, 241, 16, GOLD);
        if (!older && !newer) {
            c.text(c.tr("ui.deskPdf.leftAndRightKeysFor"), 64, 536, 15, INK);
            c.text(c.tr("ui.deskPdf.useTheUpAndDown"), 64, 564, 15, INK);
            c.text(c.tr("ui.reader.escReturnsToThePrevious"), 64, 592, 15, INK);
        }
        // Switching editions opens the desk, where editions without a PDF remain accessible.
        if (older) c.button("older", versions.get(index - 1).pdf().isPresent() ? c.tr("ui.desk.previousVersion") : c.tr("ui.reader.previousVersionNonePdfAvailable"),
                60, 524, 104, 38, false, false);
        if (newer) c.button("newer", versions.get(index + 1).pdf().isPresent() ? c.tr("ui.desk.nextVersion") : c.tr("ui.reader.nextVersionNoPdfAvailable"),
                60, older ? 568 : 524, 104, 38, false, false);
        if (older) c.button("diff", c.tr("ui.desk.compareWithThePreviousVersion"), 60, newer ? 612 : 568, 104, 38, false, false);

        // The desktop action opens the paper root. Identify the selected archive inside it
        // without showing an absolute path or querying the filesystem during a repaint.
        versions.get(index).pdf().filter(path -> path.startsWith(s.paper.directory())).ifPresent(path -> {
            var relative = s.paper.directory().relativize(path);
            c.text(c.tr("ui.reader.thisVersionOfTheFile"), 62, 676, 16, GOLD);
            c.lines(relative.toString().replace('\\', '/'), 62, 697, 104, 13, 2, INK);
        });
        c.button("folder", imported ? c.tr("ui.reader.replicaDirectory") : c.tr("ui.reader.tableOfContents"), 1276, 676, 104, 40, false, true);
    }

    static void viewport(StudioCanvas c, BufferedImage image, int zoom, int offset, float baseline, int origin,
                         java.util.function.DoubleConsumer seek) {
        var page = Page.scaled(image, zoom);
        drawPage(c.g, image, page, offset, baseline, origin);
        // Keep the hit target inside the gutter, before the controls at x = 1276.
        StudioScrollBar.paint(c, image, 1265, origin, HEIGHT, Math.max(16, HEIGHT * HEIGHT / page.height()),
                offset, page.limit(), seek, RULE, GOLD);
    }

    private static void drawPage(Graphics2D canvas, BufferedImage pdf, Page page, int offset, float baseline, int origin) {
        int w = page.width(), h = page.height(), visible = page.visible();
        int x = (1440 - w) / 2;
        int y = origin + (HEIGHT - visible) / 2;
        Graphics2D g = (Graphics2D) canvas.create();
        try {
            g.setColor(new Color(38, 27, 15, 45));
            g.fillRect(x + 3, y + 4, w, visible);
            g.setColor(RULE);
            g.drawRect(x - 1, y - 1, w + 1, visible + 1);
            int row = page.row(baseline) - offset;
            if (baseline >= 0 && row >= 0 && row < visible) {
                // Keep the marker in the margin, outside both the original pixels and the controls.
                g.setColor(GOLD);
                g.fillPolygon(new int[]{x - 13, x - 3, x - 13}, new int[]{y + row - 6, y + row, y + row + 6}, 3);
            }
            g.clipRect(x, y, w, visible);
            if (w == pdf.getWidth() || w == 1 || h == 1) {
                g.drawImage(pdf, x, y - offset, w, h, null);
            } else {
                // Map the outer pixel centers exactly. Standard edge-to-edge scaling can
                // discard a thin rule at the top or bottom when shrinking a wide page.
                double sx = (w - 1.0) / (pdf.getWidth() - 1.0);
                double sy = (h - 1.0) / (pdf.getHeight() - 1.0);
                var scale = new AffineTransform(sx, 0, 0, sy, x + (1 - sx) / 2, y - offset + (1 - sy) / 2);
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(pdf, scale, null);
            }
        } finally {
            g.dispose();
        }
    }
}
