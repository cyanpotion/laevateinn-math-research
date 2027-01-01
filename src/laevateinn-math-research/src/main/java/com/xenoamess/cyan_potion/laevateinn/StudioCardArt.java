package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.TexturePaint;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Map;

/** 224 × 278 logical pixels. The atlas owns the artwork and badge, the card owns all copy. */
final class StudioCardArt {
    static final Color PENDING_INK = new Color(0x443F79);
    static final Color PENDING_PAPER = new Color(0xE8E5FF);
    private static final Font SERIF = family("Source Han Serif SC", "Noto Serif CJK SC", "SimSun", "Serif");
    private static final Font SANS = family("Microsoft YaHei", "Noto Sans CJK SC", "SansSerif");
    private static final Font BRUSH = family("KaiTi", "楷体", SERIF.getName());
    private static final int[] LIGHT = {0xffdb85, 0xd8edff, 0xf5b389, 0xbdc7d2, 0x8efbe2};
    private static final int[] HUE = {0x854809, 0x364c68, 0x953d23, 0x393d49, 0x066955};
    private static final int[] PRINT = {0x211e1a, 0x131e32, 0x28180f, 0xfaf4e7, 0x0b322d};

    private StudioCardArt() { }

    private static Font family(String... names) {
        for (String name : names) {
            Font f = new Font(name, Font.PLAIN, 16);
            if (!f.getFamily().equals(Font.DIALOG) && f.canDisplay('题')) return f;
        }
        return new Font(Font.DIALOG, Font.PLAIN, 16);
    }

    /** Vertical limits follow the printed rules, arches and ornaments in each tile. */
    private record Layout(Font font, int size, int top, int bottom, int color, int accent, int footerY) { }

    private static Layout layout(StudioCardSkin skin, int grade, boolean discard) {
        return switch (skin) {
            case CAMPUS -> new Layout(SERIF, 19, 153, 223, 0xfff9e6, LIGHT[grade], 254);
            // The star on the separate F tile sits higher than on the six-tile sheet.
            case ORBIT -> new Layout(SERIF, 19, discard ? 146 : 152, discard ? 214 : 223, 0xfaffff, LIGHT[grade], 254);
            case PAPER -> new Layout(SERIF, 19, 149, 224, 0x222f2b, HUE[grade], 256);
            case PRINT -> new Layout(SANS, 19, 152, 227, PRINT[grade], PRINT[grade], 254);
            case INK -> new Layout(BRUSH, 21, 148, 226, 0x212620, 0x212620, 250);
            case GLASS -> new Layout(SERIF, 19, 163, 236, 0xfff4d9, LIGHT[grade], 248);
            case FOLDED -> new Layout(BRUSH, 21, 151, 222, 0x2b2a26, HUE[grade], 248);
            case PLAN -> new Layout(SANS, 19, 156, 231, 0xf0f9ff, LIGHT[grade], 253);
            case CRYSTAL -> new Layout(SANS, 19, 153, 220, 0xf8f9ff, LIGHT[grade], 250);
            case CHALK -> new Layout(BRUSH, 22, 150, 227, 0xfffdea, LIGHT[grade], 242);
        };
    }

    static void back(StudioCanvas c, StudioCardSkin skin, int x, int y) {
        StudioSkinAtlas.draw(c.g, skin, "", x, y);
    }

    static void face(StudioCanvas c, StudioCardSkin skin, Card card, int x, int y) {
        face(c.g, skin, card, x, y, c.language);
    }

    static void face(Graphics2D parent, StudioCardSkin skin, Card card, int x, int y) {
        face(parent, skin, card, x, y, null);
    }

