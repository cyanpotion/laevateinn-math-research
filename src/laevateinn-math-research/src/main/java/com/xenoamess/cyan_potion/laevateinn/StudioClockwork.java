package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Time-sensitive cards in the room's More menu. */
final class StudioClockwork {
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x92591C);
    private static final Color EDGE = new Color(0xC6A971), PAPER = new Color(0xFFFAEB);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("M 月 d 日   EEEE", Locale.CHINA);

    private StudioClockwork() { }

    static void paint(StudioCanvas c, ResearchSession s) {
        paint(c, s, LocalDateTime.now());
    }

    static void paint(StudioCanvas c, ResearchSession s, LocalDateTime now) {
        LocalDate today = now.toLocalDate();
        String quiet = quietStatus(s.options, now.toLocalTime());
        int end = quiet.isEmpty() ? 669 : 669 - c.width(quiet, 18) - 24;
        c.g.setColor(EDGE);
        c.g.drawLine(250, 147, end, 147);
        c.g.fillPolygon(new int[]{end - 7, end, end + 7, end}, new int[]{147, 140, 147, 154}, 4);
        if (!quiet.isEmpty()) c.text(quiet, end + 24, 153, 18, GOLD);

        panel(c, 81, 197, c.tr("ui.clockwork.letters"), c.tr("ui.clockwork.notesFromTheStudy"));
        envelope(c);
        c.button("post", c.tr("ui.room.inbox"), 102, 289, 320, 50, true, false);

        panel(c, 478, 197, (c.language.english() ? DateTimeFormatter.ofPattern("EEE, MMM d", Locale.ENGLISH) : DATE).format(today), c.tr("ui.clockwork.datesAndRevisionDeadlines"));
        calendar(c, today);
        c.button("calendar", c.tr("caption.calendarPage.calendar"), 499, 289, 152, 50, false, false);
        c.button("calendar_edit", c.tr("ui.clockwork.addReminder"), 667, 289, 152, 50, false, true);

        panel(c, 81, 371, c.tr("ui.clockwork.betweenPages"), c.tr("ui.clockwork.findAStoryTuckedInside"));
        bookmark(c);
        c.button("moment", c.tr("ui.clockwork.openBookmark"), 102, 463, 320, 50, false, false);

        panel(c, 478, 371, c.tr("ui.clockwork.preferences"), c.tr("ui.clockwork.greetingsMusicAndScenery"));
        sliders(c);
        c.button("room_options", c.tr("ui.clockwork.roomSettings"), 499, 463, 152, 50, false, true);
        c.button("voice_options", c.tr(s.voice.installing() ? "voice.busy" : s.voice.enabled()
                ? "voice.on" : "voice.button"), 667, 463, 152, 50, s.voice.enabled(), true);
    }

    static String quietStatus(StudioRoomOptions options, LocalTime now) {
        // Only show a music deadline when the schedule itself is keeping the room silent.
        if (options.muted() || options.volume() == 0 || options.audibleAt(now)) {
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

    static void panel(StudioCanvas c, int x, int y, String title, String hint) {
        c.g.setColor(PAPER);
        c.g.fillRoundRect(x, y, 362, 156, 20, 20);
        c.g.setColor(EDGE);
        c.g.drawRoundRect(x, y, 362, 156, 20, 20);
        c.title(title, x + 108, y + 39, 22, GOLD);
        c.text(hint, x + 108, y + 69, 18, INK);
    }

    private static void bookmark(StudioCanvas c) {
        var g = c.g;
        g.setColor(INK);
        g.fillRoundRect(113, 382, 53, 64, 8, 8);
        g.setColor(EDGE);
        g.drawLine(123, 383, 123, 440);
        g.drawRoundRect(130, 399, 27, 15, 3, 3);
        g.setColor(PAPER);
        g.fillRoundRect(117, 435, 50, 7, 4, 4);
        g.setColor(new Color(0x9B3727));
        g.fillPolygon(new int[]{137, 150, 150, 144, 137}, new int[]{434, 434, 455, 449, 455}, 5);
    }

    private static void sliders(StudioCanvas c) {
        var g = c.g;
        int y = 396;
        for (int x : new int[]{520, 546, 530}) {
            g.setColor(INK);
            g.fillRoundRect(504, y - 2, 60, 4, 4, 4);
            g.setColor(GOLD);
            g.fillOval(x - 8, y - 8, 16, 16);
            g.setColor(PAPER);
            g.fillOval(x - 5, y - 5, 10, 10);
            y += 22;
        }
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
