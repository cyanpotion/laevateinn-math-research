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
        String message = s.displayMessage();
        if (!message.isBlank()) {
            int width = Math.min(840, c.width(message, 21) + 48);
            c.g.setColor(GLASS);
            c.g.fillRoundRect(40, 793, width, 54, 24, 24);
            c.lines(message, 59, 827, width - 38, 21, 1, PAPER);
        }
        if (busy) c.button("cancel", c.tr("ui.accountInput.cancel"), 902, 796, 143, 48, false, true);
        else if (s.automating() && s.kind == Notebook.Kind.NOTES && s.edition == s.paper.versions().size()
                && s.run != null && s.run.id().equals(s.paper.id())
                && (s.run.status() == ResearchRun.Status.READY || s.run.status() == ResearchRun.Status.PENDING))
            c.button("pause", c.tr("ui.desk.suspendTheResearch"), 902, 796, 143, 48, false, false);

        c.area("chat", X, Y, SIZE, SIZE, true);
        boolean hot = c.hovered("chat");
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

        String hint = busy ? c.tr("ui.room.backToChat") : c.caption(StudioCanvas.chatLabel(s));
        c.g.setColor(INK);
        c.g.fillRoundRect(X, Y + 76, SIZE, 34, 22, 22);
        c.g.setColor(hot ? Color.WHITE : GOLD);
        c.g.fillRoundRect(X + 2, Y + 78, SIZE - 4, 30, 20, 20);
        c.text(hint, X + (SIZE - c.width(hint, 18)) / 2, Y + 100, 18, INK);
    }
}
