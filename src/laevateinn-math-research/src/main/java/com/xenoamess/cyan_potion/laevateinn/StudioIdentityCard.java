package com.xenoamess.cyan_potion.laevateinn;

import java.awt.*;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.text.AttributedString;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/** The preview and exported PNG share a layout. Only an opted-in QR includes the full form. */
final class StudioIdentityCard {
    private static final int W = 1600, H = 1000, LEFT = 605, WIDTH = 888;
    private static final int QR_X = 64, QR_Y = 482;
    private static final Color INK = new Color(0x0A3833), GREEN = new Color(0x28514C);
    private static final Color BRONZE = new Color(0x87581D), GOLD = new Color(0xC59A50);
    private static final Font TITLE = new Font("SimSun", Font.BOLD, 116);
    private static final Font ROMAN = new Font("Georgia", Font.ITALIC, 58);
    private static final Font SANS = new Font("Microsoft YaHei", Font.PLAIN, 43);
    private static final Font CONTACT = new Font(Font.SANS_SERIF, Font.PLAIN, 43);
    private static final BufferedImage PAPER = paper(false);

    private static final class QrPaper {
        private static final BufferedImage IMAGE = paper(true);
    }

    private StudioIdentityCard() {}

    static BufferedImage render(Map<String, String> fields, boolean showEmail) {
        return render(fields, showEmail, false);
    }

    static BufferedImage render(Map<String, String> fields, boolean showEmail, boolean includeQr) {
        // The email switch controls the printed line only. Encode the unabridged form before layout.
        var qr = includeQr ? StudioIdentityQr.render(fields) : null;
        String name = value(fields, "原文姓名");
        String orcid = value(fields, "ORCID").replaceFirst("(?i)^https://orcid\\.org/", "");
        var card = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        card.getRaster().setDataElements(0, 0, (includeQr ? QrPaper.IMAGE : PAPER).getRaster());
        var g = graphics(card);
        try {
            if (includeQr) {
                g.setPaint(foil());
                g.setStroke(new BasicStroke(3));
                g.drawRect(QR_X - 7, QR_Y - 7, qr.getWidth() + 14, qr.getHeight() + 14);
                // Keep the complete quiet zone and the encoder's integer module pitch.
                g.drawImage(qr, QR_X, QR_Y, null);
            }
            var author = List.of(
                    new Field(value(fields, "职务"), SANS.deriveFont(Font.BOLD, 41f), BRONZE, 2),
                    new Field(name.isEmpty() ? "研究员" : name, TITLE, INK, 2),
                    new Field(value(fields, "英文署名"), ROMAN, GREEN, 2));
            var affiliation = List.of(
                    new Field(value(fields, "机构"), SANS.deriveFont(Font.BOLD, 52f), INK, 2),
                    new Field(value(fields, "院系"), SANS, GREEN, 2));
            var contact = List.of(
                    new Field(orcid, CONTACT, INK, 1),
                    new Field(showEmail ? value(fields, "邮箱") : "", CONTACT, INK, 8));
            for (int scale = 100; ; scale -= 5) {
                var byline = lines(g, author, WIDTH, scale);
                var school = lines(g, affiliation, WIDTH, scale);
                var detail = lines(g, contact, WIDTH - 155, scale);
                int sections = (school.isEmpty() ? 0 : 1) + (detail.isEmpty() ? 0 : 1);
                int height = height(byline) + height(school) + height(detail);
                int gap = sections == 0 ? 0 : Math.min(100, (808 - height) / sections);
                if (scale > 35 && (height > 808 || sections != 0 && gap < 50)) continue;
                int y = (H - height - sections * gap) / 2;
                y = draw(g, byline, LEFT, y);
                if (!school.isEmpty()) {
                    divider(g, y + gap / 2);
                    y = draw(g, school, LEFT, y + gap);
                }
                if (!detail.isEmpty()) {
                    divider(g, y + gap / 2);
                    y += gap;
                    int mailY = y;
                    if (!orcid.isEmpty()) {
                        var id = detail.getFirst();
                        g.setColor(BRONZE);
                        g.setFont(CONTACT.deriveFont(Font.BOLD, Math.min(34f, id.height * .65f)));
                        g.drawString("ORCID", LEFT, y + id.baseline);
                        mailY += id.height;
                    }
                    if (!contact.getLast().text.isEmpty()) {
                        envelope(g, LEFT + 29, mailY + (detail.getLast().height - 34) / 2);
                    }
                    draw(g, detail, LEFT + 155, y);
                }
                break;
            }
        } finally {
            g.dispose();
        }
        return card;
    }

