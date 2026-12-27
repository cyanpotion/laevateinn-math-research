package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RadialGradientPaint;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;

/** A time-based overlay of one saved draw. Painting never reads the pool or requests research. */
final class StudioReveal {
    private static final long DURATION = 5_900_000_000L;
    private static final long FADE = 250_000_000L;
    private static final Material[] MATERIALS = Material.values();
    private static final Color INK = new Color(0x133C35), CREAM = new Color(0xFFF6DD);
    private static final Color GOLD = new Color(0xF5D38B), BRASS = new Color(0xAA8042);
    private static final Font STAMP = new Font(Font.SERIF, Font.BOLD, 37);
    private static final RadialGradientPaint BOARD = new RadialGradientPaint(720, 440, 803,
            new float[]{0, 0.7f, 1}, new Color[]{new Color(0xF321554B, true),
            new Color(0xF40D342F, true), new Color(0xFB051C1A, true)});

    private final Batch batch;
    private final long start;
    private final int groups;
    private final Material best;
    private final long openingNanos;
    private long goldenAt = Long.MAX_VALUE;
    private boolean heard;
    private final Material[] badges;
    private final int[][] totals;
    private final String[] summaries;
    // A wipe needs the previous and current groups only. Nothing survives this particular reveal.
    private final Face[] faces = new Face[20];
    private record Face(int index, BufferedImage pixels) {}

    StudioReveal(Batch batch, long startNanos) {
        this.batch = batch;
        start = startNanos;
        groups = (batch.cards().size() + 9) / 10;
        openingNanos = groups == 1 ? 1_550_000_000L : 1_050_000_000L;
        badges = new Material[batch.cards().size()];
        totals = new int[badges.length + 1][];
        totals[0] = new int[MATERIALS.length];
        Material highest = null;
        for (int i = 0; i < badges.length; i++) {
            Material badge = Material.valueOf(batch.cards().get(i).badge());
            badges[i] = badge;
            if (badge == Material.A && goldenAt == Long.MAX_VALUE) {
                int group = i / 10;
                int count = Math.min(10, badges.length - group * 10);
                double delay = (groups == 1 ? 0.37 : 0.14) * (i % 10) / Math.max(1, count - 1);
                double phase = group + delay + (groups == 1 ? 0.15 : 0.25);
                goldenAt = openingNanos + (long) Math.ceil(phase * (DURATION - FADE - openingNanos) / groups);
            }
            totals[i + 1] = totals[i].clone();
            totals[i + 1][badge.ordinal()]++;
            if (badge != Material.X && (highest == null || badge.compareTo(highest) < 0)) highest = badge;
        }
        best = highest;
        summaries = new String[groups];
        for (int i = 0; i < groups; i++) {
            String progress = groups > 1 ? "第 " + (i + 1) + " / " + groups + " 组     ·     " : "";
            summaries[i] = progress + "本批入池  " + badges.length + " / " + batch.target()
                    + "  张     ·     缺额  " + batch.deficit() + "  张";
        }
    }

    boolean firstGolden(long nowNanos) {
        if (heard || !active(nowNanos) || nowNanos - start < goldenAt) return false;
        heard = true;
        return true;
    }

    boolean active(long nowNanos) {
        long elapsed = nowNanos - start;
        return groups > 0 && elapsed >= 0 && elapsed < DURATION;
    }

