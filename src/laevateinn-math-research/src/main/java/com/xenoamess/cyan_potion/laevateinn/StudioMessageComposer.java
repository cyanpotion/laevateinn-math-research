package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;

/** Shared editor geometry. The calling page owns its draft, controls and dispatch policy. */
record StudioMessageComposer(StudioCanvas canvas, int x, int y, int width) {
    static final int HEIGHT = 118;
    private static final Color INK = new Color(0x153f38), LIGHT = new Color(0xfff9e9),
            MUTE = new Color(0x546c61), RULE = new Color(0xd8c299), MINT = new Color(0xdce9df);

    int actionX() { return x + width - 123; }
    int actionY() { return y + 37; }

    void editor(String id, StudioChatInput input, boolean local, boolean focus, boolean caret,
                String placeholder, String reference) {
        var g = canvas.g;
        g.setColor(new Color(26, 41, 34, 22));
        g.fillRoundRect(x, y + 5, width, HEIGHT, 36, 36);
        g.setColor(new Color(0xfffefa));
        g.fillRoundRect(x, y, width, HEIGHT, 36, 36);
        g.setColor(canvas.hovered(id) || local && focus ? INK : new Color(0x98ab96));
        g.drawRoundRect(x, y, width, HEIGHT, 36, 36);
        // Reserve one row only inside the text column. Neither action moves when a quote is added.
        int shift = reference.isEmpty() ? 0 : 31;
        if (!reference.isEmpty()) {
            canvas.lines(reference, x + 26, y + 26, width - 286, 17, 1, INK);
            chip(canvas, "desk_uncite", canvas.tr("ui.messageComposer.uncite"), actionX() - 116, y + 5, 104, 27, false, true);
        }
        canvas.area(id, x + 10, y + 8 + shift, width - 151, 99 - shift, local);
        if (input.text().isEmpty()) canvas.text(placeholder, x + 30, y + 39 + shift, 20, MUTE);
        input.paint(canvas, x + 26, y + 16 + shift, width - 168, 91 - shift, focus, caret);
    }

    void attachments(String id, int count, boolean reading, boolean enabled) {
        String entry = count > 0 ? canvas.tr("ui.messageComposer.files") + count : reading ? canvas.tr("ui.messageComposer.reading") : canvas.tr("ui.messageComposer.attach");
        if (enabled) chip(canvas, id, entry, actionX(), y + 5, 104, 27, false, true);
        else canvas.text(entry, actionX() + 52 - canvas.width(entry, 16) / 2, y + 26, 16, MUTE);
    }

    void send(String id, boolean enabled) {
        int left = actionX(), top = actionY();
        if (enabled) canvas.area(id, left, top, 104, 46, true);
        canvas.g.setColor(enabled ? canvas.hovered(id) ? new Color(0x286458) : INK : MINT);
        canvas.g.fillRoundRect(left, top, 104, 46, 28, 28);
        canvas.text(canvas.tr("ui.chatPage.send"), left + 22, top + 30, 20, enabled ? LIGHT : MUTE);
    }

    static void chip(StudioCanvas c, String id, String label, int x, int y, int w, int h, boolean dark, boolean local) {
        c.area(id, x, y, w, h, local);
        boolean hot = c.hovered(id);
        var g = c.g;
        g.setColor(dark ? new Color(255, 255, 240, hot ? 50 : 13) : hot ? MINT : LIGHT);
        g.fillRoundRect(x, y, w, h, 20, 20);
        g.setColor(dark ? new Color(239, 221, 177, hot ? 245 : 135) : RULE);
        g.drawRoundRect(x, y, w, h, 20, 20);
        int size = h >= 42 ? 20 : 17;
        while (size > 12 && c.width(label, size) > w - 12) size--;
        label = c.fitLabel(label, size, w - 8);
        c.text(label, x + (w - c.width(label, size)) / 2, y + h / 2 + size * 3 / 8,
                size, dark ? LIGHT : INK);
    }
}