    private static String value(Map<String, String> fields, String key) {
        String text = fields.get(key);
        if (text == null || text.codePoints().allMatch(c -> Character.isWhitespace(c)
                || Character.isSpaceChar(c) || c == 0x200c || c == 0x200d)) return "";
        return text.strip();
    }

    private record Field(String text, Font font, Color color, int rows) {}
    private record Line(TextLayout text, Color color, int baseline, int height) {}

    private static int height(List<Line> lines) {
        return lines.stream().mapToInt(Line::height).sum();
    }

    private static int draw(Graphics2D g, List<Line> lines, int x, int y) {
        for (var line : lines) {
            g.setColor(line.color);
            line.text.draw(g, x, y + line.baseline);
            y += line.height;
        }
        return y;
    }

    // Reduce a short byline just enough to keep it on one line. Long fields can wrap
    // before shrinking the entire composition. Never split a grapheme to fit an ellipsis.
    private static List<Line> lines(Graphics2D g, List<Field> fields, int width, int scale) {
        var result = new ArrayList<Line>();
        for (var field : fields) {
            String text = field.text;
            if (text.isEmpty()) continue;
            Font font = field.font;
            if (font.canDisplayUpTo(text) >= 0) {
                font = new Font(Font.DIALOG, font.getStyle(), font.getSize());
            }
            int size = font.getSize() * scale / 100;
            int minimum = Math.min(size, Math.max(30, size * 2 / 3));
            var context = g.getFontRenderContext();
            float advance = new TextLayout(text, font.deriveFont((float) size), context).getAdvance();
            size = Math.clamp((int) (size * width / advance), minimum, size);
            for (;;) {
                var face = font.deriveFont((float) size);
                var styled = new AttributedString(text);
                styled.addAttribute(TextAttribute.FONT, face);
                var measure = new LineBreakMeasurer(styled.getIterator(), context);
                int first = result.size();
                for (int row = 0; row < field.rows && measure.getPosition() < text.length(); row++) {
                    int start = measure.getPosition();
                    var layout = measure.nextLayout(width);
                    if (row == field.rows - 1 && measure.getPosition() < text.length() && size == minimum) {
                        int end = Math.max(start, measure.getPosition() - 1);
                        var boundaries = BreakIterator.getCharacterInstance(Locale.ROOT);
                        boundaries.setText(text);
                        while (end > start && !boundaries.isBoundary(end)) end--;
                        do {
                            layout = new TextLayout(text.substring(start, end).stripTrailing() + "…", face, context);
                            if (layout.getAdvance() <= width) break;
                            end = boundaries.preceding(end);
                        } while (end >= start);
                    }
                    int padding = Math.min(7, size / 8);
                    int baseline = (int) Math.ceil(layout.getAscent()) + padding;
                    result.add(new Line(layout, field.color, baseline, baseline + (int) Math.ceil(layout.getDescent()) + padding));
                }
                if (measure.getPosition() == text.length() || size == minimum) break;
                result.subList(first, result.size()).clear();
                size = Math.max(minimum, size - 3);
            }
        }
        return result;
    }

    private static void divider(Graphics2D g, int y) {
        g.setPaint(new GradientPaint(LEFT, y, GOLD, LEFT + WIDTH, y, new Color(0x30A58141, true)));
        g.setStroke(new BasicStroke(2));
        g.drawLine(LEFT + 34, y, LEFT + WIDTH, y);
        star(g, LEFT + 10, y, 13, 4);
    }