    void paint(StudioCanvas c, long nowNanos) {
        if (!active(nowNanos)) return;
        c.controls.clear();
        Graphics2D base = c.g;
        Graphics2D g = (Graphics2D) base.create();
        c.g = g;
        try {
            long elapsed = nowNanos - start;
            double seconds = elapsed / 1e9;
            double opening = openingNanos / 1e9;
            // Select a group directly from the clock, even if the last paint was several groups ago.
            long interval = DURATION - FADE - openingNanos;
            long offset = Math.max(0L, elapsed - openingNanos) * groups;
            int group = Math.min(groups - 1, (int) (offset / interval));
            int first = group * 10;
            int count = Math.min(10, batch.cards().size() - first);
            float alpha = (float) (ease(seconds / 0.19) * ease((DURATION - elapsed) / (double) FADE));
            g.setComposite(AlphaComposite.SrcOver.derive(alpha));
            g.setPaint(BOARD);
            g.fillRect(0, 0, 1440, 900);
            g.setColor(BRASS);
            g.drawRoundRect(26, 24, 1388, 852, 27, 27);
            g.drawRoundRect(32, 30, 1376, 840, 22, 22);
            c.title("选题揭晓", 636, 104, 42, CREAM);
            c.text("登记  " + batch.registered() + "  题", 75, 95, 20, GOLD);
            Font summaryFont = g.getFont().deriveFont(21f);
            divider(g, 440, 600, 89);
            divider(g, 840, 1000, 89);
            orbit(g, seconds, opening);
            double phase = (offset - group * interval) / (double) interval;
            double trace = groups == 1 ? ease((phase - 0.52) / 0.26) : ease((phase - 0.39) / 0.53);
            int revealed = first;
            for (int i = 0; i < count; i++) {
                double delay = (groups == 1 ? 0.37 : 0.14) * i / Math.max(1, count - 1);
                double turn = ease((phase - delay) / (groups == 1 ? 0.15 : 0.25));
                if (turn == 1) revealed++;
                double arrival = ease((seconds / opening - 0.44 - 0.01 * i) / 0.46);
                double appear = ease((seconds / opening - 0.024 * i) / 0.24);
                if (appear > 0 && alpha > 0) {
                    deal(c, i, count, seconds, arrival, appear, turn, group, trace, alpha);
                }
            }
            if (revealed > 0) distribution(c, revealed);
            String summary = summaries[group];
            c.text(summary, 720 - g.getFontMetrics(summaryFont).stringWidth(summary) / 2, 847, 21, GOLD);
            g.setComposite(AlphaComposite.SrcOver);
            // A second click after dismissal must land in the gap below the pool's toolbar.
            c.button("reveal_skip", "跳过揭牌", 1218, 90, 142, 49, true, false);
        } finally {
            c.g = base;
            g.dispose();
        }
    }

    private void distribution(StudioCanvas c, int revealed) {
        int[] counts = totals[revealed];
        int slots = counts[Material.X.ordinal()] == 0 ? 4 : 5;
        int left = 720 - (80 + slots * 148) / 2;
        c.text("已揭晓", left, 803, 18, CREAM);
        for (int i = 0; i < slots; i++) {
            Material material = MATERIALS[i];
            String label = material + "  " + material.label + " × " + counts[i];
            c.text(label, left + 80 + 148 * i, 803, 18, material.paper);
        }
    }

    private static void orbit(Graphics2D parent, double seconds, double opening) {
        Graphics2D g = (Graphics2D) parent.create();
        try {
            g.translate(720, 449);
            double sweep = ease(seconds / (opening * 0.58));
            g.setStroke(new BasicStroke(1.35f));
            for (int i = 0; i < 3; i++) {
                int radius = 285 + 15 * i;
                int direction = i % 2 == 0 ? 1 : -1;
                g.setColor(i == 1 ? BRASS : GOLD);
                int angle = (int) (direction * (80 * seconds + 130 * sweep)) + 120 * i;
                g.drawArc(-radius, -radius, radius * 2, radius * 2, angle, (int) (sweep * 294));
                star(g, Math.cos(Math.toRadians(angle)) * radius, -Math.sin(Math.toRadians(angle)) * radius, 8);
            }
            g.setColor(new Color(246, 216, 155, 100));
            g.rotate(seconds * 0.26);
            for (int i = 0; i < 9; i++) {
                g.draw(new Ellipse2D.Double(-228 * sweep, -86 * sweep, 456 * sweep, 172 * sweep));
                g.rotate(Math.PI / 9);
            }
        } finally {
            g.dispose();
        }
        for (int i = 0; i < 76; i++) {
            double pulse = 0.5 + 0.5 * Math.sin(i * 4.31 + seconds * 3);
            parent.setColor(new Color(255, 223, 150, (int) (70 + 158 * pulse)));
            double x = 61 + (173 * i) % 1300 + 17 * Math.cos(seconds + i);
            double y = 131 + (233 * i) % 632 + 16 * Math.sin(seconds * 1.6 + 2 * i);
            star(parent, x, y, (i % 5 == 0 ? 6 : 2.5) * pulse);
        }
    }

