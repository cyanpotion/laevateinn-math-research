package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;
import java.awt.Graphics2D;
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

    static void paint(StudioCanvas c, ResearchSession s) {
        c.button("reader_close", "关闭阅读", 1276, 122, 104, 43, true, false);
        c.title("论文阅读", 69, 153, 22, INK);
        if (s.pdf == null) {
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
        if (s.page > 0) c.button("previous", "上一页", 60, 396, 104, 46, false, false);
        if (s.page + 1 < s.pages) c.button("next", "下一页", 1276, 396, 104, 46, false, false);
        if (offset > 0) c.button("scroll_up", "向上滚动", 1276, 266, 104, 43, false, false);
        if (offset < limit) c.button("scroll_down", "向下滚动", 1276, 529, 104, 43, false, false);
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
            g.drawImage(pdf, x, y - offset, w, h, null);
        } finally {
            g.dispose();
        }
    }
}
