package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** A time-based overlay of one saved draw. Painting never reads the pool or requests research. */
final class StudioReveal {
    private static final Pattern WHITESPACE = Pattern.compile("\\p{javaWhitespace}+");
    private static final long OPENING = 1_550_000_000L, FADE = 250_000_000L;
    private static final long GROUP = 4_100_000_000L, TURN = 540_000_000L, SPREAD = 1_134_000_000L;
    private static final long TRACE = 700_000_000L, FRAME = 1_000_000_000L / 60;
    private static final Material[] MATERIALS = Material.values();
    private static final Color INK = new Color(0x133C35), CREAM = new Color(0xFFF6DD);
    private static final Color GOLD = new Color(0xF5D38B), BRASS = new Color(0xAA8042);
    private static final Font TALLY = new Font(Font.SERIF, Font.BOLD, 18);
    private static final BufferedImage BOARD = board();
    private static final Color FOIL = new Color(0x74FFFFDB, true);
    private static final BasicStroke GOLD_LINE = line(2.6f), PLAIN_LINE = line(1.7f);
    private static final AtomicBoolean PREPARING = new AtomicBoolean();

    private final List<Card> dealt;
    private final String heading, result;
    private final StudioCardSkin skin;
    private BufferedImage reverse;
    private final long finalHold;
    private BufferedImage fadeTarget;
    private WritableRaster fadeView;
    private long fadeRevision;
    private StudioCanvas destination;
    private long finishAfter;
    private Future<BufferedImage> openingFace;
    private final boolean reducedMotion;
    private final long start, duration;
    private final int groups;
    private int requestedGroup = -1;
    private long goldenAt = Long.MAX_VALUE, lastFrame = Long.MIN_VALUE;
    private boolean heard;
    private final Material[] badges, best;
    private final int[][] totals;
    private final String[] summaries;
    // A fold completely covers the old face before the new face occupies the same surface.
    private final Face[] faces = new Face[10];
    private record Face(int index, BufferedImage pixels, BufferedImage portrait) {}

    // An asynchronous decode only invalidates cards which were painted without that portrait.
    void refreshPortraits() {
        if (openingFace != null && StudioSubjectArt.portrait(dealt.getFirst()) != null) openingFace = null;
        for (int i = 0; i < faces.length; i++) {
            var face = faces[i];
            if (face != null && face.portrait() == null && StudioSubjectArt.portrait(dealt.get(face.index())) != null) {
                faces[i] = null;
            }
        }
    }

    StudioReveal(Batch batch, long startNanos) {
        this(batch, startNanos, false);
    }

    StudioReveal(Batch batch, long startNanos, boolean reducedMotion) {
        this(batch, startNanos, reducedMotion, StudioCardSkin.CAMPUS);
    }

    StudioReveal(Batch batch, long startNanos, boolean reducedMotion, StudioCardSkin skin) {
        this(batch, startNanos, reducedMotion, skin, false);
    }

