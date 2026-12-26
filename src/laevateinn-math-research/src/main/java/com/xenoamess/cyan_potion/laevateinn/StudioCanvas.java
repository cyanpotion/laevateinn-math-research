package com.xenoamess.cyan_potion.laevateinn;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Shared logical coordinates for painting, desktop hit testing and automation. */
final class StudioCanvas {
    record Control(String id, int x, int y, int w, int h, boolean nativeOnly) {}
    final List<Control> controls = new ArrayList<>();
    final BufferedImage frame = new BufferedImage(1440, 900, BufferedImage.TYPE_INT_ARGB);
    private final BufferedImage studio;
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0xffdd95),
            PAPER = new Color(0xfff7e2), HONEY = new Color(0xa76e27);
    Graphics2D g;
    private String hover = "";
    private final Font serif = family("SimSun", "Noto Serif CJK SC", "Serif");
    private final Font sans = family("Microsoft YaHei", "Noto Sans CJK SC", "Dialog");

    StudioCanvas() throws IOException {
        try (var stream = getClass().getResourceAsStream("/art/studio.png")) {
            studio = ImageIO.read(Objects.requireNonNull(stream));
        }
    }

    private static Font family(String... names) {
        for (var name : names) {
            var font = new Font(name, Font.PLAIN, 20);
            if (font.canDisplay('博') && !font.getFamily().equals("Dialog")) return font;
        }
        return new Font("Dialog", Font.PLAIN, 20);
    }
    void area(String id, int x, int y, int w, int h, boolean nativeOnly) {
        controls.add(new Control(id, x, y, w, h, nativeOnly));
    }

    Control find(String id) {
        for (var c : controls) if (c.id.equals(id)) return c;
        return null;
    }

    String hit(int x, int y) {
        for (var c : controls.reversed()) {
            if (x >= c.x && x < c.x + c.w && y >= c.y && y < c.y + c.h) return c.id;
        }
        return "";
    }

    void text(String text, int x, int y, int size, Color color) {
        g.setFont(sans.deriveFont((float) size));
        g.setColor(color);
        g.drawString(text, x, y);
    }

    void title(String text, int x, int y, int size, Color color) {
        g.setFont(serif.deriveFont(Font.BOLD, (float) size));
        g.setColor(color);
        g.drawString(text, x, y);
    }

    void button(String id, String label, int x, int y, int w, int h, boolean gold, boolean nativeOnly) {
        area(id, x, y, w, h, nativeOnly);
        boolean hot = hover.equals(id);
        g.setColor(new Color(26, 15, 6, 60));
        g.fillRoundRect(x, y + 3, w, h, 14, 14);
        g.setPaint(new GradientPaint(x, y, gold ? hot ? PAPER : GOLD : hot ? new Color(0x327064) : INK,
                x, y + h, gold ? new Color(0xeab766) : new Color(0x112e2a)));
        g.fillRoundRect(x, y, w, h, 14, 14);
        g.setColor(hot ? Color.WHITE : new Color(0xc79b54));
        g.drawRoundRect(x + 1, y + 1, w - 2, h - 2, 14, 14);
        int size = Math.min(22, h / 2);
        while (size > 12 && g.getFontMetrics(sans.deriveFont((float) size)).stringWidth(label) > w - 18) size--;
        int dx = (w - g.getFontMetrics(sans.deriveFont((float) size)).stringWidth(label)) / 2;
        text(label, x + dx, y + h / 2 + size * 3 / 8, size, gold ? INK : PAPER);
    }

    private List<String> wrap(String value, int width, int size, int count) {
        var fm = g.getFontMetrics(sans.deriveFont((float) size));
        var rows = new ArrayList<String>();
        StringBuilder row = new StringBuilder();
        int used = 0;
        for (int i = 0; i < value.length();) {
            int cp = value.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\r') continue;
            int w = fm.charWidth(cp);
            if (cp == '\n' || used + w > width - 6) {
                if (rows.size() + 1 == count) {
                    rows.add(row + "…");
                    return rows;
                }
                rows.add(row.toString());
                row.setLength(0);
                used = 0;
                if (cp == '\n') continue;
            }
            row.appendCodePoint(cp);
            used += w;
        }
        rows.add(row.toString());
        return rows;
    }

    void lines(String value, int x, int y, int width, int size, int count, Color color) {
        for (String row : wrap(value, width, size, count)) {
            text(row, x, y, size, color);
            y += size + 8;
        }
    }

    void paint(ResearchSession s) {
        g = frame.createGraphics();
        try {
            hover = s.hovered;
            controls.clear();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(studio, 0, 0, 1440, 900, null);
            if (s.screen == ResearchSession.Screen.ROOM) room(s);
            else interior(s);
            dialogue(s);
        } finally {
            g.dispose();
        }
    }

    private void room(ResearchSession s) {
        title("与莱雯婷博士一起的", 88, 155, 30, GOLD);
        title("快乐数学研究时光", 82, 234, 62, PAPER);
        g.setFont(new Font("Serif", Font.ITALIC, 25));
        g.drawString("Mathematical Days with Dr. Lævateinn", 88, 281);
        g.setColor(GOLD);
        g.drawLine(89, 312, 535, 312);
        g.fillPolygon(new int[]{548, 554, 560, 554}, new int[]{312, 306, 312, 318}, 4);
        button("pool", "选题   ·   思维池", 86, 356, 236, 58, true, false);
        button("library", "翻开论文书架", 342, 356, 209, 58, false, false);
        button("settings", "研究设置", 1256, 32, 144, 45, false, false);
        if (s.paper != null) button("desk", "回到研究桌", 87, 430, 183, 48, false, false);
        area("books", 116, 627, 255, 112, false);
        area("notebook", 825, 713, 405, 35, false);
        area("face", 886, 228, 237, 184, false);
        if (hover.equals("face")) title("？", 1178, 247, 55, PAPER);
        if (hover.equals("books")) title("翻开书架", 150, 610, 26, PAPER);
    }

    private void interior(ResearchSession s) {
        g.setColor(new Color(5, 23, 19, 49));
        g.fillRect(0, 0, 1440, 900);
        String[] ids = {"room", "pool", "library", "settings", "desk"};
        String[] labels = {"研究室", "思维池", "论文书架", "研究设置", "研究桌"};
        for (int i = 0; i < (s.paper == null ? 4 : 5); i++) {
            button(ids[i], labels[i], 36 + i * 153, 28, 139, 46, s.screen.name().equalsIgnoreCase(ids[i]), false);
        }
        int w = s.screen == ResearchSession.Screen.DESK || s.screen == ResearchSession.Screen.READER ? 1370 : 852;
        g.setColor(new Color(18, 10, 6, 104));
        g.fillRoundRect(39, 100, w, 652, 25, 25);
        g.setPaint(new GradientPaint(35, 90, new Color(0xfffbec), 585, 737, new Color(0xf4e5c8)));
        g.fillRoundRect(35, 91, w, 652, 25, 25);
        g.setColor(new Color(0xc39a62));
        g.drawRoundRect(42, 98, w - 14, 638, 20, 20);
        switch (s.screen) {
            case POOL -> StudioPool.paint(this, s);
            case LIBRARY -> StudioLibrary.paint(this, s);
            case DESK -> StudioDesk.paint(this, s);
            case READER -> StudioReader.paint(this, s);
            case SETTINGS -> settings(s);
            case REPLY -> reply(s);
            default -> throw new IllegalStateException();
        }
    }

    private void settings(ResearchSession s) {
        boolean ready = s.progress.isEmpty();
        var ai = s.advisor;
        title("研究设置", 77, 159, 36, INK);
        text("01    /    本机档案", 80, 204, 19, HONEY);
        if (ready) {
            button("identity", "我的身份卡", 80, 223, 178, 45, true, true);
            button("collection", "切换论文目录", 277, 223, 192, 45, false, true);
        }
        lines(s.collection.toString(), 82, 298, 720, 17, 1, INK);
        text("02    /    新论文的 Lean 版本", 80, 342, 19, HONEY);
        var release = s.releases.latestStable();
        String label = s.lean.version().equals("stable") ? "最新正式版 · " + release.orElse("待联网核对")
                : s.lean.version() + (s.lean.prerelease() ? " · 预发行" : "");
        text(label, 82, 388, 21, INK);
        if (ready) {
            button("lean", "选择版本", 517, 354, 145, 45, false, true);
            button("releases", "联网核对", 676, 354, 145, 45, false, true);
        }
        text("03    /    ChatGPT 方案", 80, 448, 19, HONEY);
        text(ai.planEnabled() ? "已授权  ·  剩余比例未知" : ai.signedIn() ? "已登录  ·  未授权方案用量" : "本机模式  ·  未登录",
                83, 493, 20, INK);
        if (ready) {
            if (!ai.planEnabled()) button("login", "Continue with ChatGPT", 392, 457, 278, 46, false, true);
            else button("models", "刷新模型", 490, 457, 168, 46, false, true);
            if (ai.signedIn()) button("logout", "退出", 688, 457, 130, 46, false, true);
        }

        if (ready && !ai.listModels().isEmpty()) {
            button("model", "模型   " + ai.model() + "   ›", 80, 522, 457, 45, true, false);
            button("effort", "推理   " + ai.effort() + "   ›", 551, 522, 267, 45, false, false);
        } else text("模型偏好    " + ai.model() + "    /    " + ai.effort(), 82, 555, 20, INK);
        lines("确认后才发送选中的资料。符合条件的请求会使用 ChatGPT 方案或额度。", 82, 609, 710, 18, 2, INK);
        text("研究提案只供复核    ·    Shell 关闭    ·    不自动发表", 82, 691, 18, HONEY);
    }

    private void reply(ResearchSession s) {
        title("博士的回信", 78, 156, 32, INK);
        button("back", "收起", 680, 122, 137, 42, false, false);
        var rows = wrap(s.reply.isBlank() ? "稍等，我再想一想……" : s.reply, 727, 20, 20000);
        s.replyPages = (rows.size() + 15) / 16;
        s.replyPage = Math.min(s.replyPage, s.replyPages - 1);
        int start = s.replyPage * 16;
        for (int i = start; i < Math.min(start + 16, rows.size()); i++)
            text(rows.get(i), 80, 201 + (i - start) * 28, 20, INK);
        text((s.replyPage + 1) + "  /  " + s.replyPages, 415, 691, 18, HONEY);
        if (start > 0) button("previous", "上一页", 80, 659, 155, 45, false, false);
        if (s.replyPage + 1 < s.replyPages) button("next", "下一页", 661, 659, 155, 45, false, false);
    }

    private void dialogue(ResearchSession s) {
        g.setColor(new Color(5, 26, 24, 224));
        g.fillRoundRect(38, 762, 1364, 115, 20, 20);
        g.setColor(new Color(0xd6b680));
        g.drawRoundRect(44, 768, 1352, 103, 18, 18);
        title("莱雯婷", 78, 813, 29, GOLD);
        g.setFont(new Font("Serif", Font.ITALIC, 17));
        g.drawString("Dr. Lævateinn", 78, 842);
        g.drawLine(213, 793, 213, 847);
        boolean idle = s.progress.isEmpty();
        lines(idle ? s.message : s.progress, 241, 827, 860, 21, 1, PAPER);
        if (!idle) button("cancel", "取消", 1207, 795, 144, 47, false, true);
        else button("chat", "和博士聊聊", 1194, 795, 158, 47, true, true);
        if (!s.reply.isEmpty() && s.screen != ResearchSession.Screen.REPLY)
            button("reply", "回信", 1260, 696, 109, 45, false, false);
        if (s.advisor.planEnabled() || s.screen == ResearchSession.Screen.SETTINGS) {
            if (s.advisor.planEnabled()) text("使用 ChatGPT 方案", 931, 62, 18, PAPER);
            button("usage", "管理用量", 1120, 26, 120, 42, false, true);
        }
    }
}