    private void deal(StudioCanvas c, int i, int count, double seconds, double arrived,
                      double appear, double turn, int group, double trace, float alpha) {
        Graphics2D base = c.g;
        Graphics2D g = (Graphics2D) base.create();
        c.g = g;
        try {
            int columns = i < 5 ? Math.min(5, count) : count - 5;
            double x = (i % 5 - (columns - 1) / 2.0) * 252;
            double y = count <= 5 ? 0 : i < 5 ? -152 : 152;
            double angle = Math.PI * 2 * i / count + seconds * 0.74;
            double radius = count == 1 ? 0 : 246 * appear;
            double pulse = group == 0 ? Math.sin(Math.PI * turn) : 0;
            double scale = (0.28 + 0.2 * appear) * (1 - arrived) + arrived * (count <= 4 ? 1.09 : 1.0);
            g.translate(720 + x * arrived + radius * Math.sin(angle) * (1 - arrived),
                    449 + y * arrived - radius * Math.cos(angle) * (1 - arrived) - 8 * pulse);
            g.rotate((1 - arrived) * Math.sin(angle) * 0.34);
            g.setComposite(AlphaComposite.SrcOver.derive((float) (alpha * appear)));
            // Only flip the first set. A hundred-card draw would otherwise collapse and
            // re-illuminate most of the screen ten times in under five seconds.
            double width = group == 0 ? Math.max(0.035, Math.abs(Math.cos(Math.PI * turn))) : 1;
            g.scale(scale * width, scale);
            g.setColor(new Color(0x58050E0B, true));
            g.fillRoundRect(-106, -132, 224, 278, 20, 20);
            int index = group * 10 + i;
            if (group > 0 && turn < 1) {
                // A short final group is re-centred. An old card moved to a new slot looks like
                // a duplicate draw, so wipe from a neutral back in that layout.
                if (count == 10) face(c, index - 10);
                else back(g);
                if (turn > 0) {
                    g.clipRect(-112, -139, (int) (224 * turn), 278);
                    face(c, index);
                }
            } else if (turn >= 0.5) {
                float fade = (float) (0.35 + 0.65 * ease((turn - 0.5) * 3));
                g.setComposite(AlphaComposite.SrcOver.derive(alpha * fade));
                face(c, index);
            } else {
                back(g);
            }
            Material material = badges[index];
            if (trace > 0 && material == best) frame(g, material, trace);
            if (group == 0 && turn > 0.5 && turn < 1) {
                g.setColor(material == Material.A ? GOLD : material.paper);
                star(g, 103, -128, 16 * pulse);
                star(g, -103, 128, 11 * pulse);
            }
        } finally {
            c.g = base;
            g.dispose();
        }
    }