    StudioReveal(Batch batch, long startNanos, boolean reducedMotion, StudioCardSkin skin, boolean replay) {
        dealt = batch.faces();
        heading = replay ? "重播揭牌" : "选题揭晓";
        int pending = batch.pendingCount(), rejected = batch.rejectedCount();
        result = "返回 " + batch.registered() + " 题 · 入池 " + batch.cards().size() + " 张"
                + (pending == 0 ? "" : " · 待核 " + pending + " 张")
                + (pending > 0 && rejected == 0 ? "" : " · 废牌 F " + rejected + " 张");
        this.skin = skin;
        this.reducedMotion = reducedMotion;
        start = startNanos;
        groups = Math.ceilDiv(dealt.size(), 10);
        duration = groups == 0 ? 0 : OPENING + GROUP * groups + FADE;
        badges = new Material[dealt.size()];
        int lastCount = groups == 0 ? 0 : count(groups - 1);
        finalHold = groups == 0 || reducedMotion ? duration
                : duration - FADE - GROUP + settledAt(lastCount - 1, lastCount) + TRACE;
        totals = new int[badges.length + 1][];
        totals[0] = new int[MATERIALS.length];
        best = new Material[groups];
        for (int i = 0; i < badges.length; i++) {
            var card = dealt.get(i);
            Material badge = card.pendingReview() ? Material.PENDING : Material.valueOf(card.badge());
            badges[i] = badge;
            int group = i / 10;
            if (badge == Material.A && goldenAt == Long.MAX_VALUE) {
                goldenAt = OPENING + group * GROUP + settledAt(i % 10, count(group));
            }
            totals[i + 1] = totals[i].clone();
            totals[i + 1][badge.ordinal()]++;
            if (best[group] == null || badge.compareTo(best[group]) < 0) best[group] = badge;
        }
        summaries = new String[groups];
        for (int i = 0; i < groups; i++) {
            String progress = groups > 1 ? "第 " + (i + 1) + " / " + groups + " 页     ·     " : "";
            summaries[i] = progress + "本次揭牌  " + dealt.size() + "  张";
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

    /** The caller uses the same timestamp for this check and paint, including the first fade frame. */
    boolean opaque(long nowNanos) {
        return active(nowNanos) && (reducedMotion || duration - (nowNanos - start) >= FADE);
    }

    // Spread the background and controls across idle game ticks. Leave the live canvas
    // and its Skip control alone. A time jump or a later view change falls back to paintOverView.
    void prepareFade(StudioCanvas c, ResearchSession session, long nowNanos) {
        long elapsed = nowNanos - start;
        if (fadeView != null || elapsed < finalHold + FRAME || elapsed >= duration - FADE - FRAME) return;
        if (fadeTarget == null) {
            destination = c.revealBackground(session);
            fadeTarget = c.frame;
            fadeRevision = session.revision();
            finishAfter = elapsed + FRAME;
        } else if (destination != null && elapsed >= finishAfter) {
            if (fadeTarget == c.frame && fadeRevision == session.revision()) {
                destination.finishRevealDestination(session);
                fadeView = destination.frame.getRaster();
            }
            destination = null;
        }
    }

    boolean paintBeforeView(StudioCanvas c, long nowNanos, long revision) {
        if (!active(nowNanos)) return false;
        if (!opaque(nowNanos)) {
            if (fadeView == null || fadeTarget != c.frame || fadeRevision != revision) return false;
            c.frame.getRaster().setDataElements(0, 0, fadeView);
        }
        paint(c, nowNanos);
        return true;
    }

    void paintOverView(StudioCanvas c, long nowNanos, long revision) {
        if (!active(nowNanos)) return;
        destination = null;
        fadeView = c.frame.copyData(fadeView);
        fadeTarget = c.frame;
        fadeRevision = revision;
        paint(c, nowNanos);
    }

    /** Animate at 60 Hz and reuse the settled frame while the player reads. */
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
        // ResearchSession increments its revision for each requested animation frame.
        // Any additional visual change invalidates the destination on the next paint.
        if (fadeView != null) fadeRevision++;
        return true;
    }

    // Queue just one page on the existing portrait decoder. The next page can start
    // decoding during the preceding page's reading pause, before its first fold.
    void requestPortraits(int group, Consumer<Card> request) {
        if (group == requestedGroup) return;
        requestedGroup = group;
        int first = group * faces.length;
        for (int i = 0; i < count(group); i++) request.accept(dealt.get(first + i));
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
            requestPortraits(group + 1 < groups && local >= settledAt(count - 1, count) ? group + 1 : group,
                    StudioSubjectArt::portrait);
            if (!reducedMotion && elapsed < OPENING) prepareFirstFace(g);
            float alpha = reducedMotion ? 1 : (float) ease((duration - elapsed) / (double) FADE);
            g.setComposite(AlphaComposite.SrcOver.derive(alpha));
            // The pool underneath already contains the new cards. Hide it even on the first frame.
            if (g.getRenderingHint(RenderingHints.KEY_INTERPOLATION) == RenderingHints.VALUE_INTERPOLATION_BILINEAR
                    && g.getTransform().isIdentity()) {
                g.drawImage(Backdrop.IMAGE, 0, 0, null);
            } else {
                g.drawImage(BOARD, 0, 0, 1440, 900, null);
            }
            g.setColor(BRASS);
            g.drawRoundRect(26, 24, 1388, 852, 27, 27);
            g.drawRoundRect(32, 30, 1376, 840, 22, 22);
            c.title(heading, 636, 93, 42, CREAM);
            int size = 20;
            while (size > 14 && c.width(result, size) > 350) size--;
            c.text(result, 75, 95, size, GOLD);
            Font summaryFont = g.getFont().deriveFont(21f);
            divider(g, Math.max(440, 90 + c.width(result, size)), 600, 78);
            divider(g, 840, 1000, 78);
            double opening = reducedMotion ? 1 : Math.min(1, elapsed / (double) OPENING);
            if (opening < 1) orbit(g, elapsed / 1e9, OPENING / 1e9);
            if (reducedMotion) c.text(c.tr("ui.reveal.stepByStepRevelationThe"), 75, 126, 16, CREAM);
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
            c.button("reveal_skip", c.tr("ui.reveal.skipTheUnveiling"), 1218, 90, 142, 49, true, false);
        } finally {
            c.g = base;
            g.dispose();
        }
    }

