package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;
import java.util.function.DoubleConsumer;

/** Only the visible panel owns the vertical track. Replacing the document releases the grip. */
final class StudioScrollBar {
    private static final Color TRACK = new Color(0x224c776b, true);
    private static final Color GRIP = new Color(0x789688);
    private static final Color HELD = new Color(0x246659);
    private record Track(Object owner, int x, int y, int height, int thumb, int top,
                         double maximum, DoubleConsumer seek) { }

    private Track visible;
    private Object captured;
    private double grip;
    private int lastY;

    void beginFrame() { visible = null; }

    void endFrame(boolean covered) {
        if (covered) visible = null;
        if (visible == null || visible.owner != captured) cancel();
    }

    static void paint(StudioCanvas c, Object owner, int x, int y, int track, int thumb,
                      double position, double maximum, DoubleConsumer seek) {
        paint(c, owner, x, y, track, thumb, position, maximum, seek, TRACK, GRIP);
    }

    static void paint(StudioCanvas c, Object owner, int x, int y, int track, int thumb,
                      double position, double maximum, DoubleConsumer seek, Color rail, Color handle) {
        if (maximum <= 0 || track < 2) return;
        int height = Math.clamp(thumb, 1, track - 1);
        int top = y + (int) Math.round(Math.clamp(position / maximum, 0, 1) * (track - height));
        var bar = c.scrollBar;
        bar.visible = new Track(owner, x, y, track, height, top, maximum, seek);
        boolean held = bar.captured == owner;
        c.g.setColor(rail);
        c.g.fillRoundRect(x, y, 5, track, 5, 5);
        c.g.setColor(held ? HELD : handle);
        c.g.fillRoundRect(held ? x - 1 : x, top, held ? 7 : 5, height, 5, 5);
    }

    boolean press(int x, int y) {
        cancel();
        var t = visible;
        // The narrow painted track has a wider hit target in the text gutter.
        if (t == null || x < t.x - 6 || x >= t.x + 11 || y < t.y || y >= t.y + t.height) return false;
        captured = t.owner;
        lastY = y;
        if (y >= t.top && y < t.top + t.thumb) {
            grip = (double) (y - t.top) / t.thumb;
        } else {
            grip = 0.5;
            seek(y);
        }
        return true;
    }

    boolean dragging() { return captured != null; }

    void drag(int y) {
        if (dragging() && lastY != y) {
            lastY = y;
            seek(y);
        }
    }

    private void seek(int y) {
        var t = visible;
        if (t == null || captured != t.owner) {
            cancel();
            return;
        }
        double offset = (double) y - t.y - Math.round(grip * t.thumb);
        t.seek.accept(Math.clamp(offset / (t.height - t.thumb), 0, 1) * t.maximum);
    }

    void cancel() { captured = null; }
}
