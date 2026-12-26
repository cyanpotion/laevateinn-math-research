package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;

/** Full-width view of the already rendered PDF page. Offsets are in displayed pixels. */
final class StudioReader {
    private static final int WIDTH = 1080, HEIGHT = 620, TOP = 109;
    // Keep an overlap so a line of mathematics split at the bottom reappears in context.
    static final int STRIDE = HEIGHT - 100;
    private static final Color INK = new Color(0x143E37);
    private static final Color GOLD = new Color(0xA76E27);
    private static final Color RULE = new Color(0xD0BD95);

    private StudioReader() { }

    private static int height(BufferedImage pdf) {
        if (pdf.getWidth() <= WIDTH) return pdf.getHeight();
        return Math.max(1, (int) Math.round(pdf.getHeight() * (double) WIDTH / pdf.getWidth()));
    }

    static int maxOffset(BufferedImage pdf) {
        return pdf == null ? 0 : Math.max(0, height(pdf) - HEIGHT);
    }

    static String position(int offset, int limit) {
        if (limit <= 0) return "整页可见";
        if (offset <= 0) return "页首";
        if (offset >= limit) return "页底";
        return "本页 " + (100L * offset / limit) + "%";
    }

    static void paint(StudioCanvas c, ResearchSession s) {
        c.button("reader_close", "关闭阅读", 1276, 122, 104, 43, true, false);
        c.title("论文阅读", 69, 153, 22, INK);
        if (s.pdf == null || s.page < 0 || s.page >= s.pages) {
            c.text("当前没有可阅读的书页。", 610, 426, 20, INK);
            return;
        }

        int limit = maxOffset(s.pdf);
        int offset = Math.clamp(s.readOffset, 0, limit);
        drawPage(c.g, s.pdf, offset, limit);
        c.text("第 " + s.edition + " 版", 71, 184, 17, GOLD);
        c.g.setColor(RULE);
        c.g.drawLine(69, 201, 155, 201);
        c.title("第 " + (s.page + 1) + " 页", 69, 311, 20, INK);
        c.text("共 " + s.pages + " 页", 71, 341, 16, GOLD);
        c.text(position(offset, limit), 71, 369, 16, INK);
        if (s.page > 0) c.button("previous", "上一页", 60, 396, 104, 46, false, false);
        if (s.page + 1 < s.pages) c.button("next", "下一页", 1276, 396, 104, 46, false, false);
        if (offset > 0) c.button("scroll_up", "向上滚动", 1276, 266, 104, 43, false, false);
        if (offset < limit) c.button("scroll_down", "向下滚动", 1276, 529, 104, 43, false, false);
        editionTools(c, s);
    }

    private static void editionTools(StudioCanvas c, ResearchSession s) {
        if (s.paper == null || s.edition < 1 || s.edition > s.paper.versions().size()) return;
        var versions = s.paper.versions();
        int index = s.edition - 1;
        var clip = c.g.getClip();
        try {
            // Combining marks and fallback glyphs can extend past a measured line.
            c.g.clipRect(60, 205, 110, 73);
            c.lines(StudioPool.preview(s.paper.title()), 60, 224, 100, 15, 3, INK);
        } finally {
            c.g.setClip(clip);
        }
        boolean imported = s.kind == Notebook.Kind.IMPORTED;
        boolean older = index > 0;
        boolean newer = index + 1 < versions.size();
        String status = imported ? "导入副本" : index + 1 < versions.size() ? "历史版只读" : "最新存档";
        c.text(status, 64, 481, 17, GOLD);
        if (older || newer) c.text("在研究桌打开", 64, 509, 15, INK);
        // Switching editions opens the desk, where editions without a PDF remain accessible.
        if (older) c.button("older", versions.get(index - 1).pdf().isPresent() ? "上一版" : "上一版 · 无 PDF",
                60, 524, 104, 43, false, false);
        if (newer) c.button("newer", versions.get(index + 1).pdf().isPresent() ? "下一版" : "下一版 · 无 PDF",
                60, 582, 104, 43, false, false);
        if (index > 0) c.button("diff", "对比前版", 60, 655, 104, 43, false, false);

        // The desktop action opens the paper root. Identify the selected archive inside it
        // without showing an absolute path or querying the filesystem during a repaint.
        versions.get(index).pdf().filter(path -> path.startsWith(s.paper.directory())).ifPresent(path -> {
            var relative = s.paper.directory().relativize(path);
            c.text("本版文件", 1282, 604, 16, GOLD);
            c.lines(relative.toString().replace('\\', '/'), 1278, 628, 104, 13, 2, INK);
        });
        c.button("folder", imported ? "副本目录" : "论文目录", 1276, 669, 104, 43, false, true);
    }

    private static void drawPage(Graphics2D canvas, BufferedImage pdf, int offset, int limit) {
        int w = Math.min(WIDTH, pdf.getWidth());
        int h = height(pdf);
        int visible = Math.min(h, HEIGHT);
        int x = (1440 - w) / 2;
        int y = TOP + (HEIGHT - visible) / 2;
        Graphics2D g = (Graphics2D) canvas.create();
        try {
            g.setColor(new Color(38, 27, 15, 45));
            g.fillRect(x + 3, y + 4, w, visible);
            g.setColor(RULE);
            g.drawRect(x - 1, y - 1, w + 1, visible + 1);
            if (limit > 0) {
                int thumb = Math.max(16, HEIGHT * HEIGHT / h);
                int top = TOP + (int) Math.round((HEIGHT - thumb) * (double) offset / limit);
                g.fillRoundRect(1266, TOP, 4, HEIGHT, 4, 4);
                g.setColor(GOLD);
                g.fillRoundRect(1266, top, 4, thumb, 4, 4);
            }
            g.clipRect(x, y, w, visible);
            if (w == pdf.getWidth() || h == 1) {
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