    private void groupBadges(StudioCanvas c, int current, boolean complete) {
        var g = c.g;
        // The saved cards can exceed the requested count. Keep the page markers clear of Skip.
        int visible = Math.min(groups, 10);
        int from = Math.clamp(current - visible / 2, 0, groups - visible);
        int first = 720 - (visible - 1) * 24;
        g.setColor(BRASS);
        g.drawLine(first, 124, 1440 - first, 124);
        for (int i = from; i < from + visible; i++) {
            int x = first + 48 * (i - from);
            boolean done = i < current || i == current && complete;
            var material = done ? best[i] : null;
            boolean plain = material == null || material == Material.X;
            g.setColor(plain ? INK : material.paper);
            g.fillOval(x - 13, 111, 26, 26);
            g.setColor(i == current ? CREAM : BRASS);
            g.drawOval(x - 13, 111, 26, 26);
            if (i == current) g.drawOval(x - 16, 108, 32, 32);
            if (material == Material.PENDING) {
                c.text(c.tr("caption.deck.pending"), x - c.width(c.tr("caption.deck.pending"), 11) / 2, 128, 11, material.ink);
            } else if (done) {
                c.text(material.name(), x - 6, 130, 16, plain ? CREAM : material.ink);
            } else {
                String page = Integer.toString(i + 1);
                int size = page.length() > 2 ? 12 : 15;
                c.text(page, x - c.width(page, size) / 2, 130, size, i == current ? CREAM : GOLD);
            }
        }
    }

    private void distribution(StudioCanvas c, int revealed) {
        int[] counts = totals[revealed];
        int slots = 0;
        for (Material material : MATERIALS) if (material.showTally(counts[material.ordinal()])) slots++;
        int left = 720 - (60 + slots * 94) / 2;
        c.text(c.tr("ui.reveal.theResultsHaveBeenAnnounced"), left, 803, 18, CREAM);
        int x = left;
        for (Material material : MATERIALS) {
            int count = counts[material.ordinal()];
            if (!material.showTally(count)) continue;
            x += 94;
            var g = c.g;
            g.setColor(material.paper);
            if (material == Material.PENDING) {
                g.fillRoundRect(x - 19, 782, 38, 28, 20, 20);
                c.text(c.tr("caption.deck.pending"), x - c.width(c.tr("caption.deck.pending"), 15) / 2, 802, 15, material.ink);
                c.text("× " + count, x + 24, 803, 18, CREAM);
                continue;
            }
            g.fillOval(x - 14, 782, 28, 28);
            g.setColor(material.ink);
            var glyph = TALLY.createGlyphVector(g.getFontRenderContext(), material.name());
            var bounds = glyph.getVisualBounds();
            g.drawGlyphVector(glyph, (float) (x - bounds.getCenterX()), (float) (796 - bounds.getCenterY()));
            c.text("× " + count, x + 21, 803, 18, CREAM);
        }
    }

    /** One immutable background at the canvas resolution. Contains no batch or player data. */
    private static final class Backdrop {
        static final BufferedImage IMAGE = new BufferedImage(1440, 900, BufferedImage.TYPE_INT_RGB);
        static {
            var g = IMAGE.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(BOARD, 0, 0, IMAGE.getWidth(), IMAGE.getHeight(), null);
            } finally {
                g.dispose();
            }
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
            StudioSkinAtlas.shadow(g, skin, -112, -139);
            int index = group * 10 + i;
            if (!reducedMotion && group > 0 && turn < 1) {
                fold(c, index, count, turn);
            } else if (turn < 0.5) {
                back(c);
            } else {
                float fade = (float) (0.35 + 0.65 * ease((turn - 0.5) * 3));
                g.setComposite(AlphaComposite.SrcOver.derive(alpha * fade));
                face(c, index);
            }
            Material material = badges[index];
            if (trace > 0 && material == best[group] && material.ranked()) frame(g, material, trace);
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

