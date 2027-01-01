package com.xenoamess.cyan_potion.laevateinn;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.LinearGradientPaint;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** The pool sets the draw preference. The portraits and their orbits are decoration, never hit targets. */
final class StudioDrawBanner {
    private StudioDrawBanner() {}
    private static final Color IVORY = new Color(0xfffaea), GOLD = new Color(0xffd690);
    private static final Color SHADE = new Color(0x051521);
    private static final RoundRectangle2D FRAME = new RoundRectangle2D.Double(36, 102, 1368, 626, 23, 23);
    private static final Map<StudioDrawPool, List<StudioDrawSubject>> HOUSES =
            Arrays.stream(StudioDrawPool.values()).collect(Collectors.toUnmodifiableMap(p -> p,
                    p -> Arrays.stream(StudioDrawSubject.values()).filter(s -> p == StudioDrawPool.MIXED || s.group == p).toList()));

    static List<StudioDrawSubject> members(StudioDrawPool pool) { return HOUSES.get(pool); }
    static String name(StudioDrawSubject subject) { return StudioDrawCast.name(subject); }

    static String theme(StudioDrawPool pool) {
        return switch (pool) {
            case MIXED -> "综合数学";
            case ALGEBRA -> "代数战棋";
            case NUMBER -> "数论星图";
            case ANALYSIS -> "分析协奏曲";
            case GEOMETRY -> "几何茶会";
            case DISCRETE -> "组合灯会";
            case PROBABILITY -> "概率之夜";
            case LOGIC -> "逻辑书塔";
            case APPLIED -> "应用数学号";
        };
    }

    private static Color accent(StudioDrawPool pool) {
        return switch (pool) {
            case MIXED -> GOLD;
            case ALGEBRA -> new Color(0xdac6ff);
            case NUMBER -> new Color(0xffdc83);
            case ANALYSIS -> new Color(0x91f0ff);
            case GEOMETRY -> new Color(0xa1efbf);
            case DISCRETE -> new Color(0xffb089);
            case PROBABILITY -> new Color(0x81ebdf);
            case LOGIC -> new Color(0xffb5d3);
            case APPLIED -> new Color(0xffc267);
        };
    }

    static void paint(StudioCanvas c, ResearchSession s) {
        var pool = s.drawPool;
        Color accent = accent(pool);
        scene(c.g, pool, s.drawArtwork.scene(pool), StudioSubjectArt::portrait);
        heading(c, pool, accent);
        c.button("draw_pool_back", c.tr("ui.drawBanner.returnTheDeck"), 62, 125, 131, 43, false, false);
        if (s.canReadDrawTranscript() && !s.drawing() && s.progress.isEmpty()) {
            c.button("draw_transcript", c.tr("ui.drawBanner.lookingBackAtTheRecording"), 205, 125, 131, 43, false, true);
        }
        arrow(c, true, accent);
        arrow(c, false, accent);
        actions(c, s, accent);
        c.g.setColor(accent);
        c.g.draw(FRAME);
    }

    static void scene(Graphics2D parent, StudioDrawPool pool, BufferedImage image,
                      Function<StudioDrawSubject, BufferedImage> portrait) {
        var g = (Graphics2D) parent.create();
        try {
            g.clip(FRAME);
            g.setPaint(new GradientPaint(0, 100, new Color(0x213859), 0, 610, SHADE));
            g.fill(FRAME);
            // The keyboard player in the concert sits at 26% of the painting's width.
            // Fit that ensemble to the right of the caption without stretching the picture.
            int left = pool == StudioDrawPool.ANALYSIS ? 240 : 36;
            if (image != null) {
                int width = 1404 - left;
                int height = Math.round((float) width * image.getHeight() / image.getWidth());
                g.drawImage(image, left, 102, width, height, null);
            }
            g.setPaint(new LinearGradientPaint(left, 0, 515, 0, new float[]{0, .65f, .86f, 1},
                    new Color[]{SHADE, new Color(0xe0051521, true), new Color(0xb2051521, true),
                            new Color(0x00051521, true)}));
            g.fill(FRAME);
            g.setPaint(new GradientPaint(0, 490, new Color(0x00051521, true), 0, 610, SHADE));
            g.fill(FRAME);
            if (pool == StudioDrawPool.MIXED) constellation(g, portrait);
        } finally {
            g.dispose();
        }
    }

    private static void heading(StudioCanvas c, StudioDrawPool pool, Color accent) {
        var g = c.g;
        int x = 102;
        star(g, x + 8, 225, 10, accent);
        g.drawLine(x + 25, 225, x + 68, 225);
        c.text(c.tr("ui.drawBanner.topicCardPool0") + (pool.ordinal() + 1) + "  /  09", x + 82, 232, 19, accent);
        c.title(c.caption(theme(pool)), x - 3, 312, c.language.english() ? 41 : 65, IVORY);

        boolean mixed = pool == StudioDrawPool.MIXED;
        c.title(mixed ? c.tr("ui.drawBanner.comprehensivePool") + members(pool).size() + c.tr("ui.drawBanner.fields") : c.tr("ui.drawBanner.priorityDrawing") + c.caption(pool.label),
                x, 368, 26, accent);
        var labels = mixed ? Arrays.stream(StudioDrawPool.values()).filter(p -> p != StudioDrawPool.MIXED)
                .map(p -> c.caption(p.label)).toList() : members(pool).stream().map(it -> c.caption(it.label)).toList();
        String line = "";
        int y = 410;
        for (String label : labels) {
            String joined = line.isEmpty() ? label : line + (c.language.english() ? ", " : "、") + label;
            if (c.width(joined, 19) > 348) {
                c.text(line, x, y, 19, IVORY);
                y += 30;
                line = label;
            } else line = joined;
        }
        c.text(line, x, y, 19, IVORY);

        g.setColor(new Color(0x77ffffff, true));
        g.drawLine(150, 551, 406, 551);
        for (var item : StudioDrawPool.values()) {
            int center = 150 + item.ordinal() * 32;
            g.setColor(SHADE);
            g.fillOval(center - 6, 545, 12, 12);
            if (item == pool) {
                g.setColor(accent);
                g.drawOval(center - 11, 540, 22, 22);
                star(g, center, 551, 9, accent);
            } else {
                g.setColor(IVORY);
                g.fillOval(center - 3, 548, 6, 6);
            }
        }
    }

