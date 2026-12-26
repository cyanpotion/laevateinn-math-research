package com.xenoamess.cyan_potion.laevateinn;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.LinearGradientPaint;
import java.awt.RadialGradientPaint;
import java.awt.image.BufferedImage;

/** Light falling on the room art only. Draw before controls, dialogue and manuscript pages. */
final class StudioLight {
    private static final int WIDTH = 1440, HEIGHT = 900;
    private enum Phase { DAWN, DAY, DUSK, NIGHT }
    private static Phase cachedPhase;
    private static BufferedImage cachedLayer;

    private StudioLight() {}

    static void paint(Graphics2D g, int hour) {
        int h = Math.floorMod(hour, 24);
        Phase phase = h < 5 || h >= 19 ? Phase.NIGHT : h < 9 ? Phase.DAWN : h < 16 ? Phase.DAY : Phase.DUSK;
        g.drawImage(layer(phase), 0, 0, null);
    }

    // An idle room can redraw frequently on hover. Reuse one transparent light map across frames.
    private static synchronized BufferedImage layer(Phase phase) {
        if (phase == cachedPhase) return cachedLayer;
        var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB_PRE);
        Graphics2D g = image.createGraphics();
        try {
            switch (phase) {
                case DAWN -> {
                    wash(g, 0x172d5168, 0x10f5bc8a);
                    glow(g, 1320, 58, 615, 0x3bffdc8c);
                    shaft(g, 0xffe7ad, 18);
                }
                case DAY -> {
                    glow(g, 1398, 36, 562, 0x14fffae6);
                    shaft(g, 0xfff6d2, 9);
                }
                case DUSK -> {
                    wash(g, 0x28231939, 0x30ef7441);
                    glow(g, 1420, 295, 520, 0x48ff9e50);
                    shaft(g, 0xffc36d, 20);
                    glow(g, 931, 811, 405, 0x24ffc45b);
                }
                case NIGHT -> {
                    wash(g, 0x42081734, 0x5212254b);
                    glow(g, 1430, 93, 580, 0x92081736);
                    glow(g, 1133, 807, 450, 0x4bffbd5c);
                    glow(g, 888, 744, 232, 0x2bffdf93);
                    glow(g, 303, 833, 400, 0x19ed9737);
                }
            }
            // Fade the tint out before it reaches the glasses and face in studio.png.
            g.setComposite(AlphaComposite.DstOut);
            g.setPaint(new RadialGradientPaint(1000, 315, 335, new float[]{0f, .52f, 1f},
                    new Color[]{Color.BLACK, Color.BLACK, new Color(0, true)}));
            g.fillRect(0, 0, WIDTH, HEIGHT);
        } finally {
            g.dispose();
        }
        cachedLayer = image;
        cachedPhase = phase;
        return image;
    }

    private static void wash(Graphics2D g, int left, int right) {
        g.setPaint(new LinearGradientPaint(0, 0, WIDTH, 0, new float[]{0, 1},
                new Color[]{new Color(left, true), new Color(right, true)}));
        g.fillRect(0, 0, WIDTH, HEIGHT);
    }

    private static void glow(Graphics2D g, int x, int y, int radius, int argb) {
        int alpha = argb >>> 24;
        int rgb = argb & 0xffffff;
        g.setPaint(new RadialGradientPaint(x, y, radius, new float[]{0, .35f, .72f, 1},
                new Color[]{new Color(argb, true), new Color(rgb | ((alpha * 3 / 4) << 24), true),
                        new Color(rgb | ((alpha / 5) << 24), true), new Color(rgb, true)}));
        g.fillRect(x - radius, y - radius, radius * 2, radius * 2);
    }

    private static void shaft(Graphics2D g, int rgb, int alpha) {
        var clear = new Color(rgb, true);
        var beam = new Color(rgb | (alpha << 24), true);
        g.setPaint(new LinearGradientPaint(611, 134, 780, 411,
                new float[]{0, .28f, .49f, .64f, .73f, 1},
                new Color[]{clear, beam, clear, clear, beam, clear}));
        g.fillRect(0, 0, WIDTH, HEIGHT);
    }
}