    private void fold(StudioCanvas c, int index, int count, double turn) {
        var g = c.g;
        boolean incoming = turn > 0.5;
        int edge = (int) (448 * (incoming ? turn - 0.5 : turn)) - 112;
        // A shorter last row is re-centred. Never move an earlier face to a new slot.
        if (!incoming && (count < 10 || edge == 112)) {
            back(c);
        } else {
            // Keep the regions disjoint even if the artwork contains translucent details.
            var clip = g.getClip();
            g.clipRect(incoming ? -112 : edge, -139, incoming ? edge + 112 : 112 - edge, 278);
            face(c, incoming ? index : index - 10);
            g.setClip(clip);
            if (turn > 0) {
                g.clipRect(incoming ? edge : -112, -139, incoming ? 112 - edge : edge + 112, 278);
                back(c);
                g.setClip(clip);
            }
        }
        if (turn > 0) {
            g.setColor(GOLD);
            g.drawLine(edge, -130, edge, 130);
        }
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

    // First use of the text shaper and font fallback can take longer than a flip. Do that
    // work during the opening on a private surface. Never queue a batch, wait or share faces.
    private void prepareFirstFace(Graphics2D g) {
        if (openingFace != null || faces[0] != null || !PREPARING.compareAndSet(false, true)) return;
        var style = skin;
        var first = dealt.getFirst();
        var hints = g.getRenderingHints();
        var task = new FutureTask<>(() -> {
            try {
                return renderCard(hints, style, first, null);
            } finally {
                PREPARING.set(false);
            }
        });
        openingFace = task;
        Thread.ofVirtual().name("first-reveal-card").start(task);
    }

    private void back(StudioCanvas c) {
        if (reverse == null) reverse = renderCard(c.g.getRenderingHints(), skin, null, null);
        c.g.drawImage(reverse, -112, -139, null);
    }

    private void face(StudioCanvas c, int index) {
        int slot = index % faces.length;
        var saved = faces[slot];
        if (saved == null || saved.index() != index) {
            var portrait = StudioSubjectArt.portrait(dealt.get(index));
            var image = index == 0 && portrait == null && openingFace != null && openingFace.state() == Future.State.SUCCESS
                    ? openingFace.resultNow()
                    : renderCard(c.g.getRenderingHints(), skin, dealt.get(index), saved == null ? null : saved.pixels());
            if (slot == 0) openingFace = null;
            faces[slot] = saved = new Face(index, image, portrait);
        }
        c.g.drawImage(saved.pixels(), -112, -139, null);
    }

    /** Rasterize one common back and reuse ten full-size surfaces across all groups. */
    private static BufferedImage renderCard(RenderingHints hints, StudioCardSkin skin, Card card, BufferedImage image) {
        if (image == null) image = new BufferedImage(224, 278, BufferedImage.TYPE_INT_ARGB_PRE);
        var surface = image.createGraphics();
        try {
            surface.setRenderingHints(hints);
            surface.setComposite(AlphaComposite.Clear);
            surface.fillRect(0, 0, image.getWidth(), image.getHeight());
            surface.setComposite(AlphaComposite.SrcOver);
            if (card == null) StudioSkinAtlas.draw(surface, skin, "", 0, 0);
            else StudioCardArt.face(surface, skin, card, 0, 0);
            return image;
        } finally {
            surface.dispose();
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
        D(0x30383F, 0xDCDAD2), X(0x205D65, 0xBDE6DC),
        PENDING(StudioCardArt.PENDING_INK.getRGB(), StudioCardArt.PENDING_PAPER.getRGB()), F(0x84313F, 0xF5CED1);

        final Color ink;
        final Color paper;

        Material(int ink, int paper) {
            this.ink = new Color(ink);
            this.paper = new Color(paper);
        }

        boolean ranked() { return this != X && this != PENDING && this != F; }
        boolean showTally(int count) { return ranked() || count > 0; }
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
