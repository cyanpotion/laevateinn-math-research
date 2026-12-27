package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** A time-based overlay of one saved draw. Painting never reads the pool or requests research. */
final class StudioReveal {
    private static final Pattern WHITESPACE = Pattern.compile("\\p{javaWhitespace}+");
    private static final long OPENING = 1_550_000_000L, FADE = 250_000_000L;
    private static final long GROUP = 4_100_000_000L, TURN = 540_000_000L, SPREAD = 1_134_000_000L;
    private static final long TRACE = 700_000_000L, FRAME = 33_333_333L;
    private static final Material[] MATERIALS = Material.values();
    private static final Color INK = new Color(0x133C35), CREAM = new Color(0xFFF6DD);
    private static final Color GOLD = new Color(0xF5D38B), BRASS = new Color(0xAA8042);
    private static final Font STAMP = new Font(Font.SERIF, Font.BOLD, 37);
    private static final Font TALLY = STAMP.deriveFont(18f);
    private static final BufferedImage BOARD = board(), BACK = back();
    private static final Color SHADOW = new Color(0x58050E0B, true);
    private static final Color FOIL = new Color(0x74FFFFDB, true);
    private static final BasicStroke GOLD_LINE = line(2.6f), PLAIN_LINE = line(1.7f);

    private final Batch batch;
    private final boolean reducedMotion;
    private final long start, duration;
    private final int groups;
    private long goldenAt = Long.MAX_VALUE, lastFrame = Long.MIN_VALUE;
    private boolean heard;
    private final Material[] badges, best;
    private final int[][] totals;
    private final String[] summaries;
    // A fold completely covers the old face before the new face occupies the same surface.
    private final Face[] faces = new Face[10];
    private record Face(int index, BufferedImage pixels) {}

    StudioReveal(Batch batch, long startNanos) {
        this(batch, startNanos, false);
    }

    StudioReveal(Batch batch, long startNanos, boolean reducedMotion) {
        this.batch = batch;
        this.reducedMotion = reducedMotion;
        start = startNanos;
        groups = Math.ceilDiv(batch.cards().size(), 10);
        duration = groups == 0 ? 0 : OPENING + GROUP * groups + FADE;
        badges = new Material[batch.cards().size()];
        totals = new int[badges.length + 1][];
        totals[0] = new int[MATERIALS.length];
        best = new Material[groups];
        for (int i = 0; i < badges.length; i++) {
            Material badge = Material.valueOf(batch.cards().get(i).badge());
            badges[i] = badge;
            int group = i / 10;
            if (badge == Material.A && goldenAt == Long.MAX_VALUE) {
                goldenAt = OPENING + group * GROUP + settledAt(i % 10, count(group));
            }
            totals[i + 1] = totals[i].clone();
            totals[i + 1][badge.ordinal()]++;
            if (badge != Material.X && (best[group] == null || badge.compareTo(best[group]) < 0)) best[group] = badge;
        }
        summaries = new String[groups];
        for (int i = 0; i < groups; i++) {
            String progress = groups > 1 ? "第 " + (i + 1) + " / " + groups + " 组     ·     " : "";
            summaries[i] = progress + "本批入池  " + badges.length + " / " + batch.target()
                    + "  张     ·     缺额  " + batch.deficit() + "  张";
        }
    }

    private int count(int group) { return Math.min(10, badges.length - group * 10); }

    private long settledAt(int slot, int count) {
        // With reduced motion a row changes once, when its last actual card would have settled.
        int last = reducedMotion ? Math.min(count - 1, slot / 5 * 5 + 4) : slot;
        return TURN + SPREAD * last / Math.max(1, count - 1);
    }

    private int group(long elapsed) {
        return Math.min(groups - 1, (int) (Math.max(0, elapsed - OPENING) / GROUP));
    }

    long durationNanos() { return duration; }

    boolean firstGolden(long nowNanos) {
        long elapsed = nowNanos - start;
        if (heard || !active(nowNanos) || elapsed < goldenAt || group(elapsed) != group(goldenAt)) return false;
        heard = true;
        lastFrame = Long.MIN_VALUE;
        return true;
    }

    boolean active(long nowNanos) {
        long elapsed = nowNanos - start;
        return elapsed >= 0 && elapsed < duration;
    }

