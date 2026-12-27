package com.xenoamess.cyan_potion.laevateinn;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;

/** A decorative astrolabe for the wait before a draw. It never receives the batch or its results. */
final class StudioDrawAnimation {
    private static final int WIDTH = 770, HEIGHT = 349;
    private static final long CYCLE = 36_000_000_000L;
    private static final Color GOLD = new Color(0xffda88), JADE = new Color(0x80f9ef);
    private static final Color BRASS = new Color(0xca9753), LIGHT = new Color(0xfff9ce);
    private static final Color TRACE = new Color(255, 222, 144, 108);
    private static final BufferedImage SKY = sky(), DIAL = dial();
    private static final BufferedImage SUN = glow(GOLD), MINT = glow(JADE);
    private static final ConcurrentHashMap<StudioCardSkin, BufferedImage> BACKS = new ConcurrentHashMap<>();

    private StudioDrawAnimation() {}

    static void paint(StudioCanvas c, StudioCardSkin skin, long elapsedNanos, boolean reduced) {
        // Every motion completes an integer number of cycles. A long wait never resets the fan mid-flight.
        double phase = reduced ? 0 : Math.TAU * (Math.max(0, elapsedNanos) % CYCLE) / CYCLE;
        var g = (Graphics2D) c.g.create(74, 211, WIDTH, HEIGHT);
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(SKY, 0, 0, null);
            g.translate(385, 174);
            var center = g.getTransform();
            g.rotate(phase);
            g.drawImage(DIAL, -165, -165, null);
            g.setTransform(center);
            orbit(g, phase * 4 + 0.55, false, false);
            orbit(g, -phase * 3 + 3.3, true, false);
            sparks(g, phase);
            fan(g, BACKS.computeIfAbsent(skin, StudioDrawAnimation::back), phase);
            orbit(g, phase * 4 + 0.55, false, true);
            orbit(g, -phase * 3 + 3.3, true, true);
        } finally {
            g.dispose();
        }
    }

    /** Compose the skin's real silhouette and shadow just once, including non-rectangular backs. */
    private static BufferedImage back(StudioCardSkin skin) {
        var image = new BufferedImage(256, 310, BufferedImage.TYPE_INT_ARGB_PRE);
        var g = image.createGraphics();
        try {
            StudioSkinAtlas.shadow(g, skin, 16, 16);
            StudioSkinAtlas.draw(g, skin, "", 16, 16);
        } finally {
            g.dispose();
        }
        return image;
    }

    private static void fan(Graphics2D g, BufferedImage back, double phase) {
        var origin = g.getTransform();
        double cycle = 6 * phase;
        g.translate(8 * Math.sin(cycle), 4 * Math.sin(3 * phase));
        g.rotate(0.10 * Math.sin(cycle));
        var axis = g.getTransform();
        // The outer leaves trail the inner pair. Each follows an arc about the base of the fan.
        for (int layer = 2; layer >= 0; layer--) {
            int flank = Math.min(1, layer);
            for (int side = -flank; side <= flank; side += 2) {
                double wave = cycle - 0.28 * layer + side * 0.17;
                double open = 0.5 + 0.5 * Math.cos(wave);
                double spread = 0.16 + 0.84 * open * open * (3 - 2 * open);
                double size = 0.70 - layer * 0.08;
                g.setTransform(axis);
                g.translate(side * layer * 76 * spread, -15 + 12 * (1 - spread) + layer * layer * 12 * spread);
                g.rotate(side * layer * (0.04 + 0.30 * spread));
                g.scale(size, size);
                g.drawImage(back, -128, -155, null);
            }
        }
        g.setTransform(origin);
    }

    // Draw the far half behind the cards, then the near half across their lower corners.
    private static void orbit(Graphics2D g, double angle, boolean jade, boolean near) {
        var ring = (Graphics2D) g.create();
        try {
            int a = jade ? 290 : 326, b = jade ? 123 : 112;
            ring.rotate(jade ? 0.20 : -0.17);
            ring.clipRect(-360, near ? 0 : -162, 720, 162);
            ring.setColor(jade ? new Color(117, 246, 227, 95) : TRACE);
            ring.drawOval(-a, -b, 2 * a, 2 * b);
            double tail = angle + (jade ? 0.86 : -0.86);
            float x = (float) (a * Math.cos(angle)), y = (float) (b * Math.sin(angle));
            var tint = jade ? JADE : GOLD;
            var arc = new Arc2D.Double(-a, -b, 2 * a, 2 * b, -Math.toDegrees(tail),
                    Math.toDegrees(tail - angle), Arc2D.OPEN);
            ring.setStroke(new BasicStroke(5));
            ring.setColor(jade ? new Color(108, 240, 223, 24) : new Color(255, 205, 107, 26));
            ring.draw(arc);
            ring.setStroke(new BasicStroke(1.8f));
            ring.setPaint(new GradientPaint(x, y, tint, (float) (a * Math.cos(tail)),
                    (float) (b * Math.sin(tail)), new Color(tint.getRGB() & 0xffffff, true)));
            ring.draw(arc);
            ring.translate(x, y);
            ring.drawImage(jade ? MINT : SUN, -32, -32, null);
            star(ring, 0, 0, 11, LIGHT);
        } finally {
            ring.dispose();
        }
    }

    private static void sparks(Graphics2D g, double phase) {
        for (int i = 0; i < 40; i++) {
            double t = phase * (2 + i % 3) + i * 2.4;
            double x = (172 + i * 37 % 174) * Math.cos(t), y = (78 + i * 23 % 72) * Math.sin(t);
            double r = 2.6 + 1.6 * Math.sin(3 * t);
            if (i % 5 == 0) {
                g.drawImage(i % 2 == 0 ? MINT : SUN, (int) x - 12, (int) y - 12, 24, 24, null);
                star(g, x, y, r * 1.6, LIGHT);
            } else star(g, x, y, r, i % 2 == 0 ? JADE : GOLD);
        }
    }

    private static BufferedImage glow(Color tint) {
        var image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB_PRE);
        var g = image.createGraphics();
        try {
            g.setPaint(new RadialGradientPaint(32, 32, 32, new float[]{0, .15f, .42f, 1},
                    new Color[]{LIGHT, tint, new Color((tint.getRGB() & 0xffffff) | 0x44000000, true),
                            new Color(tint.getRGB() & 0xffffff, true)}));
            g.fillRect(0, 0, 64, 64);
        } finally {
            g.dispose();
        }
        return image;
    }

    private static void star(Graphics2D g, double x, double y, double r, Color color) {
        var path = new Path2D.Double();
        path.moveTo(x, y - r);
        path.quadTo(x + .10 * r, y - .10 * r, x + .83 * r, y);
        path.quadTo(x + .10 * r, y + .10 * r, x, y + r);
        path.quadTo(x - .10 * r, y + .10 * r, x - .83 * r, y);
        path.quadTo(x - .10 * r, y - .10 * r, x, y - r);
        g.setColor(color);
        g.fill(path);
    }

    /** Engraved brass rings with a twelve-point construction and a graduated outer rim. */
    private static BufferedImage dial() {
        var image = new BufferedImage(330, 330, BufferedImage.TYPE_INT_ARGB_PRE);
        var g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.translate(165, 165);
            g.setColor(TRACE);
            for (int r : new int[]{106, 114, 137, 143, 156}) g.drawOval(-r, -r, r * 2, r * 2);
            g.setColor(new Color(250, 203, 114, 162));
            for (int i = 0; i < 144; i++) {
                g.drawLine(0, 145, 0, i % 3 == 0 ? 153 : 148);
                if (i % 12 == 0) {
                    g.drawLine(0, 137, 119, -68);
                    g.drawLine(0, 137, 69, 119);
                    g.drawOval(-7, 143, 14, 14);
                }
                g.rotate(Math.TAU / 144);
            }
            for (int i = 0; i < 12; i++) {
                g.setColor(new Color(0x123946));
                g.fillOval(-6, 144, 12, 12);
                star(g, 0, 150, i % 3 == 0 ? 13 : 7, GOLD);
                g.rotate(Math.TAU / 12);
            }
        } finally {
            g.dispose();
        }
        return image;
    }

    private static BufferedImage sky() {
        var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB_PRE);
        var g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setPaint(new RadialGradientPaint(385, 185, 398, new float[]{0, .42f, .74f, 1},
                    new Color[]{new Color(0x469697), new Color(0x144857), new Color(0x0e253f), new Color(0x08132a)}));
            g.fillRoundRect(0, 0, WIDTH, HEIGHT, 24, 24);
            var random = new SplittableRandom(1627);
            g.clipRect(8, 8, WIDTH - 16, HEIGHT - 16);
            // The Milky Way is baked into the backdrop. Only the foreground sparks move.
            for (int i = 0; i < 3800; i++) {
                int x = random.nextInt(WIDTH);
                int y = (int) (230 - 0.20 * x + 13 * Math.sin(x / 42.0) + 23 * random.nextGaussian());
                int r = i < 140 ? 30 + random.nextInt(70) : 1;
                if (r > 1) {
                    var mist = i % 3 == 0 ? new Color(170, 128, 255, 16) : new Color(73, 165, 224, 15);
                    g.setPaint(new RadialGradientPaint(x, y, r, new float[]{0, 1},
                            new Color[]{mist, new Color(mist.getRGB() & 0xffffff, true)}));
                } else g.setColor(new Color(186, 214, 255, random.nextInt(6, 100)));
                g.fillRect(x - r, y - r, 2 * r - 1, 2 * r - 1);
            }
            for (int i = 0; i < 980; i++) {
                int x = random.nextInt(15, WIDTH - 15), y = random.nextInt(15, HEIGHT - 15);
                if (i % 33 == 0) star(g, x, y, random.nextInt(3, 7), i % 2 == 0 ? GOLD : JADE);
                else {
                    g.setColor(new Color(211, 243, 240, random.nextInt(38, 190)));
                    g.fillRect(x, y, 1, 1);
                }
            }
            campus(g, random);
            g.setClip(null);
            g.setColor(BRASS);
            g.drawRoundRect(1, 1, WIDTH - 3, HEIGHT - 3, 23, 23);
            g.setColor(TRACE);
            g.drawRoundRect(7, 7, WIDTH - 15, HEIGHT - 15, 14, 14);
            for (int i = 0; i < 4; i++) {
                var corner = (Graphics2D) g.create();
                try {
                    corner.translate((i & 1) * WIDTH, (i >> 1) * HEIGHT);
                    corner.scale(i % 2 == 0 ? 1 : -1, i < 2 ? 1 : -1);
                    corner.setColor(GOLD);
                    corner.drawArc(-23, -23, 76, 76, -90, 90);
                    corner.drawLine(12, 64, 12, 12);
                    corner.drawLine(12, 12, 64, 12);
                    star(corner, 26, 26, 11, GOLD);
                } finally {
                    corner.dispose();
                }
            }
        } finally {
            g.dispose();
        }
        return image;
    }

    /** Lanterns on the distant roofline sit below the astrolabe. */
    private static void campus(Graphics2D g, SplittableRandom random) {
        var ink = new Color(0x09172a);
        for (int side : new int[]{-1, 1}) {
            var view = g.getTransform();
            g.translate(side < 0 ? WIDTH : 0, 0);
            g.scale(side, 1);
            g.setPaint(new GradientPaint(0, 238, new Color(76, 140, 170, 0), 0, 340, new Color(102, 181, 191, 130)));
            g.fillRect(0, 238, WIDTH / 2, 106);
            for (int x = 0; x < WIDTH / 2; x += 16) {
                int y = 275 + x / 7 + random.nextInt(18);
                boolean spire = x == 48 || x == 144 || x == 192;
                if (spire) y -= 12;
                g.setColor(ink);
                g.fillRect(x, y, 17, 351 - y);
                if (x == 144) {
                    g.fillOval(x - 6, y - 21, 28, 28);
                    g.fillRect(x - 6, y - 6, 28, 72);
                    g.drawLine(x + 8, y - 34, x + 8, y);
                    g.setColor(TRACE);
                    g.drawLine(x - 6, y - 7, x + 21, y - 7);
                    g.drawArc(x + 1, y - 21, 14, 28, 0, 180);
                } else if (spire) {
                    g.fillPolygon(new int[]{x - 2, x + 8, x + 18}, new int[]{y, y - 32, y}, 3);
                    g.drawLine(x + 8, y - 41, x + 8, y);
                    g.fillRect(x - 2, y + 10, 20, 3);
                    star(g, x + 8, y - 41, 3, GOLD);
                } else {
                    g.fillPolygon(new int[]{x - 2, x + 8, x + 18}, new int[]{y, y - random.nextInt(3, 15), y}, 3);
                }
                for (int row = y + 4; row < 326; row += 10) {
                    g.setColor(random.nextInt(5) == 0 ? GOLD : TRACE);
                    if (random.nextBoolean()) g.fillRoundRect(x + 4, row, 2, 5, 2, 2);
                    if (random.nextBoolean()) g.fillRoundRect(x + 10, row, 2, 5, 2, 2);
                }
            }
            g.setTransform(view);
        }
    }
}
