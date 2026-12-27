package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioRoomOptions.Season;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.ConvolveOp;
import java.awt.image.Kernel;
import java.time.LocalTime;
import java.util.SplittableRandom;

/** The exterior behind the existing window leads. All coordinates refer to the 1440 x 900 room. */
final class StudioSeasons {
    private static final int LEFT = 1148, WIDTH = 1440 - LEFT, HEIGHT = 527;
    private static final int DIAL_X = 1410, DIAL_Y = 218;
    private static final Shape GLASS = panes();
    private static final Color SUN = new Color(255, 247, 212, 178);
    private static final Color SNOW = new Color(246, 251, 255, 208);
    private static final Color HAND = new Color(91, 76, 63, 182);
    private static final RadialGradientPaint LAMP = new RadialGradientPaint(1422, 390, 21,
            new float[]{0, .4f, 1}, new Color[]{new Color(255, 249, 188, 220),
            new Color(255, 195, 90, 98), new Color(255, 148, 62, 0)});
    private static final BasicStroke HOUR = new BasicStroke(1.65f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    private static final BasicStroke MINUTE = new BasicStroke(1.05f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    private static Season cached;
    private static BufferedImage landscape;

    private StudioSeasons() {}

    /** A tour starts with the next season and ends at the configured view, without changing the clock. */
    static final class Tour {
        private static final java.util.List<Season> YEAR =
                java.util.List.of(Season.SPRING, Season.SUMMER, Season.AUTUMN, Season.WINTER);
        private Season start;
        private int offset;

        Season view(Season current) {
            return touring(current) ? YEAR.get((YEAR.indexOf(start) + offset) % YEAR.size()) : current;
        }

        boolean touring(Season current) {
            if (start != null && current != start) reset();
            return offset != 0;
        }

        void reset() {
            offset = 0;
            start = null;
        }

        String advance(Season current) {
            if (!YEAR.contains(current)) {
                reset();
                return "";
            }
            if (start != current) {
                start = current;
                offset = 0;
            }
            if (++offset == YEAR.size()) {
                reset();
                return "绕了一圈，又回到今天了。你看，钟才走了这么一点。";
            }
            return switch (view(current)) {
                case SPRING -> "春天。花瓣落进窗台的水洼，一圈一圈的波纹碰到了一起。";
                case SUMMER -> "夏天。树影把窗格分成了许多小块，我数到一半，风就来了。";
                case AUTUMN -> "秋天。那片银杏叶，刚好够夹在我们还没读完的那一页。";
                case WINTER -> "冬天。新雪把小路都藏起来了，只有脚印还记得路。";
                default -> throw new IllegalStateException();
            };
        }
    }

    /** Eight quiet steps per second, repeated on a common two-minute cycle. Negative ticks disable motion. */
    static long tick(long nanos) {
        return Math.floorMod(Math.floorDiv(nanos, 125_000_000L), 960);
    }

    /** The caller resolves hemisphere and date with StudioRoomOptions.seasonFor. */
    static void paint(Graphics2D parent, Season season, LocalTime now, long tick) {
        if (season == Season.OFF) return;
        var g = (Graphics2D) parent.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.clip(GLASS);
            g.drawImage(exterior(season), LEFT, 0, null);
            g.setColor(HAND);
            hand(g, (now.getHour() % 12 + now.getMinute() / 60.0) / 12, 7, HOUR);
            hand(g, now.getMinute() / 60.0, 11, MINUTE);
            g.fillOval(DIAL_X - 1, DIAL_Y - 1, 3, 3);
            if (now.getHour() >= 17 || now.getHour() < 6) {
                g.setPaint(LAMP);
                g.fillOval(1401, 369, 42, 42);
            }
            if (season == Season.SUMMER) umbrella(g, tick);
            if (tick >= 0) breeze(g, season, tick);
        } finally {
            g.dispose();
        }
    }

    private static void hand(Graphics2D g, double turns, int length, BasicStroke stroke) {
        double angle = turns * Math.PI * 2;
        g.setStroke(stroke);
        g.drawLine(DIAL_X, DIAL_Y, DIAL_X + (int) Math.round(length * Math.sin(angle)),
                DIAL_Y - (int) Math.round(length * Math.cos(angle)));
    }

    // Trace the sloping mullions and the outer envelope of the hair across all three expressions.
    private static Area panes() {
        var a = new Area();
        add(a, 1153, 92, 1155, 64, 1160, 42, 1168, 16, 1175, 0, 1223, 0, 1216, 35, 1211, 71);
        add(a, 1155, 108, 1211, 84, 1211, 179, 1195, 181, 1182, 163, 1155, 139);
        add(a, 1197, 193, 1211, 191, 1211, 227, 1206, 219, 1195, 207);
        add(a, 1205, 251, 1211, 240, 1211, 272, 1205, 274);
        add(a, 1238, 61, 1245, 19, 1252, 0, 1312, 0, 1300, 28, 1298, 42);
        add(a, 1239, 75, 1298, 55, 1299, 158, 1238, 174);
        add(a, 1241, 185, 1300, 170, 1301, 286, 1249, 294, 1244, 276, 1241, 261);
        add(a, 1247, 304, 1301, 296, 1302, 373, 1286, 350, 1245, 318);
        add(a, 1310, 34, 1324, 0, 1365, 0, 1365, 15);
        add(a, 1310, 47, 1365, 22, 1367, 140, 1310, 156);
        add(a, 1311, 167, 1367, 152, 1368, 276, 1312, 285);
        add(a, 1313, 295, 1369, 286, 1370, 438, 1317, 439);
        add(a, 1337, 451, 1371, 450, 1371, 521, 1366, 521, 1357, 487);
        add(a, 1376, 11, 1376, 0, 1408, 0);
        add(a, 1378, 23, 1440, 2, 1440, 123, 1378, 140);
        add(a, 1380, 151, 1440, 134, 1440, 268, 1381, 276);
        add(a, 1382, 285, 1440, 276, 1440, 435, 1383, 437);
        add(a, 1384, 449, 1440, 446, 1440, 520, 1384, 520);
        for (int y : new int[]{28, 88}) a.subtract(new Area(new RoundRectangle2D.Double(1256, y, 144, 46, 14, 14)));
        return a;
    }

    private static void add(Area a, int... points) {
        var path = new Path2D.Float();
        path.moveTo(points[0], points[1]);
        for (int i = 2; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
        path.closePath();
        a.add(new Area(path));
    }

    // Only the small exterior layer is rasterized. Keep the distant stonework just out of focus.
    private static synchronized BufferedImage exterior(Season season) {
        if (season == cached) return landscape;
        var layer = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB_PRE);
        var g = layer.createGraphics();
        try {
            g.translate(-LEFT, 0);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            Color sky = switch (season) {
                case SPRING -> new Color(204, 231, 203, 140);
                case SUMMER -> new Color(110, 171, 156, 144);
                case AUTUMN -> new Color(255, 199, 116, 41);
                case WINTER -> new Color(201, 226, 248, 214);
                default -> throw new IllegalArgumentException("请先按本机日期确定季节。");
            };
            g.setColor(sky);
            g.fillRect(LEFT, 0, WIDTH, 192);
            g.setPaint(new GradientPaint(0, 192, sky, 0, 393,
                    new Color(sky.getRed(), sky.getGreen(), sky.getBlue(), sky.getAlpha() / 3)));
            g.fillRect(LEFT, 192, WIDTH, HEIGHT - 192);
            tower(g, season == Season.WINTER);
            river(g, season);
            branches(g, season);
            // A warm reflection across the upper glass ties the new exterior to the existing window light.
            g.setPaint(new GradientPaint(1230, 152, new Color(255, 249, 221, 68), 1400, 355,
                    new Color(255, 248, 210, 0)));
            g.fillRect(LEFT, 0, WIDTH, HEIGHT);
            g.setColor(new Color(255, 255, 246, 20));
            for (int x : new int[]{1334, 1346, 1471}) {
                int size = x == 1334 ? 5 : 24;
                g.fillPolygon(new int[]{x, x + size, x - 220 + size, x - 220}, new int[]{0, 0, 421, 421}, 4);
            }
        } finally {
            g.dispose();
        }
        float[] soft = {.045f, .12f, .045f, .12f, .34f, .12f, .045f, .12f, .045f};
        landscape = new ConvolveOp(new Kernel(3, 3, soft), ConvolveOp.EDGE_NO_OP, null).filter(layer, null);
        cached = season;
        return landscape;
    }

    private static void tower(Graphics2D g, boolean winter) {
        g.setComposite(AlphaComposite.SrcOver.derive(.77f));
        var stone = new Color(0xc9b29d);
        var slate = new Color(0x80777b);
        var shadow = new Color(0x93827b);
        g.setPaint(new GradientPaint(1384, 0, shadow, 1434, 0, new Color(0xffebc6)));
        g.fillRect(1385, 191, 52, 82);
        g.setColor(stone);
        g.fillRect(1389, 191, 42, 82);
        g.setPaint(new GradientPaint(0, 273, new Color(211, 185, 167, 171), 0, 330, new Color(211, 185, 167, 0)));
        g.fillRect(1385, 273, 52, 57);
        g.setColor(new Color(0xead2b7));
        for (int i = 0; i < 10; i++) g.drawLine(1388, 205 + i * 7, 1436, 202 + i * 7);
        g.setColor(slate);
        g.fillPolygon(new int[]{1380, 1397, 1410, 1421, 1441}, new int[]{194, 170, 143, 171, 194}, 5);
        g.fillRect(1409, 133, 2, 18);
        g.fillOval(1407, 136, 6, 6);
        g.setColor(new Color(0xaa9a91));
        g.fillPolygon(new int[]{1409, 1410, 1421, 1441}, new int[]{192, 143, 171, 194}, 4);
        g.setColor(new Color(246, 221, 193, 114));
        for (int y = 162; y <= 188; y += 5) {
            int edge = y < 170 ? 7 : 11 + (y - 170) * 4 / 5;
            g.drawLine(1410 - edge, y, 1410 + edge, y - 1);
        }
        g.setColor(winter ? SNOW : SUN);
        g.drawPolyline(new int[]{1410, 1421, 1441}, new int[]{143, 170, 193}, 3);
        g.drawLine(1410, 154, 1417, 189);
        if (winter) g.drawPolyline(new int[]{1382, 1397, 1409}, new int[]{193, 169, 143}, 3);
        for (int x : new int[]{1386, 1430}) {
            g.setColor(shadow);
            g.fillRect(x, 191, 6, 82);
            g.setColor(new Color(0xf9e2bc));
            g.fillRect(x + 2, 191, 3, 82);
        }
        for (int x = 1397; x <= 1417; x += 10) {
            g.setColor(slate);
            g.fillRoundRect(x, 248, 7, 31, 7, 8);
            g.setColor(new Color(0xdbc4a6));
            g.drawLine(x + 4, 251, x + 4, 275);
        }
        for (int y : new int[]{191, 239}) {
            g.setColor(shadow);
            g.fillRect(1382, y, 57, 5);
            g.setColor(winter ? SNOW : SUN);
            g.fillRect(1382, y - 1, 57, 3);
            for (int x = 1384; x < 1438; x += 6) g.fillRect(x, y + 2, 2, 3);
        }
        g.setColor(shadow);
        g.fillOval(1391, 199, 38, 38);
        g.setColor(new Color(0xffefca));
        g.fillOval(1393, 201, 34, 34);
        g.setColor(slate);
        g.drawOval(1394, 202, 32, 32);
        for (int i = 0; i < 12; i++) {
            double a = i * Math.PI / 6;
            int r = i % 3 == 0 ? 3 : 2;
            int x = DIAL_X + (int) Math.round(13 * Math.cos(a));
            int y = DIAL_Y + (int) Math.round(13 * Math.sin(a));
            g.fillOval(x - 1, y - 1, r, r);
        }
        g.setComposite(AlphaComposite.SrcOver);
    }

    private static void river(Graphics2D g, Season season) {
        boolean winter = season == Season.WINTER;
        g.setPaint(new GradientPaint(0, 411, new Color(244, 215, 160, 0), 0, 460,
                winter ? new Color(220, 233, 237, 229) : new Color(218, 196, 159, 200)));
        g.fillRect(1310, 411, 130, 85);
        g.setPaint(new GradientPaint(0, 474, new Color(83, 123, 139, 195), 0, 529,
                winter ? SNOW : new Color(156, 193, 188, 181)));
        g.fillRect(1310, 474, 130, 53);
        g.setColor(new Color(255, 251, 212, 133));
        var random = new SplittableRandom(232);
        for (int i = 0; i < 24; i++) {
            int x = random.nextInt(1350, 1440), y = random.nextInt(482, 523);
            g.drawLine(x, y, x + random.nextInt(4, 24), y - random.nextInt(2));
        }
        // Low stone bridge behind the lower muntin. The pale line just above water is visible after the thaw.
        g.setColor(new Color(126, 111, 105, 193));
        g.fillRect(1332, 462, 112, 10);
        g.setStroke(new BasicStroke(8));
        g.drawArc(1371, 470, 65, 50, 0, 180);
        g.setStroke(new BasicStroke(2));
        g.setColor(winter ? SNOW : SUN);
        g.drawLine(1332, 461, 1440, 461);
        g.drawArc(1371, 465, 65, 50, 0, 180);
        for (int x = 1351; x < 1440; x += 11) g.drawLine(x, 463, x, 469);
        if (season == Season.SPRING) g.drawArc(1419, 489, 34, 8, 0, 360);
        if (winter) {
            for (int x : new int[]{1348, 1416}) {
                g.drawPolyline(new int[]{x - 20, x - 12, x, x + 11, x + 21},
                        new int[]{360, 349, 341, 348, 360}, 5);
                for (int i : new int[]{-17, 17}) {
                    g.fillArc(x + i - 13, 427, 26, 16, 0, 180);
                    g.fillArc(x + i - 4, 424, 15, 19, 0, 180);
                }
            }
        }
        g.setStroke(new BasicStroke(1));
    }

    private static void branches(Graphics2D g, Season season) {
        var random = new SplittableRandom(444);
        boolean winter = season == Season.WINTER;
        // Follow the old tree visible through the original glass, splitting at the same fork all year.
        var bark = new Color(103, 82, 71, winter ? 155 : 83);
        limb(g, 1241, 327, 1259, 239, 1276, 215, 1304, 114, 19, bark);
        limb(g, 1253, 279, 1306, 222, 1338, 213, 1385, 116, 17, bark);
        limb(g, 1274, 207, 1251, 186, 1241, 154, 1222, 130, 3, bark);
        limb(g, 1330, 195, 1323, 164, 1311, 145, 1314, 119, 3, bark);
        limb(g, 1330, 200, 1343, 201, 1351, 216, 1366, 225, 3, bark);
        limb(g, 1290, 166, 1312, 150, 1345, 110, 1351, 70, 2, bark);
        limb(g, 1162, 118, 1174, 104, 1210, 127, 1241, 79, 2, bark);
        if (winter) {
            limb(g, 1187, 112, 1191, 97, 1182, 62, 1169, 47, 2, bark);
            limb(g, 1198, 110, 1202, 106, 1205, 96, 1206, 87, 2, bark);
            limb(g, 1266, 199, 1257, 174, 1263, 163, 1254, 136, 3, bark);
            limb(g, 1284, 180, 1280, 166, 1291, 159, 1291, 146, 2, bark);
            limb(g, 1352, 212, 1347, 225, 1371, 234, 1373, 253, 2, bark);
            limb(g, 1340, 201, 1350, 199, 1359, 181, 1364, 183, 2, bark);
            limb(g, 1362, 160, 1365, 149, 1357, 147, 1353, 127, 2, bark);
            limb(g, 1242, 302, 1253, 238, 1268, 217, 1285, 164, 4, SNOW);
            limb(g, 1257, 265, 1306, 213, 1338, 210, 1360, 160, 6, SNOW);
            limb(g, 1331, 196, 1345, 197, 1350, 213, 1366, 223, 3, SNOW);
            return;
        }
        int[] palette = switch (season) {
            case SPRING -> new int[]{0x8eb868, 0xc3d376, 0xacc670, 0xefefa4};
            case SUMMER -> new int[]{0x44775b, 0x648762, 0x9eac6b, 0xd3db89};
            default -> new int[]{0xc9742c, 0xe5992b, 0xeeb333, 0xffde64};
        };
        int[][] crowns = {{1163, 104, 37, 48}, {1250, 93, 59, 88}, {1315, 93, 69, 121},
                {1408, 58, 53, 80}, {1354, 213, 35, 45}, {1315, 328, 58, 32},
                {1434, 307, 49, 41}, {1442, 438, 34, 36}};
        for (int[] crown : crowns) {
            int count = crown[2] * crown[3] / (season == Season.SUMMER ? 17 : 34);
            for (int i = 0; i < count; i++) {
                double a = random.nextDouble() * Math.PI * 2, r = Math.sqrt(random.nextDouble());
                int x = (int) (crown[0] + crown[2] * r * Math.cos(a));
                int y = (int) (crown[1] + crown[3] * r * Math.sin(a));
                int color = palette[random.nextInt(4)];
                if (season == Season.SPRING && (x < 1273 || y > 290)) color = i % 2 == 0 ? 0xf29eab : 0xffe3e1;
                if (season == Season.AUTUMN && y > 290 && i % 3 == 0) color = 0xbf492c;
                g.setColor(new Color(color | random.nextInt(104, 213) << 24, true));
                int size = random.nextInt(4, 12);
                if (i % 4 == 0) g.fillOval(x, y, size, size);
                else g.fillArc(x - size, y - size, 2 * size, 2 * size, random.nextInt(360), 85);
                if (i % 7 == 0) {
                    g.setColor(SUN);
                    g.fillOval(x + 2, y - 3, 3, 3);
                }
            }
        }
    }

    private static void limb(Graphics2D g, int x, int y, int a, int b, int c, int d, int endX, int endY,
                             int width, Color color) {
        double scale = width * .5 / Math.hypot(endX - x, endY - y);
        double dx = (endY - y) * scale, dy = (x - endX) * scale;
        var branch = new Path2D.Double();
        branch.moveTo(x - dx, y - dy);
        branch.curveTo(a - dx * .78, b - dy * .78, c - dx * .35, d - dy * .35, endX, endY);
        branch.curveTo(c + dx * .35, d + dy * .35, a + dx * .78, b + dy * .78, x + dx, y + dy);
        branch.closePath();
        g.setColor(color);
        g.fill(branch);
    }

    private static void umbrella(Graphics2D g, long tick) {
        // One person passes under the arch and reappears on the bridge. Pause under the arch in still mode.
        int phase = tick < 0 ? 56 : (int) (tick % 320);
        if (phase >= 94 && phase < 122) return;
        int x = phase < 94 ? 1290 + phase : 1290 + phase - 122;
        int y = phase < 94 ? 404 : 429;
        if (x > 1451) return;
        g.setColor(new Color(80, 70, 67, 154));
        g.fillOval(x - 4, y + 7, 6, 6);
        g.fillRoundRect(x - 5, y + 12, 8, 12, 6, 6);
        g.drawLine(x + 3, y + 7, x + 3, y + 16);
        g.drawLine(x - 2, y + 23, x - 3, y + 28);
        g.drawLine(x, y + 23, x + 2, y + 28);
        g.setColor(new Color(88, 75, 62, 48));
        g.fillOval(x - 10, y + 28, 14, 2);
        g.setColor(new Color(110, 46, 43, 179));
        g.fillArc(x - 11, y, 22, 16, 0, 180);
        g.setColor(new Color(216, 121, 89, 163));
        g.fillArc(x - 6, y, 12, 15, 0, 180);
        g.setColor(SUN);
        g.drawLine(x, y, x + 5, y + 2);
    }

    private static void breeze(Graphics2D g, Season season, long tick) {
        int count = season == Season.WINTER ? 40 : 12;
        g.setColor(switch (season) {
            case SPRING -> new Color(255, 213, 222, 200);
            case AUTUMN -> new Color(216, 108, 43, 194);
            case SUMMER -> SUN;
            default -> SNOW;
        });
        for (int i = 0; i < count; i++) {
            int period = season == Season.SUMMER ? 80 : i % 2 == 0 ? 240 : 160;
            double p = ((tick % period + i * 53) % period) / (double) period;
            int drift = season == Season.SUMMER ? 0 : (int) (13 * Math.sin(p * 12 + i));
            int x = 1239 + i * 71 % 211 + drift;
            int y = (int) (p * 562) - 18;
            if (season == Season.SUMMER) g.fillOval(x, y, 2, 5);
            else if (season == Season.WINTER) g.fillOval(x, y, 2 + i % 3, 2 + i % 3);
            else g.fillOval(x, y, 6, 3 + i % 2);
        }
    }
}