    private static void face(Graphics2D parent, StudioCardSkin skin, Card card, int x, int y, StudioLanguage language) {
        var g = (Graphics2D) parent.create(x, y, StudioSkinAtlas.WIDTH, StudioSkinAtlas.HEIGHT);
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            if (card.pendingReview()) {
                // The graded tiles carry printed letters. Keep the skin's ungraded artwork behind the notice.
                StudioSkinAtlas.draw(g, skin, "", 0, 0);
                pending(g, card.title(), copy(card));
                return;
            }
            String badge = card.badge();
            // The discard face has its own printed F and shares the D tile's text contrast.
            boolean discard = "F".equals(badge);
            String palette = discard ? "D" : badge;
            int grade = palette != null && palette.length() == 1 ? "ABCDX".indexOf(palette) : -1;
            StudioSkinAtlas.draw(g, skin, grade < 0 ? "" : badge, 0, 0);
            if (grade < 0) {
                frozen(g, card.title(), language);
                return;
            }
            var scheme = layout(skin, grade, discard);
            var portrait = StudioSubjectArt.portrait(card);
            if (portrait != null) portrait(g, skin, portrait, scheme.accent());
            var title = card.title().strip();
            var text = copy(card);
            if (language != null && (card.manual() || discard)) {
                text = new Copy(text.question(), text.reason(), language.caption(text.note()));
            }
            if (!discard && skin == StudioCardSkin.INK && !title.isEmpty()
                    && title.codePoints().allMatch(Character::isIdeographic)) {
                vertical(g, scheme, title, text);
            } else {
                horizontal(g, skin, scheme, title, text, discard);
            }
            footer(g, skin, scheme, text.note());
        } finally {
            g.dispose();
        }
    }

    // The badge is printed into each tile. Follow the dial, sun or panel inside that skin,
    // keeping the vertical title on INK and the central rating on GLASS entirely clear.
    private static void portrait(Graphics2D g, StudioCardSkin skin, BufferedImage image, int accent) {
        Shape frame = switch (skin) {
            case CAMPUS, PAPER, FOLDED -> new Ellipse2D.Float(54, 13, 132, 118);
            case ORBIT -> new Ellipse2D.Float(62, 23, 100, 100);
            case PRINT -> new Ellipse2D.Float(94, 19, 100, 100);
            case INK -> new Ellipse2D.Float(69, 45, 114, 94);
            case GLASS -> new Ellipse2D.Float(70, 11, 84, 84);
            case PLAN -> new RoundRectangle2D.Float(59, 18, 143, 114, 8, 8);
            case CRYSTAL -> new RoundRectangle2D.Float(54, 19, 132, 109, 46, 46);
            case CHALK -> new Ellipse2D.Float(49, 57, 126, 75);
        };
        var bounds = frame.getBounds();
        // The shared 2:1 crops place the eyes slightly to the right of centre.
        bounds.x += bounds.width / 2 - Math.round(1.11f * bounds.height);
        bounds.width = 2 * bounds.height;
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setPaint(new TexturePaint(image, bounds));
        g.fill(frame);
        g.setColor(new Color(0xB41D1A17, true));
        g.setStroke(new BasicStroke(4));
        g.draw(frame);
        g.setColor(new Color(accent));
        g.setStroke(new BasicStroke(1.5f));
        g.draw(frame);
    }

    record Copy(String question, String reason, String note) { }

    static Copy copy(Card card) {
        if (card.pendingReview()) return new Copy(card.question(), "", "待核");
        if ("F".equals(card.badge())) return new Copy(card.question(), "", "F 废牌");
        String grade = card.grade();
        if ("D".equals(grade)) {
            String reason = StudioCard.reviewReason(card).strip().lines().findFirst().orElse("");
            String revisit = card.condition().strip();
            String note = revisit.isEmpty() ? "再议条件待补" : (card.manual() ? "再议 " : "再议 · ") + revisit;
            return new Copy(card.question(), reason.isEmpty() ? "建议暂缓" : "暂缓 · " + reason,
                    card.manual() ? "复评 D · " + note : note);
        }
        if (card.manual()) {
            String state = switch (grade) {
                case "待评", "" -> "手录 · 待评";
                case "冻结" -> "手录 · 冻结";
                default -> "手录 · 复评 " + grade;
            };
            return new Copy(card.question(), "", state);
        }
        return new Copy(card.question(), "", card.field());
    }

    private static void horizontal(Graphics2D g, StudioCardSkin skin, Layout scheme, String title, Copy text,
                                   boolean discard) {
        boolean left = skin == StudioCardSkin.PRINT || skin == StudioCardSkin.PLAN;
        int margin = switch (skin) {
            case PRINT -> 16;
            case PLAN, CHALK -> 17;
            default -> 14;
        };
        int width = 224 - 2 * margin;
        if (skin == StudioCardSkin.INK && !discard) {
            // Mixed writing, especially equations, needs a horizontal line over the pale lower wash.
            g.setPaint(new GradientPaint(0, 116, new Color(249, 243, 222, 0), 0, 149, new Color(249, 243, 222, 226)));
            g.fillRect(0, 116, 224, 110);
        }
        int size = scheme.size();
        var font = scheme.font().deriveFont(Font.BOLD, (float) size);
        var rows = StudioReveal.wrap(title, g.getFontMetrics(font), width, 1);
        boolean longer = rows.truncated();
        if (longer) {
            for (size = 16; size >= 14; size--) {
                font = scheme.font().deriveFont(Font.BOLD, (float) size);
                rows = StudioReveal.wrap(title, g.getFontMetrics(font), width, 2);
                if ((!rows.truncated() && !rows.splitWord()) || size == 14) break;
            }
            rows = balance(title, g.getFontMetrics(font), width, rows);
        }
        int step = Math.round(size * 1.26f);
        boolean titleOnly = discard && text.question().isBlank();
        int y = titleOnly ? (scheme.top() + scheme.bottom() - rows.lines().size() * step) / 2 : scheme.top();
        g.setColor(new Color(scheme.color()));
        for (String row : rows.lines()) {
            line(g, font, row, margin, y + step / 2, width, step - 1, left);
            y += step;
        }
        if (titleOnly) return;
        int body = longer ? 13 : 14;
        int start = y + (longer ? 4 : 9);
        detail(g, scheme, text, margin, width, left, start, y, body, skin != StudioCardSkin.PRINT);
    }

    private static void vertical(Graphics2D g, Layout scheme, String title, Copy text) {
        boolean deferred = !text.reason().isBlank();
        int count = title.codePointCount(0, title.length());
        int size = count <= 7 ? 21 : count <= 20 ? 16 : count <= 24 ? 14 : 13;
        int step = size == 21 ? 24 : size == 16 ? 17 : size;
        int capacity = (deferred ? 170 : 184) / step;
        var font = BRUSH.deriveFont(Font.BOLD, (float) size);
        int columns = count <= capacity ? 1 : 2;
        int height = Math.min(capacity, Math.ceilDiv(count, columns));
        for (int i = 0, offset = 0; i < count && i < height * columns; i++) {
            int end = title.offsetByCodePoints(offset, 1);
            String glyph = i == height * columns - 1 && end < title.length() ? "︙" : title.substring(offset, end);
            int cx = size == 21 ? 34 : 26 + (columns - 1 - i / height) * (size + 5);
            int cy = 18 + i % height * step + size / 2;
            g.setColor(new Color(255, 251, 233, 172));
            line(g, font, glyph, cx - 10, cy + 1, 21, size, false);
            g.setColor(new Color(scheme.color()));
            line(g, font, glyph, cx - 11, cy, 22, size, false);
            offset = end;
        }
        int bottom = 18 + height * step;
        detail(g, scheme, text, 18, 188, true, deferred ? 190 : 202, bottom, size == 21 ? 14 : 13, true);
    }

    /** Reflow the two printed lines together, keeping words intact and avoiding a lone final glyph. */
    static StudioReveal.Rows balance(String text, FontMetrics metrics, int width, StudioReveal.Rows rows) {
        if (rows.lines().size() != 2 || rows.truncated()) return rows;
        int first = metrics.stringWidth(rows.lines().getFirst());
        int last = metrics.stringWidth(rows.lines().getLast());
        if (first - last <= metrics.getFont().getSize()) return rows;
        int half = Math.ceilDiv(first + last, 2) + metrics.getFont().getSize() / 2;
        var result = StudioReveal.wrap(text, metrics, Math.min(half, width), 2);
        if (result.truncated() || result.splitWord() && !rows.splitWord()) return rows;
        return result;
    }

    private static void detail(Graphics2D g, Layout scheme, Copy text, int x, int width, boolean left,
                               int preferredTop, int titleBottom, int size, boolean muted) {
        boolean deferred = !text.reason().isBlank();
        Font font = SANS.deriveFont((float) size);
        var metrics = g.getFontMetrics(font);
        var question = StudioReveal.wrap(text.question(), metrics, width, deferred ? 1 : 2);
        var rows = new ArrayList<>(balance(text.question(), metrics, width, question).lines());
        if (deferred) rows.addAll(StudioReveal.wrap(text.reason(), metrics, width, 1).lines());
        if (rows.isEmpty()) return;
        int room = scheme.bottom() - titleBottom;
        int step = Math.min(Math.round(size * 1.5f), room / rows.size());
        int top = Math.min(preferredTop, scheme.bottom() - rows.size() * step);
        g.setColor(new Color(scheme.color() | (muted ? 0xdc000000 : 0xff000000), true));
        for (String row : rows) {
            line(g, font, row, x, top + step / 2, width, step - 1, left);
            top += step;
        }
    }

    private static void footer(Graphics2D g, StudioCardSkin skin, Layout scheme, String note) {
        int x = switch (skin) {
            case INK -> 50;
            case PRINT -> 16;
            case PLAN -> 17;
            case FOLDED -> 38;
            default -> 25;
        };
        int width = switch (skin) {
            case INK -> 156;
            case PRINT -> 161;
            case PLAN -> 136;
            default -> 224 - 2 * x;
        };
        boolean left = skin == StudioCardSkin.PRINT || skin == StudioCardSkin.PLAN || skin == StudioCardSkin.INK;
        int size = skin == StudioCardSkin.PRINT || skin == StudioCardSkin.GLASS ? 13 : 14;
        int weight = skin == StudioCardSkin.PRINT ? Font.PLAIN : Font.BOLD;
        Font font = (skin == StudioCardSkin.PRINT ? SANS : SERIF).deriveFont(weight, (float) size);
        float spacing = skin == StudioCardSkin.PRINT || skin == StudioCardSkin.PLAN ? 1 : 3;
        var spaced = font.deriveFont(Map.of(TextAttribute.TRACKING, spacing / size));
        if (g.getFontMetrics(spaced).stringWidth(note) <= width) font = spaced;
        g.setColor(new Color(scheme.accent()));
        for (String row : StudioReveal.wrap(note, g.getFontMetrics(font), width, 1).lines()) {
            line(g, font, row, x, scheme.footerY(), width, size + 2, left);
        }
    }

    private static void pending(Graphics2D g, String title, Copy text) {
        g.setPaint(new GradientPaint(0, 77, PENDING_INK, 0, 207, new Color(0x201F3E)));
        g.fillRoundRect(14, 77, 196, 130, 16, 16);
        g.setColor(PENDING_PAPER);
        g.drawRoundRect(17, 80, 190, 124, 12, 12);
        g.fillRoundRect(78, 90, 68, 26, 22, 22);
        g.setColor(PENDING_INK);
        line(g, SANS.deriveFont(Font.BOLD, 16f), text.note(), 78, 103, 68, 20, false);
        var font = SERIF.deriveFont(Font.BOLD, 16f);
        var metrics = g.getFontMetrics(font);
        var rows = balance(title, metrics, 170, StudioReveal.wrap(title, metrics, 170, 2)).lines();
        int center = rows.size() == 1 ? 145 : 135;
        g.setColor(new Color(0xFFF9E6));
        for (var row : rows) {
            line(g, font, row, 27, center, 170, 20, false);
            center += 21;
        }
        var body = SANS.deriveFont(13f);
        g.setColor(PENDING_PAPER);
        for (var row : StudioReveal.wrap(text.question(), g.getFontMetrics(body), 170, 1).lines()) {
            line(g, body, row, 27, 183, 170, 17, false);
        }
    }

    private static void frozen(Graphics2D g, String title, StudioLanguage language) {
        g.setColor(new Color(11, 34, 35, 241));
        g.fillRoundRect(14, 89, 196, 100, 14, 14);
        g.setColor(new Color(0xffdb91));
        g.drawRoundRect(15, 90, 194, 98, 14, 14);
        line(g, SANS.deriveFont(Font.BOLD, 16f), language == null ? "冻结 · 待复评" : language.texts().get("card.frozen"), 22, 114, 180, 21, false);
        var font = SERIF.deriveFont(Font.BOLD, 15f);
        var lines = StudioReveal.wrap(title, g.getFontMetrics(font), 170, 2).lines();
        int center = lines.size() == 1 ? 151 : 141;
        g.setColor(new Color(0xfff9e6));
        for (String row : lines) {
            line(g, font, row, 27, center, 170, 19, false);
            center += 21;
        }
    }

    // Center ink optically. A substituted math glyph can exceed the nominal width or line height.
    private static void line(Graphics2D g, Font font, String text, int x, int centerY, int width, int height, boolean left) {
        if (text.isBlank()) return;
        var layout = new TextLayout(StudioCard.styled(font, text).getIterator(), g.getFontRenderContext());
        var bounds = layout.getBounds();
        if (bounds.isEmpty()) return;
        double scale = Math.min(1, Math.min(width / bounds.getWidth(), height / bounds.getHeight()));
        var transform = g.getTransform();
        g.translate(left ? x : x + width * .5, centerY);
        g.scale(scale, scale);
        layout.draw(g, (float) -(left ? bounds.getX() : bounds.getCenterX()), (float) -bounds.getCenterY());
        g.setTransform(transform);
    }
}
