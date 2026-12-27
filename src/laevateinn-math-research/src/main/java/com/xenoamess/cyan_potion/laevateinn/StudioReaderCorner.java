package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import java.awt.Color;
import java.awt.Rectangle;
import java.awt.TexturePaint;
import java.awt.image.BufferedImage;

/** Narrow reader footer, entirely below the fixed paper and both tool columns. */
final class StudioReaderCorner {
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0xffdd95),
            PAPER = new Color(0xfff7e2), GLASS = new Color(5, 26, 24, 224);
    private static final int X = 1290, Y = 765, SIZE = 110;

    private StudioReaderCorner() { }

    static void paint(StudioCanvas c, ResearchSession s, BufferedImage portrait) {
        boolean busy = !s.progress.isEmpty();
        String message = busy ? s.progress : s.message;
        if (!message.isBlank()) {
            int width = Math.min(840, c.width(message, 21) + 48);
            c.g.setColor(GLASS);
            c.g.fillRoundRect(40, 793, width, 54, 24, 24);
            c.lines(message, 59, 827, width - 38, 21, 1, PAPER);
        }
        if (busy) c.button("cancel", "取消", 902, 796, 143, 48, false, true);
        else if (s.automating() && s.kind == Notebook.Kind.NOTES && s.edition == s.paper.versions().size()
                && s.run != null && s.run.id().equals(s.paper.id())
                && (s.run.status() == ResearchRun.Status.READY || s.run.status() == ResearchRun.Status.PENDING))
            c.button("pause", "暂停研究", 902, 796, 143, 48, false, false);

        c.area("chat", X, Y, SIZE, SIZE, true);
        boolean hot = c.hovered("chat");
        if (hot) {
            c.g.setColor(GLASS);
            c.g.fillRoundRect(1108, 793, 166, 54, 24, 24);
            String hint = busy ? "回到对话" : "和博士聊聊";
            c.text(hint, 1191 - c.width(hint, 22) / 2, 828, 22, PAPER);
        }
        // The room illustrations share the same framing. Keep the badge below her face.
        int side = portrait.getHeight() / 2;
        var head = portrait.getSubimage(portrait.getWidth() * 69 / 100 - side / 2,
                portrait.getHeight() * 35 / 100 - side / 2, side, side);
        c.g.setColor(GLASS);
        c.g.fillOval(X - 3, Y - 2, SIZE + 6, SIZE + 7);
        c.g.setColor(hot ? Color.WHITE : GOLD);
        c.g.fillOval(X, Y, SIZE, SIZE);
        int inset = hot ? 5 : 3;
        var bounds = new Rectangle(X + inset, Y + inset, SIZE - 2 * inset, SIZE - 2 * inset);
        c.g.setPaint(new TexturePaint(head, bounds));
        c.g.fillOval(bounds.x, bounds.y, bounds.width, bounds.height);

        c.g.setColor(INK);
        c.g.fillRoundRect(X + 67, Y + 76, 45, 32, 22, 22);
        c.g.setColor(hot ? Color.WHITE : GOLD);
        c.g.fillRoundRect(X + 69, Y + 78, 41, 28, 20, 20);
        c.g.setColor(INK);
        for (int i = 0; i < 3; i++) c.g.fillOval(X + 78 + 9 * i, Y + 90, 5, 5);
    }
}