    private static void envelope(Graphics2D g, int x, int y) {
        g.setColor(BRONZE);
        g.setStroke(new BasicStroke(3.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.drawRoundRect(x, y, 56, 35, 7, 7);
        g.drawPolyline(new int[]{x + 2, x + 28, x + 54}, new int[]{y + 3, y + 22, y + 3}, 3);
    }

    private static Graphics2D graphics(BufferedImage image) {
        var g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return g;
    }

    private static BufferedImage paper(boolean includeQr) {
        var image = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        var g = graphics(image);
        try {
            g.setPaint(new GradientPaint(490, 0, new Color(0xFFFDF1), W, H, new Color(0xF4E6C8)));
            g.fillRect(0, 0, W, H);
            g.setColor(new Color(0x198C6D37, true));
            var ornament = (Graphics2D) g.create();
            try {
                ornament.translate(1500, 959);
                for (int i = 0; i < 48; i++) {
                    ornament.rotate(Math.PI / 24);
                    ornament.draw(new Ellipse2D.Double(-260, -81, 520, 162));
                }
            } finally {
                ornament.dispose();
            }
            var panel = new Path2D.Double();
            panel.moveTo(0, 0);
            panel.lineTo(0, H);
            panel.lineTo(473, H);
            panel.quadTo(587, H / 2., 473, 0);
            panel.closePath();
            g.setPaint(new RadialGradientPaint(245, 416, 590, new float[]{0, .6f, 1},
                    new Color[]{new Color(0x145046), new Color(0x083832), new Color(0x052825)}));
            g.fill(panel);
            g.setPaint(foil());
            g.setStroke(new BasicStroke(7));
            g.draw(panel);
            g.setStroke(new BasicStroke(1.5f));
            g.draw(new QuadCurve2D.Double(460, H, 574, H / 2., 460, 0));
            g.draw(new QuadCurve2D.Double(484, H, 598, H / 2., 484, 0));
            g.setClip(panel);
            sky(g, includeQr);
            emblem(g, includeQr);
            g.setClip(null);
            g.setPaint(foil());
            g.setStroke(new BasicStroke(3));
            g.drawRect(27, 27, W - 54, H - 54);
            g.setStroke(new BasicStroke(1));
            g.drawRect(37, 37, W - 74, H - 74);
            for (int i = 0; i < 4; i++) {
                var corner = (Graphics2D) g.create();
                try {
                    corner.translate((i & 1) == 0 ? 37 : W - 37, i < 2 ? 37 : H - 37);
                    corner.scale((i & 1) == 0 ? 1 : -1, i < 2 ? 1 : -1);
                    corner.setStroke(new BasicStroke(2));
                    corner.drawArc(-64, -64, 128, 128, 270, 90);
                    corner.drawLine(0, 0, 66, 66);
                    star(corner, 55, 55, 15, 4);
                } finally {
                    corner.dispose();
                }
            }
        } finally {
            g.dispose();
        }
        // Deterministic grain belongs to the paper, never to the QR modules.
        var noise = new Random(731);
        var pixels = ((java.awt.image.DataBufferInt) image.getRaster().getDataBuffer()).getData();
        for (int i = 0; i < pixels.length; i++) {
            int grain = noise.nextInt(7) - 3;
            pixels[i] += Math.min(grain, 255 - (pixels[i] >>> 16 & 255)) * 0x010101;
        }
        return image;
    }

    private static Paint foil() {
        return new LinearGradientPaint(0, 0, 465, 960, new float[]{0, .28f, .49f, .63f, 1},
                new Color[]{new Color(0xBE8C40), new Color(0xFFE9A3), new Color(0xCE994D),
                        new Color(0xFFF4C1), new Color(0xB78743)});
    }

    private static void sky(Graphics2D g, boolean includeQr) {
        g.setColor(new Color(0x54E1BE73, true));
        g.setStroke(new BasicStroke(1.4f));
        for (int i = 0; i < 4; i++) {
            g.draw(new Ellipse2D.Double(-560 + i * 38, -280, 1280, 550 + i * 11));
            g.draw(new Ellipse2D.Double(-175 - i * 15, 824 + i * 16, 832, 391));
        }
        var random = new Random(137);
        for (int i = 0; i < 370; i++) {
            int x = random.nextInt(530), y = random.nextInt(H);
            if (Math.hypot(x - 264, y - 410) < 194 || y > 664 && y < 804) continue;
            int r = 1 + random.nextInt(3);
            g.setColor(new Color(240, 210, 146, 62 + random.nextInt(164)));
            g.fillOval(x, y, r, r);
        }
        g.setPaint(foil());
        int[][] constellations = includeQr
                ? new int[][]{{126, 929, 198, 916, 264, 936, 339, 914, 401, 932}}
                : new int[][]{{94, 173, 180, 122, 297, 157, 374, 91, 451, 191},
                        {113, 885, 215, 854, 295, 904, 359, 861, 425, 890}};
        for (int[] constellation : constellations) {
            for (int i = 0; i < constellation.length; i += 2) {
                int x = constellation[i], y = constellation[i + 1];
                if (i > 0) {
                    g.setColor(new Color(0x76E3C789, true));
                    g.drawLine(constellation[i - 2], constellation[i - 1], x, y);
                }
                g.setPaint(foil());
                star(g, x, y, i == 2 ? 12 : 8, 4);
            }
        }
    }

    private static void emblem(Graphics2D parent, boolean includeQr) {
        var g = (Graphics2D) parent.create();
        try {
            g.translate(266, includeQr ? 213 : 418);
            if (includeQr) {
                g.scale(.64, .64);
                // Screen the sweeping star trails behind the smaller seal.
                g.setColor(new Color(0x0B4039));
                g.fillOval(-198, -198, 396, 396);
            }
            g.setPaint(new GradientPaint(-140, -174, new Color(0xF7D080), 128, 132, new Color(0xFFF0B0), true));
            for (int r : new int[]{171, 180, 198}) {
                g.setStroke(new BasicStroke(r == 180 ? 4 : 1.5f));
                g.drawOval(-r, -r, 2 * r, 2 * r);
            }
            g.setStroke(new BasicStroke(2));
            for (int i = 0; i < 120; i++) {
                g.drawLine(0, -198, 0, i % 5 == 0 ? -181 : -190);
                g.rotate(Math.PI / 60);
            }
            for (int i = 0; i < 8; i++) {
                star(g, 0, -208, i % 2 == 0 ? 20 : 11, 4);
                g.rotate(Math.PI / 4);
            }
            g.setStroke(new BasicStroke(3));
            for (int i = 0; i < 3; i++) {
                g.rotate(Math.PI / 3, 0, -42);
                g.drawOval(-95, -78, 190, 72);
                g.fillOval(-101, -48, 12, 12);
            }
            g.rotate(Math.PI, 0, -42);
            star(g, 0, -42, 66, 8);
            for (int i = 0; i < 2; i++) {
                g.scale(-1, 1);
                var page = new Path2D.Double();
                page.moveTo(4, 58);
                page.quadTo(50, 23, 103, 26);
                page.lineTo(103, 80);
                page.quadTo(45, 80, 4, 108);
                page.closePath();
                g.fill(page);
                g.setStroke(new BasicStroke(5, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                var edge = new Path2D.Double();
                edge.moveTo(119, 39);
                edge.lineTo(119, 95);
                edge.quadTo(45, 95, 0, 122);
                g.draw(edge);
                var gold = g.getPaint();
                g.setColor(new Color(0x827A5315, true));
                g.setStroke(new BasicStroke(2));
                for (int y : new int[]{46, 56, 66}) {
                    g.draw(new QuadCurve2D.Double(17, y + 21, 54, y + 3, 88, y));
                }
                g.setPaint(gold);
            }
        } finally {
            g.dispose();
        }
        parent.setPaint(foil());
        parent.setFont(TITLE.deriveFont(includeQr ? 43f : 50f));
        centered(parent, "数 学 研 究", includeQr ? 410 : 730);
        parent.setFont(new Font(Font.SERIF, Font.PLAIN, includeQr ? 22 : 25)
                .deriveFont(Map.of(TextAttribute.TRACKING, .19f)));
        centered(parent, "MATHEMATICS", includeQr ? 449 : 781);
    }

    private static void centered(Graphics2D g, String text, int baseline) {
        g.drawString(text, 266 - g.getFontMetrics().stringWidth(text) / 2, baseline);
    }

    private static void star(Graphics2D g, int x, int y, int radius, int points) {
        var path = new Path2D.Double();
        for (int i = 0; i < points * 2; i++) {
            double angle = i * Math.PI / points;
            double r = i % 2 == 0 ? radius : radius * .26;
            double px = x + Math.cos(angle) * r, py = y + Math.sin(angle) * r;
            if (i == 0) path.moveTo(px, py);
            else path.lineTo(px, py);
        }
        path.closePath();
        g.fill(path);
    }
}