    /** Cap the animated portion at 30 fps and reuse the settled frame while the player reads. */
    boolean redraw(long nowNanos) {
        if (!active(nowNanos)) return false;
        long elapsed = nowNanos - start;
        int group = group(elapsed);
        long local = elapsed - OPENING - group * GROUP;
        int count = count(group);
        long frame;
        if (reducedMotion) {
            int rows = local >= settledAt(0, count) ? 1 : 0;
            if (count > 5 && local >= settledAt(count - 1, count)) rows++;
            frame = group * 3L + rows;
        } else {
            boolean settled = local >= settledAt(count - 1, count) + TRACE;
            frame = settled && elapsed < duration - FADE ? -1L - group : elapsed / FRAME;
        }
        if (frame == lastFrame) return false;
        lastFrame = frame;
        return true;
    }

    void paint(StudioCanvas c, long nowNanos) {
        if (!active(nowNanos)) return;
        c.controls.clear();
        Graphics2D base = c.g;
        Graphics2D g = (Graphics2D) base.create();
        c.g = g;
        try {
            long elapsed = nowNanos - start;
            int group = group(elapsed);
            long local = elapsed - OPENING - group * GROUP;
            int first = group * 10, count = count(group);
            float alpha = reducedMotion ? 1 : (float) ease((duration - elapsed) / (double) FADE);
            g.setComposite(AlphaComposite.SrcOver.derive(alpha));
            // The pool underneath already contains the new cards. Hide it even on the first frame.
            g.drawImage(BOARD, 0, 0, 1440, 900, null);
            g.setColor(BRASS);
            g.drawRoundRect(26, 24, 1388, 852, 27, 27);
            g.drawRoundRect(32, 30, 1376, 840, 22, 22);
            c.title("选题揭晓", 636, 93, 42, CREAM);
            c.text("登记  " + batch.registered() + "  题", 75, 95, 20, GOLD);
            Font summaryFont = g.getFont().deriveFont(21f);
            divider(g, 440, 600, 78);
            divider(g, 840, 1000, 78);
            double opening = reducedMotion ? 1 : Math.min(1, elapsed / (double) OPENING);
            if (opening < 1) orbit(g, elapsed / 1e9, OPENING / 1e9);
            if (reducedMotion) c.text("逐行揭晓  ·  已减少动效", 75, 126, 16, CREAM);
            long sinceGroup = local - settledAt(count - 1, count);
            double trace = reducedMotion ? (sinceGroup >= 0 ? 1 : 0) : ease(sinceGroup / (double) TRACE);
            groupBadges(c, group, sinceGroup >= 0);
            int revealed = first;
            for (int i = 0; i < count; i++) {
                long sinceCard = local - settledAt(i, count);
                double turn = reducedMotion ? (sinceCard >= 0 ? 1 : 0) : ease((sinceCard + TURN) / (double) TURN);
                if (sinceCard >= 0) revealed++;
                double arrival = ease((opening - 0.44 - 0.01 * i) / 0.46);
                double appear = ease((opening - 0.024 * i) / 0.24);
                if (appear > 0 && alpha > 0) {
                    deal(c, i, count, elapsed / 1e9, arrival, appear, turn, group, trace, alpha);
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

    private void groupBadges(StudioCanvas c, int current, boolean complete) {
        var g = c.g;
        int first = 720 - (groups - 1) * 24;
        g.setColor(BRASS);
        g.drawLine(first, 124, 1440 - first, 124);
        for (int i = 0; i < groups; i++) {
            int x = first + 48 * i;
            boolean done = i < current || i == current && complete;
            var material = done ? best[i] : null;
            g.setColor(material == null ? INK : material.paper);
            g.fillOval(x - 13, 111, 26, 26);
            g.setColor(i == current ? CREAM : BRASS);
            g.drawOval(x - 13, 111, 26, 26);
            if (i == current) g.drawOval(x - 16, 108, 32, 32);
            if (done) {
                var badge = material == null ? Material.X : material;
                c.text(badge.name(), x - 6, 130, 16, material == null ? CREAM : badge.ink);
            } else {
                c.text(Integer.toString(i + 1), x - (i < 9 ? 5 : 9), 130, 15, i == current ? CREAM : GOLD);
            }
        }
    }

    private void distribution(StudioCanvas c, int revealed) {
        int[] counts = totals[revealed];
        int slots = counts[Material.X.ordinal()] == 0 ? 4 : 5;
        int left = 720 - (60 + slots * 94) / 2;
        c.text("已揭晓", left, 803, 18, CREAM);
        for (int i = 0; i < slots; i++) {
            Material material = MATERIALS[i];
            int x = left + 94 + i * 94;
            var g = c.g;
            g.setColor(material.paper);
            g.fillOval(x - 14, 782, 28, 28);
            g.setColor(material.ink);
            StudioPool.emblem(g, material.name(), TALLY, x, 796);
            c.text("× " + counts[i], x + 21, 803, 18, CREAM);
        }
    }

    private static BufferedImage board() {
        var image = new BufferedImage(360, 225, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
            g.setPaint(new RadialGradientPaint(180, 110, 201, new float[]{0, 0.7f, 1},
                    new Color[]{new Color(0x21554B), new Color(0x0D342F), new Color(0x051C1A)}));
            g.fillRect(0, 0, 360, 225);
            var dust = new Color(0x627658);
            for (int i = 0; i < 82; i++) {
                g.setColor(i % 3 == 0 ? BRASS : dust);
                g.fillRect(16 + (173 * i) % 325, 34 + (233 * i) % 157, 1, 1);
            }
        } finally {
            g.dispose();
        }
        return image;
    }

    private static void orbit(Graphics2D parent, double seconds, double opening) {
        Graphics2D g = (Graphics2D) parent.create();
        try {
            g.setComposite(AlphaComposite.SrcOver.derive((float) ease((opening - seconds) / 0.42)));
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
            double pulse = group == 0 && turn < 1 ? Math.sin(Math.PI * turn) : 0;
            double scale = (0.28 + 0.2 * appear) * (1 - arrived) + arrived * (count <= 4 ? 1.09 : 1.0);
            if (arrived == 1) {
                g.translate(720 + x, 449 + y - 8 * pulse);
            } else {
                double angle = Math.PI * 2 * i / count + seconds * 0.74;
                double radius = count == 1 ? 0 : 246 * appear * (1 - arrived);
                g.translate(720 + x * arrived + radius * Math.sin(angle), 449 + y * arrived - radius * Math.cos(angle));
                g.rotate((1 - arrived) * Math.sin(angle) * 0.34);
            }
            g.setComposite(AlphaComposite.SrcOver.derive((float) (alpha * appear)));
            // Keep the paper visible across groups. Only the first group turns edge-on.
            double width = pulse > 0 ? Math.max(0.035, Math.abs(Math.cos(Math.PI * turn))) : 1;
            g.scale(scale * width, scale);
            g.setColor(SHADOW);
            g.fillRoundRect(-106, -132, 224, 278, 20, 20);
            int index = group * 10 + i;
            if (reducedMotion && turn == 0) {
                waiting(c, index + 1);
            } else if (group > 0 && turn < 1) {
                // A short final group is re-centred. An old card moved to a new slot looks like
                // a duplicate draw, so wipe from a neutral back in that layout.
                if (turn > 0.5) face(c, index);
                else if (count == 10) face(c, index - 10);
                else g.drawImage(BACK, -112, -139, null);
                if (turn > 0) fold(g, turn);
            } else if (turn >= 0.5) {
                float fade = (float) (0.35 + 0.65 * ease((turn - 0.5) * 3));
                g.setComposite(AlphaComposite.SrcOver.derive(alpha * fade));
                face(c, index);
            } else {
                g.drawImage(BACK, -112, -139, null);
            }
            Material material = badges[index];
            if (trace > 0 && material == best[group]) frame(g, material, trace);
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

    /** Match the final card's dark header and light paper to avoid large luminance changes. */
    private static void waiting(StudioCanvas c, int number) {
        var g = c.g;
        g.setColor(INK);
        g.fillRoundRect(-112, -139, 224, 278, 20, 20);
        g.setColor(BRASS);
        g.drawRoundRect(-107, -134, 214, 268, 18, 18);
        g.setColor(CREAM);
        g.fillRoundRect(-102, -60, 204, 188, 12, 12);
        c.text("待揭晓", -32, -91, 21, CREAM);
        g.setColor(GOLD);
        star(g, -74, -98, 6);
        star(g, 74, -98, 6);
        divider(g, -70, 70, 77);
        g.setFont(STAMP);
        g.setColor(BRASS);
        String label = number < 10 ? "0" + number : Integer.toString(number);
        g.drawString(label, -g.getFontMetrics().stringWidth(label) / 2, 36);
    }

    private static void fold(Graphics2D g, double turn) {
        int edge = (int) (448 * (turn > 0.5 ? turn - 0.5 : turn)) - 112;
        var clip = g.getClip();
        if (turn > 0.5) g.clipRect(edge, -139, 112 - edge, 278);
        else g.clipRect(-112, -139, edge + 112, 278);
        g.setColor(CREAM);
        g.fillRoundRect(-112, -139, 224, 278, 20, 20);
        g.setColor(BRASS);
        g.drawRoundRect(-106, -133, 212, 266, 17, 17);
        star(g, 0, 0, 18);
        g.setClip(clip);
        g.setColor(GOLD);
        g.drawLine(edge, -130, edge, 130);
    }

    private static BasicStroke line(float thickness) {
        return new BasicStroke(thickness, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    }

    private static void frame(Graphics2D g, Material material, double trace) {
        // Tied cards close their four corners together, then hold the line without pulsing.
        boolean gold = material == Material.A;
        g.setColor(gold ? GOLD : material.paper);
        g.setStroke(gold ? GOLD_LINE : PLAIN_LINE);
        for (int x = -1; x <= 1; x += 2) {
            for (int y = -1; y <= 1; y += 2) {
                int dx = (int) Math.round(116 * (1 - trace)) * x;
                int dy = (int) Math.round(143 * (1 - trace)) * y;
                g.drawLine(116 * x, 143 * y, dx, 143 * y);
                g.drawLine(116 * x, 143 * y, 116 * x, dy);
                if (gold) star(g, 116 * x, 143 * y, 4 + 6 * Math.sin(trace * Math.PI));
            }
        }
        if (gold && trace < 1) {
            int x = (int) (trace * 274) - 151;
            g.clipRect(-100, -129, 200, 66);
            g.setColor(FOIL);
            g.fillPolygon(new int[]{x, x + 17, x + 41, x + 24}, new int[]{-63, -63, -129, -129}, 4);
        }
    }

    private static BufferedImage back() {
        var image = new BufferedImage(224, 278, BufferedImage.TYPE_INT_ARGB_PRE);
        var g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.translate(112, 139);
            drawBack(g);
        } finally {
            g.dispose();
        }
        return image;
    }

    private static void drawBack(Graphics2D g) {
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
                // Use the same studio text font as the group badges, independent of the serif card stamp.
                drawFace(c, batch.cards().get(index), badges[index], base.getFont());
                faces[slot] = saved = new Face(index, image);
            } finally {
                c.g = base;
                surface.dispose();
            }
        }
        c.g.drawImage(saved.pixels(), -112, -139, null);
    }

    private static void drawFace(StudioCanvas c, Card card, Material material, Font font) {
        var g = c.g;
        Color ink = material.ink;
        g.setPaint(new GradientPaint(-97, -137, ink.brighter(), 97, 61, ink));
        g.fillRoundRect(-112, -139, 224, 278, 20, 20);
        g.setColor(material == Material.A ? GOLD : new Color(255, 246, 212, 163));
        g.drawRoundRect(-108, -135, 216, 270, 17, 17);
        if (material == Material.A) g.drawRoundRect(-105, -132, 210, 264, 14, 14);
        if (material == Material.D) {
            for (int x : new int[]{-101, 101}) for (int y : new int[]{-126, 126}) g.fillOval(x - 3, y - 3, 6, 6);
        }
        for (int side : new int[]{-1, 1}) {
            g.drawLine(36 * side, -98, 55 * side, -98);
            g.drawLine(75 * side, -98, 89 * side, -98);
            int x = side * 65;
            switch (material) {
                case A -> star(g, x, -98, 9);
                case B -> g.drawOval(x - 4, -102, 8, 8);
                case C -> g.fillPolygon(new int[]{x, x + 3, x, x - 3}, new int[]{-104, -98, -92, -98}, 4);
                case D -> g.fillOval(x - 2, -100, 4, 4);
                case X -> g.drawPolygon(new int[]{x, x + 5, x, x - 5}, new int[]{-105, -98, -91, -98}, 4);
            }
        }
        g.setPaint(new GradientPaint(0, -64, CREAM, 85, 139, material.paper));
        g.fillRoundRect(-102, -60, 204, 188, 12, 12);
        g.setColor(ink.darker());
        g.fillOval(-27, -125, 54, 54);
        g.setColor(CREAM);
        g.drawOval(-27, -125, 54, 54);
        if (material == Material.A) g.drawOval(-30, -128, 60, 60);
        StudioPool.emblem(g, card.badge(), STAMP, 0, -98);
        divider(g, -81, 81, 77);
        g.clipRect(-93, -56, 186, 182);
        title(c, font, card.title().strip());
        var body = g.getFontMetrics(font.deriveFont(16f));
        boolean deferred = material == Material.D && !card.reason().isBlank();
        detail(c, body, card.question(), 27, deferred ? 1 : 2, ink);
        if (deferred) detail(c, body, "暂缓 · " + card.reason(), 52, 1, ink);
        String note = switch (material) {
            case D -> card.condition().isBlank() ? card.field() : "再议 · " + card.condition();
            case X -> "复评  " + card.grade();
            default -> card.field();
        };
        detail(c, body, note, 108, 1, ink);
    }

    private static void detail(StudioCanvas c, FontMetrics metrics, String text, int y, int rows, Color ink) {
        for (String line : wrap(text, metrics, 172, rows).lines()) {
            c.text(line, -86, y, 16, ink);
            y += 24;
        }
    }

    private static void title(StudioCanvas c, Font font, String title) {
        boolean han = title.length() <= 66 && title.codePoints().allMatch(Character::isIdeographic);
        int size = han ? 20 : 19;
        var metrics = c.g.getFontMetrics(font.deriveFont((float) size));
        var layout = wrap(title, metrics, 180, 2);
        // Try a third row and smaller type before splitting a long word or dropping the ending.
        while ((layout.truncated() || layout.splitWord()) && size > 16) {
            size = size == 20 ? 18 : 16;
            metrics = c.g.getFontMetrics(font.deriveFont((float) size));
            layout = wrap(title, metrics, 180, 3);
        }
        int rows = layout.lines().size();
        if (han && rows > 1 && !layout.truncated()) {
            // Balance Chinese titles so a single character is not stranded on the last line.
            int width = Math.ceilDiv(metrics.stringWidth(title), rows) + size - 1;
            var balanced = wrap(title, metrics, Math.min(width, 180), rows);
            if (!balanced.truncated()) layout = balanced;
        }
        for (int i = 0; i < rows; i++) {
            String line = layout.lines().get(i);
            c.text(line, -metrics.stringWidth(line) / 2, -18 + 11 * (2 * i - rows + 1), size, INK);
        }
    }

    record Rows(List<String> lines, boolean truncated, boolean splitWord) { }

    /** Prefer natural line boundaries, then fall back to whole graphemes for an oversized token. */
    static Rows wrap(String value, FontMetrics metrics, int width, int maxRows) {
        String text = WHITESPACE.matcher(value.strip()).replaceAll(" ");
        if (text.isEmpty()) return new Rows(List.of(), false, false);
        if (maxRows <= 0 || width <= 0) return new Rows(List.of(), true, false);
        if (text.length() <= 64 && metrics.stringWidth(text) <= width) return new Rows(List.of(text), false, false);
        var lines = new ArrayList<String>(maxRows);
        var words = BreakIterator.getLineInstance(Locale.ROOT);
        var characters = BreakIterator.getCharacterInstance(Locale.ROOT);
        words.setText(text);
        characters.setText(text);
        boolean split = false;
        int start = 0;
        while (start < text.length() && lines.size() < maxRows) {
            int end = start;
            for (int next = characters.following(start); next != BreakIterator.DONE; next = characters.next()) {
                if (metrics.stringWidth(text.substring(start, next)) > width) break;
                end = next;
            }
            if (end == text.length()) {
                lines.add(text.substring(start));
                return new Rows(lines, false, split);
            }
            boolean last = lines.size() == maxRows - 1 || end == start;
            if (last) {
                if (metrics.stringWidth("…") > width) break;
                while (end > start && metrics.stringWidth(text.substring(start, end).stripTrailing() + "…") > width) {
                    end = characters.preceding(end);
                }
            }
            if (end > start && !Character.isWhitespace(text.codePointAt(end)) && !words.isBoundary(end)) {
                int previous = words.preceding(end);
                if (previous > start && characters.isBoundary(previous)) end = previous;
                else split = true;
            }
            String line = text.substring(start, end).stripTrailing();
            lines.add(last ? line + "…" : line);
            if (last) break;
            start = end;
            while (start < text.length() && Character.isWhitespace(text.codePointAt(start))) {
                start += Character.charCount(text.codePointAt(start));
            }
        }
        return new Rows(lines, start < text.length(), split);
    }

    private enum Material {
        A(0x99601A, 0xFFE2A3), B(0x465E75, 0xDCE8EB), C(0x81452B, 0xECD5BD),
        D(0x30383F, 0xDCDAD2), X(0x205D65, 0xBDE6DC);

        final Color ink;
        final Color paper;

        Material(int ink, int paper) {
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
