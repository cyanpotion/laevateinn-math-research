package com.xenoamess.cyan_potion.laevateinn;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Shared logical coordinates for painting, desktop hit testing and automation. */
final class StudioCanvas {
    record Control(String id, int x, int y, int w, int h, boolean nativeOnly) {}
    final List<Control> controls = new ArrayList<>();
    final BufferedImage frame = new BufferedImage(1440, 900, BufferedImage.TYPE_INT_ARGB);
    private final BufferedImage studio;
    private static final java.util.Map<StudioTouch.Expression, BufferedImage> expressions =
            new java.util.concurrent.ConcurrentHashMap<>();

    private BufferedImage portrait(StudioTouch.Expression expression) {
        if (expression == StudioTouch.Expression.LISTENING) return studio;
        return expressions.computeIfAbsent(expression, key -> {
            String file = key == StudioTouch.Expression.LAUGHING ? "studio-laugh.png" : "studio-puzzle.png";
            try (var stream = getClass().getResourceAsStream("/art/" + file)) {
                if (stream != null) return Objects.requireNonNullElse(ImageIO.read(stream), studio);
            } catch (IOException unavailable) {
                // A missing reaction must leave the base room usable.
            }
            return studio;
        });
    }
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0xffdd95),
            PAPER = new Color(0xfff7e2), HONEY = new Color(0x794a15);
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
        Font font = sans.deriveFont((float) size);
        // The four-leaf tree lesson uses ceiling brackets missing from some Chinese fonts.
        g.setFont(font);
        g.setColor(color);
        int missing = font.canDisplayUpTo(text);
        if (missing < 0) {
            g.drawString(text, x, y);
            return;
        }
        var fallback = new Font(Font.DIALOG, Font.PLAIN, size);
        var line = new java.text.AttributedString(text);
        line.addAttribute(java.awt.font.TextAttribute.FONT, font);
        for (int i = missing; i < text.length();) {
            int cp = text.codePointAt(i);
            int next = i + Character.charCount(cp);
            if (!font.canDisplay(cp) && fallback.canDisplay(cp)) {
                line.addAttribute(java.awt.font.TextAttribute.FONT, fallback, i, next);
            }
            i = next;
        }
        g.drawString(line.getIterator(), x, y);
    }

    int width(String text, int size) {
        return g.getFontMetrics(sans.deriveFont((float) size)).stringWidth(text);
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
        paint(s, LocalDateTime.now());
    }

    void paint(ResearchSession s, LocalDateTime now) {
        g = frame.createGraphics();
        try {
            hover = s.hovered;
            controls.clear();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(portrait(s.expression()), 0, 0, 1440, 900, null);
            if (s.chatOpen()) {
                s.chat.paint(this, s, hover);
            } else if (s.screen == ResearchSession.Screen.CARD_SKINS) {
                s.gallery.paint(this, s.cardSkin, hover);
            } else if (s.screen == ResearchSession.Screen.PROLOGUE) {
                s.prologue.paint(this);
            } else if (s.screen == ResearchSession.Screen.STORY) {
                s.story.paint(this, s.paper != null);
            } else {
                if (s.screen == ResearchSession.Screen.ROOM) room(s, now);
                else interior(s);
                dialogue(s);
            }
            if (s.reveal != null) s.reveal.paint(this, System.nanoTime());
        } finally {
            g.dispose();
        }
    }

    private void room(ResearchSession s, LocalDateTime now) {
        var current = s.options.seasonFor(now.toLocalDate());
        StudioSeasons.paint(g, s.tour.view(current), now.toLocalTime(), s.windowFrame);
        s.career.decorate(g);
        if (s.options.lighting()) StudioLight.paint(g, now.getHour());
        title("与莱雯婷博士一起的", 88, 155, 30, GOLD);
        title("快乐数学研究时光", 82, 234, 62, PAPER);
        g.setFont(new Font("Serif", Font.ITALIC, 25));
        g.drawString("Mathematical Days with Dr. Lævateinn", 88, 281);
        g.setColor(GOLD);
        g.drawLine(89, 312, 535, 312);
        g.fillPolygon(new int[]{548, 554, 560, 554}, new int[]{312, 306, 312, 318}, 4);
        button("pool", "选题   ·   思维池", 86, 356, 236, 58, true, false);
        button("library", "翻开论文书架", 342, 356, 209, 58, false, false);
        button("settings", "研究设置", 1256, 28, 144, 46, false, false);
        button("career", "研究成就", 1256, 88, 144, 46, false, false);
        button("daily", "窗边日常", 86, 430, 236, 48, false, false);
        button("last_page", "接着上次读", 342, 430, 209, 48, false, false);
        if (s.paper != null) button("desk", "回到研究桌", 86, 494, 236, 48, false, false);
        button("more", "更多功能", s.paper == null ? 86 : 342, 494, s.paper == null ? 465 : 209, 48, false, false);
        button("story", "博士的笔记", 86, 555, 236, 46, false, false);
        area("books", 120, 699, 211, 60, false);
        area("notebook", 825, 713, 382, 47, false);
        if (s.options.touch() && !s.rest.resting()) {
            if (s.touches.available("face")) area("face", 886, 228, 237, 184, false);
            if (s.touches.available("clip")) area("clip", 1045, 130, 97, 62, false);
            area("greenbook", 164, 612, 182, 79, false);
            area("bookmark", 1214, 728, 73, 33, false);
            // The folded paper wraps the edge of the open notebook, above the dialogue strip.
            g.setColor(new Color(0x92332b));
            g.fillPolygon(new int[]{1223, 1278, 1275, 1248, 1225}, new int[]{733, 735, 760, 752, 759}, 5);
            g.setColor(GOLD);
            g.drawLine(1226, 737, 1275, 739);
            StudioTouchHints.paint(this, hover);
        }
        if (current != StudioRoomOptions.Season.OFF) {
            area("tower", 1371, 167, 68, 127, false);
            if (hover.equals("tower")) hint("四季窗景", 1246, 192);
        }
        if (hover.equals("books")) hint("翻开书架", 151, 565);
    }

    private void hint(String name, int x, int y) {
        g.setColor(INK);
        g.fillRoundRect(x, y, 122, 39, 12, 12);
        g.setColor(GOLD);
        g.drawRoundRect(x, y, 122, 39, 12, 12);
        text(name, x + 19, y + 27, 21, PAPER);
    }

    private void interior(ResearchSession s) {
        g.setColor(new Color(5, 23, 19, 49));
        g.fillRect(0, 0, 1440, 900);
        String[] ids = {"room", "pool", "library", "settings", "desk"};
        String[] labels = {"研究室", "思维池", "论文书架", "研究设置", "研究桌"};
        for (int i = 0; i < (s.paper == null ? 4 : 5); i++) {
            button(ids[i], labels[i], 36 + i * 153, 28, 139, 46, s.screen.name().equalsIgnoreCase(ids[i]), false);
        }
        if (s.screen != ResearchSession.Screen.GUIDE && s.screen != ResearchSession.Screen.MORE) {
            button("more", "更多功能", 1256, 28, 144, 46, false, false);
        }
        int w = switch (s.screen) {
            case DESK, READER, CARD, DIFF -> 1370;
            default -> 852;
        };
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
            case MORE -> StudioMenu.paint(this, s);
            case DAILY -> StudioClockwork.paint(this, s);
            case POST -> {
                StudioLetterReader.paint(this, s.letters, s.postPage);
                button("daily", "窗边日常", 674, 117, 164, 42, false, false);
            }
            case LECTURE -> StudioClockwork.lecture(this);
            case GUIDE -> StudioMenu.guide(this);
            case RESOURCES -> StudioResources.paint(this, s);
            case ACCOUNTS -> StudioAccounts.paint(this, s.advisor.profiles(), s.accounts.page(), s.advisor::remembered);
            case CARD -> StudioCard.paint(this, s.cards.get(s.selected), s.detailPage, s.cardSkin);
            case DIFF -> s.diff.paint(this, s.detailPage);
            case NETWORK -> s.connections.paint(this, s);
            case SETTINGS -> settings(s);
            case LITERATURE_WATCH -> StudioWatchPage.paint(this, s);
            case CAREER -> s.career.paint(this);
            case PAPER_TOOLS -> StudioPaperTools.paint(this, s);
            case RESEARCH -> StudioResearch.paint(this, s);
            case ASSISTANTS -> StudioAssistants.paint(this, s, s.helperPage);
            case REPLY, REPORT -> reply(s);
            default -> throw new IllegalStateException();
        }
    }

    private void settings(ResearchSession s) {
        boolean ready = s.progress.isEmpty();
        var ai = s.advisor;
        title("研究设置", 77, 159, 36, INK);
        if (ready) button("zenodo_settings", "Zenodo 令牌", 261, 120, 172, 45, false, true);
        if (ready && !s.researchInProgress()) {
            button("proof_settings", "证明环境", 449, 120, 178, 45, false, true);
            button("copy_collection", "复制论文库", 643, 120, 178, 45, false, true);
        }
        text("01    /    本机档案", 80, 204, 19, HONEY);
        if (ready) {
            button("identity", "我的身份卡", 80, 223, 178, 45, true, true);
            button("collection", "切换论文目录", 277, 223, 192, 45, false, true);
            button("legacy_preview", "旧项目预检", 489, 223, 176, 45, false, true);
            button("schedule", "研究调度", 684, 223, 137, 45, false, true);
        }
        String path = s.collection.toString();
        var metrics = g.getFontMetrics(sans.deriveFont(17f));
        if (metrics.stringWidth(path) > 706) {
            int end = path.length();
            while (end > 0 && metrics.stringWidth(path.substring(end)) < 650) {
                end = path.offsetByCodePoints(end, -1);
            }
            path = "…" + path.substring(end);
        }
        lines(path, 82, 298, 720, 17, 1, INK);
        text("02    /    新论文的 Lean 版本", 80, 342, 19, HONEY);
        var release = s.releases.latestStable();
        String label = s.lean.version().equals("stable") ? "最新正式版 · " + release.orElse("待联网核对")
                : s.lean.version() + (s.lean.prerelease() ? " · 预发行" : "");
        text(label, 82, 388, 21, INK);
        if (ready) {
            button("lean", "选择版本", 517, 354, 145, 45, false, true);
            button("releases", "联网核对", 676, 354, 145, 45, false, true);
        }
        text("03    /    ChatGPT 方案", 80, 440, 19, HONEY);
        button("accounts", "账号管理", 307, 414, 144, 38, !ai.planEnabled(), false);
        button("network", "网络代理", 676, 414, 145, 38, false, false);
        if (ready && ai.planEnabled() && !ai.listModels().isEmpty()) {
            button("step_models", "分步模型", 490, 414, 168, 38, false, true);
        }
        var profiles = ai.profiles();
        String status = StudioAccounts.settingsStatus(profiles, g.getFontMetrics(sans.deriveFont(19f)));
        if (ai.planEnabled()) {
            text(status, 82, 478, 19, INK);
            lines(ai.usageHint(), 82, 503, 565, 16, 1, INK);
            if (ready) button("models", "刷新模型", 652, 463, 168, 43, false, true);
        } else {
            lines(status, 82, 492, 738, 19, 1, INK);
        }

        if (ready && !ai.listModels().isEmpty()) {
            button("model", "模型   " + ai.model() + "   ›", 80, 522, 457, 45, true, false);
            button("effort", "推理   " + ai.effort() + "   ›", 551, 522, 267, 45, false, false);
        } else text("模型偏好    " + ai.model() + "    /    " + ai.effort(), 82, 555, 20, INK);
        lines("确认后才发送选中的资料。符合条件的请求会使用 ChatGPT 方案或额度。", 82, 609, 710, 18, 2, INK);
        text("Codex " + com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.REQUIRED_VERSION
                + "    ·    只读讨论    ·    Shell 关闭", 82, 691, 18, HONEY);
        button("literature_watch", "文献跟踪", 478, 658, 146, 45, false, false);
        if (ready) button("verify_codex", "检查 Codex", 641, 658, 177, 45, false, true);
    }

    private void reply(ResearchSession s) {
        boolean report = s.screen == ResearchSession.Screen.REPORT;
        title(report ? s.reportTitle : "博士的回信", 78, 156, 32, INK);
        if (s.zoteroControls()) button("zotero_search", "Zotero 检索", 325, 122, 178, 42, false, true);
        if (s.preprintControls()) {
            button("zenodo_credentials", "配置令牌", 284, 122, 130, 42, false, true);
            button("zenodo_publish", s.edition == s.paper.versions().size() ? "发布核对" : "只读核对", 425, 122, 130, 42, true, true);
            if (s.hasHelper()) button("excerpt", "摘录", 566, 122, 102, 42, false, true);
        } else if (s.hasHelper()) button("excerpt", "摘录", 518, 122, 148, 42, true, true);
        button(report ? "report_close" : "back", "收起", 680, 122, 137, 42, false, false);
        if (!report && s.canAdopt()) button("review_draft", "核对英文草稿", 477, 122, 189, 42, true, true);
        String content = report ? s.report : s.reply;
        if (content.isBlank()) content = report ? "还没有检查结果。" : "稍等，我再想一想……";
        int fontSize = report ? 19 : 20;
        var rows = wrap(content, report ? 752 : 727, fontSize, 20000);
        int pages = Math.ceilDiv(rows.size(), 16);
        int page = Math.clamp(report ? s.reportPage : s.replyPage, 0, pages - 1);
        if (report) {
            s.reportPage = page;
        } else {
            s.replyPages = pages;
            s.replyPage = page;
        }
        int start = page * 16;
        for (int i = start; i < Math.min(start + 16, rows.size()); i++)
            text(rows.get(i), 80, 201 + (i - start) * 28, fontSize, INK);
        text((page + 1) + "  /  " + pages, 415, 691, 18, HONEY);
        if (page > 0) button(report ? "report_prev" : "previous", "上一页", 80, 659, 155, 45, false, false);
        if (page + 1 < pages) button(report ? "report_next" : "next", "下一页", 661, 659, 155, 45, false, false);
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
        lines(idle ? s.message : s.progress, 241, 827, s.canSteer() ? 794 : 860, 21, 1, PAPER);
        if (s.canSteer()) button("steer", "插话", 1068, 795, 118, 47, true, true);
        if (!idle) button("cancel", "取消", 1207, 795, 144, 47, false, true);
        else button("chat", "和博士聊聊", 1194, 795, 158, 47, true,
                s.screen != ResearchSession.Screen.ROOM || s.advisor.signedIn());
        if (!idle && s.chat.busy()) button("chat", "回到对话", 1044, 795, 146, 47, true, true);
        if (!s.reply.isEmpty() && s.screen != ResearchSession.Screen.REPLY)
            button("reply", "回信", 792, 28, 109, 45, false, false);
        if (s.screen != ResearchSession.Screen.ACCOUNTS
                && (s.advisor.planEnabled() || s.screen == ResearchSession.Screen.SETTINGS)) {
            if (s.advisor.planEnabled()) {
                g.setColor(INK);
                g.fillRoundRect(915, 26, 212, 42, 12, 12);
                text("使用 ChatGPT 方案", 933, 54, 18, PAPER);
            }
            button("usage", "管理用量", 1120, 26, 120, 42, false, true);
        }
    }
}