    private static void constellation(Graphics2D g, Function<StudioDrawSubject, BufferedImage> portrait) {
        // Paired inclined orbits behind the four rows of the observatory gallery.
        int center = 915;
        var old = g.getTransform();
        g.setColor(new Color(0x4606152c, true));
        g.fill(FRAME);
        g.setColor(new Color(0xa6ffdf91, true));
        for (int angle : new int[]{-15, 15}) {
            g.rotate(Math.toRadians(angle), center, 354);
            g.drawOval(center - 459, 165, 918, 378);
            g.drawOval(center - 466, 159, 932, 390);
            g.setTransform(old);
        }
        for (int i = 0; i < 7; i++) {
            int x = center + (i - 3) * 102;
            star(g, x, 129 + (i % 2) * 11, i == 3 ? 12 : 5, GOLD);
            star(g, x, 567 - (i % 2) * 11, i == 3 ? 12 : 5, GOLD);
        }
        var subjects = members(StudioDrawPool.MIXED);
        for (int i = 0; i < subjects.size(); i++) {
            // A shallow arch, in half-column units about the centre, clear of the right arrow.
            int offset = 2 * (i % 8) - 7;
            int x = center + 51 * offset, y = 183 + 102 * (i / 8) + offset * offset / 2;
            var subject = subjects.get(i);
            medallion(g, x, y, portrait.apply(subject), accent(subject.group));
        }
    }

    private static void medallion(Graphics2D g, int x, int y, BufferedImage portrait, Color rim) {
        g.setColor(new Color(0xce03101f, true));
        g.fillOval(x - 48, y - 48, 96, 96);
        if (portrait != null) {
            int side = portrait.getHeight(), left = (portrait.getWidth() - side) / 2;
            var clip = g.getClip();
            g.clip(new Ellipse2D.Double(x - 41, y - 41, 82, 82));
            g.drawImage(portrait, x - 41, y - 41, x + 41, y + 41, left, 0, left + side, side, null);
            g.setClip(clip);
        } else star(g, x, y, 13, rim);
        g.setColor(rim);
        g.drawOval(x - 41, y - 41, 82, 82);
        g.setPaint(new GradientPaint(x, y - 45, IVORY, x, y + 45, new Color(0xc49555)));
        g.drawOval(x - 45, y - 45, 90, 90);
        star(g, x, y + 45, 5, GOLD);
    }

    private static void star(Graphics2D g, int x, int y, int radius, Color color) {
        var path = new Path2D.Float();
        int near = radius / 3;
        path.moveTo(x, y - radius);
        path.lineTo(x + near, y - near);
        path.lineTo(x + radius, y);
        path.lineTo(x + near, y + near);
        path.lineTo(x, y + radius);
        path.lineTo(x - near, y + near);
        path.lineTo(x - radius, y);
        path.lineTo(x - near, y - near);
        path.closePath();
        g.setColor(color);
        g.fill(path);
    }

    private static void actions(StudioCanvas c, ResearchSession s, Color accent) {
        c.g.setColor(accent);
        c.g.fillRect(63, 609, 1314, 1);
        c.title(c.tr("ui.drawBanner.connectToExtractPaperTitles"), 88, 656, 26, IVORY);
        c.text(c.tr("ui.drawBanner.drawingCardsWillConsumeChatgpt"), 89, 691, 17, GOLD);
        if (s.drawing() || s.hasDrawResult()) {
            c.button("draw_view", s.hasDrawResult() ? c.tr("ui.drawBanner.viewResults") : c.tr("ui.drawBanner.checkTheProgress"), 1103, 635, 238, 63, true, true);
        } else if (s.progress.isEmpty()) {
            c.button("draw_1", c.tr("ui.drawBanner.draw1"), 424, 635, 168, 63, false, true);
            c.button("draw_10", c.tr("ui.drawBanner.draw10"), 610, 635, 168, 63, true, true);
            c.button("draw_30", c.tr("ui.drawBanner.draw30"), 796, 635, 168, 63, false, true);
            c.button("draw_100", c.tr("ui.drawBanner.draw100"), 982, 635, 168, 63, false, true);
            c.button("draw_custom", c.tr("ui.drawBanner.customDraw"), 1168, 635, 168, 63, false, true);
        } else c.lines(s.progress, 583, 669, 730, 19, 1, IVORY);
    }

    private static void arrow(StudioCanvas c, boolean left, Color accent) {
        int x = left ? 87 : 1353;
        String id = left ? "draw_pool_prev" : "draw_pool_next";
        c.area(id, x - 32, 513, 64, 76, false);
        var g = c.g;
        var stroke = g.getStroke();
        g.setColor(c.hovered(id) ? accent : new Color(0xda061526, true));
        g.fillOval(x - 26, 525, 52, 52);
        g.setColor(accent);
        g.drawOval(x - 26, 525, 52, 52);
        g.setStroke(new BasicStroke(3, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(c.hovered(id) ? SHADE : IVORY);
        int dx = left ? 5 : -5;
        g.drawPolyline(new int[]{x + dx, x - dx, x + dx}, new int[]{541, 551, 561}, 3);
        g.setStroke(stroke);
    }
}
