package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** The window desk shares the room's navigation and the doctor's dialogue strip. */
final class StudioClockwork {
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x92591C);
    private static final Color EDGE = new Color(0xC6A971), PAPER = new Color(0xFFFAEB);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("M 月 d 日   EEEE", Locale.CHINA);

    private static final String[] LEVELS = {
            "从两条路的端点出发，找出更长的走法。",
            "写下路径长度，用反证法说明为什么一定相交。",
            "两条路不一样长时，还能得到怎样的下界？",
            "如果图中有环，论证的哪一步会受影响？"
    };

    private StudioClockwork() { }

    static void paint(StudioCanvas c, ResearchSession s) {
        paint(c, s, LocalDateTime.now());
    }

    static void paint(StudioCanvas c, ResearchSession s, LocalDateTime now) {
        c.title("窗边日常", 78, 159, 36, INK);
        // Keep the editor away from the return buttons on the mailbox, calendar and bookmark pages.
        c.button("room_options", "日常设置", 250, 121, 164, 46, false, true);
        c.text(quietStatus(s.options, now.toLocalTime(), s.rest.resting()), 434, 152, 18, GOLD);

        panel(c, 81);
        envelope(c);
        c.title("桌角的信", 194, 245, 24, GOLD);
        c.text("只收研究室里的来信。", 194, 280, 18, INK);
        c.button("post", "私人信箱", 102, 311, 320, 51, true, false);

        panel(c, 478);
        LocalDate today = now.toLocalDate();
        calendar(c, today);
        c.title(DATE.format(today), 584, 245, 22, GOLD);
        c.text("查阅月历和返修日程。", 584, 280, 18, INK);
        c.button("calendar", "研究日历", 498, 311, 153, 51, false, false);
        c.button("calendar_edit", "今天加提醒", 667, 311, 153, 51, false, true);

        c.title("黑板与书页", 82, 442, 24, GOLD);
        c.g.setColor(EDGE);
        c.g.drawLine(234, 433, 827, 433);
        c.g.fillPolygon(new int[]{826, 833, 840, 833}, new int[]{433, 426, 433, 440}, 4);
        c.button("lecture", "博士讲堂", 82, 469, 201, 53, false, false);
        c.text("去黑板前，和莱雯婷一起拆开证明里的每一步。", 311, 503, 19, INK);
        c.button("moment", "翻一张书签", 82, 546, 201, 53, false, false);
        c.text("看看今天夹在书页间的那句话。", 311, 580, 19, INK);
        c.button("rest", s.rest.label(), 82, 623, 201, 53, false, false);
        c.text(restStatus(s), 311, 657, 19, INK);
    }

    static String restStatus(ResearchSession s) {
        if (!s.rest.resting()) {
            return s.progress.isEmpty() ? "放下粉笔，听一会儿窗外的声音。" : "休息不会中断正在处理的任务。";
        }
        String quiet = "休息中，问候和轻触暂停。";
        // A background request can concern another paper, even while this one is paused.
        if (s.run != null) return quiet + "本篇 · " + StudioResources.status(s.run);
        return s.progress.isEmpty() ? quiet : quiet + "后台任务继续。";
    }

    static String quietStatus(StudioRoomOptions options, LocalTime now, boolean resting) {
        // Only show a music deadline when the schedule itself is keeping the room silent.
        if (resting || options.muted() || options.volume() == 0 || options.audibleAt(now)) {
            return greetingStatus(options, now);
        }
        String subject = options.greetingsEnabled() ? "安静时段 · 问候和音乐" : "问候已关 · 音乐";
        return subject + "暂停至" + quietEnd(options, now);
    }

    static String greetingStatus(StudioRoomOptions options, LocalTime now) {
        if (!options.greetingsEnabled()) return "按时问候已关闭";
        if (options.quietFrom() == null) return "";
        if (options.greetingsAt(now)) return "每日 " + options.quietFrom() + "–" + options.quietUntil() + " 暂停问候";
        return "安静时段 · 问候暂停至" + quietEnd(options, now);
    }

    private static String quietEnd(StudioRoomOptions options, LocalTime now) {
        String day = now.isBefore(options.quietUntil()) ? "今天" : "明天";
        return day + " " + options.quietUntil();
    }

    static void lecture(StudioCanvas c) {
        c.title("博士讲堂", 78, 159, 36, INK);
        // A second click on the report's close button must not leave the level selector.
        c.button("daily", "窗边日常", 480, 117, 164, 42, false, false);
        c.g.setColor(INK);
        c.g.fillRoundRect(82, 190, 754, 149, 16, 16);
        c.g.setColor(EDGE);
        c.g.drawRoundRect(88, 196, 742, 137, 12, 12);
        c.text("本机板书    /    四叶树", 113, 233, 18, new Color(0xFFDD95));
        c.title("两条最长路，一定共用一条边吗？", 111, 277, 27, PAPER);
        c.text("选一种讲法，和莱雯婷一起看这个例子。", 113, 314, 18, PAPER);

        // Two longest paths of the four-leaf star in StudioLecture, meeting only at O.
        int x = 702, y = 264;
        c.g.setColor(new Color(0xFFDD95));
        c.g.drawLine(x - 63, y - 42, x, y);
        c.g.drawLine(x, y, x - 63, y + 42);
        c.g.setColor(new Color(0xA9E1EA));
        c.g.drawLine(x + 63, y - 42, x, y);
        c.g.drawLine(x, y, x + 63, y + 42);
        node(c, "A", x - 63, y - 42, -25);
        node(c, "B", x - 63, y + 42, -25);
        node(c, "C", x + 63, y - 42, 13);
        node(c, "D", x + 63, y + 42, 13);
        node(c, "O", x, y, 13);

        // Keep choices clear of the entry button on the left and the next-page button below.
        for (int i = 0; i < LEVELS.length; i++) {
            int top = 373 + i * 75;
            c.lines(LEVELS[i], 82, top + 33, 529, 19, 1, INK);
            c.button("lecture_" + i, StudioLecture.title(i), 643, top, 193, 52, i == 0, false);
        }
    }

    private static void node(StudioCanvas c, String name, int x, int y, int offset) {
        c.g.setColor(PAPER);
        c.g.fillOval(x - 5, y - 5, 10, 10);
        c.text(name, x + offset, y + 6, 18, PAPER);
    }

    private static void panel(StudioCanvas c, int x) {
        c.g.setColor(PAPER);
        c.g.fillRoundRect(x, 197, 362, 191, 20, 20);
        c.g.setColor(EDGE);
        c.g.drawRoundRect(x, 197, 362, 191, 20, 20);
    }

    private static void envelope(StudioCanvas c) {
        c.g.setColor(new Color(0xF7DEAB));
        c.g.fillRoundRect(107, 230, 64, 45, 7, 7);
        c.g.setColor(GOLD);
        c.g.drawRoundRect(107, 230, 64, 45, 7, 7);
        c.g.drawPolyline(new int[]{108, 139, 170}, new int[]{232, 256, 232}, 3);
        c.g.drawLine(109, 273, 131, 250);
        c.g.drawLine(169, 273, 147, 250);
        c.g.setColor(new Color(0x9B3727));
        c.g.fillOval(131, 247, 16, 16);
    }

    private static void calendar(StudioCanvas c, LocalDate date) {
        c.g.setColor(INK);
        c.g.fillRoundRect(502, 219, 59, 64, 9, 9);
        c.g.setColor(PAPER);
        c.g.fillRect(505, 236, 53, 43);
        c.g.setColor(EDGE);
        c.g.fillRoundRect(514, 214, 5, 15, 4, 4);
        c.g.fillRoundRect(544, 214, 5, 15, 4, 4);
        int day = date.getDayOfMonth();
        c.text(String.valueOf(day), day < 10 ? 524 : 517, 267, 25, INK);
        if (date.getMonthValue() == 3 && day == 14) {
            c.g.setColor(PAPER);
            c.g.fillOval(551, 215, 24, 24);
            c.g.setColor(GOLD);
            c.g.drawOval(551, 215, 24, 24);
            c.text("π", 563 - c.width("π", 18) / 2, 232, 18, GOLD);
        }
    }
}