    private static void frame(Graphics2D g, Material material, double trace) {
        // Tied cards close their four corners together, then hold the line without pulsing.
        boolean gold = material == Material.A;
        g.setColor(gold ? GOLD : material.paper);
        g.setStroke(new BasicStroke(gold ? 2.6f : 1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (int x = -1; x <= 1; x += 2) {
            for (int y = -1; y <= 1; y += 2) {
                int dx = (int) Math.round(116 * (1 - trace)) * x;
                int dy = (int) Math.round(143 * (1 - trace)) * y;
                g.drawLine(116 * x, 143 * y, dx, 143 * y);
                g.drawLine(116 * x, 143 * y, 116 * x, dy);
                if (gold) star(g, 116 * x, 143 * y, 4 + 6 * Math.sin(trace * Math.PI));
            }
        }
    }

    private static void back(Graphics2D g) {
        g.setPaint(new GradientPaint(-100, -130, new Color(0x286658), 85, 120, INK));
        g.fillRoundRect(-112, -139, 224, 278, 20, 20);
        g.setColor(GOLD);
        g.setStroke(new BasicStroke(2));
        g.drawRoundRect(-106, -133, 212, 266, 17, 17);
        g.drawRoundRect(-99, -126, 198, 252, 14, 14);
        var beforePetals = g.getTransform();
        for (int k = 0; k < 9; k++) {
            g.draw(new Ellipse2D.Double(-79, -33, 158, 66));
            g.rotate(Math.PI / 9);
        }
        g.setTransform(beforePetals);
        star(g, 0, 0, 22);
        star(g, 0, -103, 9);
        star(g, 0, 103, 9);
    }

    private void face(StudioCanvas c, int index) {
        int slot = index % faces.length;
        var saved = faces[slot];
        if (saved == null || saved.index() != index) {
            var image = saved == null ? new BufferedImage(224, 278, BufferedImage.TYPE_INT_ARGB_PRE) : saved.pixels();
            var base = c.g;
            var surface = image.createGraphics();
            try {
                surface.setRenderingHints(base.getRenderingHints());
                surface.setComposite(AlphaComposite.Clear);
                surface.fillRect(0, 0, image.getWidth(), image.getHeight());
                surface.setComposite(AlphaComposite.SrcOver);
                surface.translate(112, 139);
                c.g = surface;
                drawFace(c, batch.cards().get(index), badges[index]);
                faces[slot] = saved = new Face(index, image);
            } finally {
                c.g = base;
                surface.dispose();
            }
        }
        c.g.drawImage(saved.pixels(), -112, -139, null);
    }

    private static void drawFace(StudioCanvas c, Card card, Material material) {
        var g = c.g;
        Color ink = material.ink;
        g.setPaint(new GradientPaint(-97, -137, ink.brighter(), 97, 61, ink));
        g.fillRoundRect(-112, -139, 224, 278, 20, 20);
        g.setColor(material == Material.A ? GOLD : new Color(255, 246, 212, 163));
        g.drawRoundRect(-108, -135, 216, 270, 17, 17);
        switch (material) {
            case A -> {
                g.drawRoundRect(-105, -132, 210, 264, 14, 14);
                star(g, 80, -103, 14);
                star(g, 91, -89, 6);
            }
            case B -> {
                for (int i = 0; i < 5; i++) g.drawLine(68 + i * 4, -81, 80 + i * 4, -115);
            }
            case C -> {
                for (int i = 0; i < 3; i++) g.drawOval(71 + i * 4, -111, 17, 26);
            }
            case D -> {
                for (int x : new int[]{-101, 101}) for (int y : new int[]{-126, 126}) g.fillOval(x - 3, y - 3, 6, 6);
            }
            case X -> {
                g.setColor(new Color(184, 248, 255, 78));
                g.fillPolygon(new int[]{54, 96, 96}, new int[]{-126, -126, -64}, 3);
                g.fillPolygon(new int[]{63, 88, 83}, new int[]{-72, -72, -123}, 3);
            }
        }
        g.setPaint(new GradientPaint(0, -64, CREAM, 85, 139, material.paper));
        g.fillRoundRect(-102, -60, 204, 188, 12, 12);
        g.setColor(ink.darker());
        g.fillOval(-89, -125, 54, 54);
        g.setColor(CREAM);
        g.drawOval(-89, -125, 54, 54);
        g.setFont(STAMP);
        g.drawString(card.badge(), -62 - g.getFontMetrics().stringWidth(card.badge()) / 2, -85);
        c.title(material.label, -18, -89, 25, CREAM);
        divider(g, -81, 81, 77);
        boolean deferred = material == Material.D && !card.reason().isBlank();
        c.lines(card.question(), -86, 27, 176, 16, deferred ? 1 : 2, ink);
        if (deferred) c.lines("暂缓 · " + card.reason(), -86, 52, 176, 16, 1, ink);
        String note = switch (material) {
            case D -> card.condition().isBlank() ? card.field() : "再议 · " + card.condition();
            case X -> "复评  " + card.grade();
            default -> card.field();
        };
        c.lines(note, -86, 108, 176, 16, 1, ink);
        String title = card.title().strip();
        // Balance short Chinese titles so a single character is not stranded on the last line.
        if (title.length() <= 16 && title.chars().allMatch(cp -> Character.isIdeographic(cp))) {
            int rows = Math.ceilDiv(title.length(), 8);
            int perLine = Math.ceilDiv(title.length(), Math.max(1, rows));
            var metrics = g.getFontMetrics(g.getFont().deriveFont(20f));
            for (int i = 0; i < rows; i++) {
                String line = title.substring(i * perLine, Math.min(title.length(), (i + 1) * perLine));
                c.text(line, -metrics.stringWidth(line) / 2, -17 + 14 * (2 * i - rows + 1), 20, INK);
            }
        } else {
            c.lines(title, -86, -31, 176, 19, 2, INK);
        }
    }

    private enum Material {
        A("黄金卡", 0x99601A, 0xFFE2A3), B("白银卡", 0x465E75, 0xDCE8EB),
        C("青铜卡", 0x81452B, 0xECD5BD), D("黑铁卡", 0x30383F, 0xDCDAD2),
        X("琉璃卡", 0x205D65, 0xBDE6DC);

        final String label;
        final Color ink;
        final Color paper;

        Material(String label, int ink, int paper) {
            this.label = label;
            this.ink = new Color(ink);
            this.paper = new Color(paper);
        }
    }

    private static void divider(Graphics2D g, int from, int to, int y) {
        g.setColor(BRASS);
        g.drawLine(from, y, to, y);
        star(g, (from + to) / 2.0, y, 6);
    }

    private static void star(Graphics2D g, double x, double y, double size) {
        Path2D path = new Path2D.Double();
        path.moveTo(x, y - size);
        for (int i = 1; i < 8; i++) {
            double radius = i % 2 == 0 ? size : size * 0.26;
            path.lineTo(x + radius * Math.sin(i * Math.PI / 4), y - radius * Math.cos(i * Math.PI / 4));
        }
        path.closePath();
        g.fill(path);
    }

    private static double ease(double t) {
        t = Math.clamp(t, 0.0, 1.0);
        return t * t * (3 - 2 * t);
    }
}
