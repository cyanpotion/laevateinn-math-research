package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioCalendarPage.Entry;
import com.xenoamess.cyan_potion.laevateinn.StudioCalendarPage.Kind;

import java.awt.Color;
import java.awt.GradientPaint;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.EnumSet;
import java.util.Locale;

/** One open spread. The left page shares REPORT's paper, the right page holds the selected agenda. */
final class StudioCalendarView {
    private static final Color INK = new Color(0x143E37), GREEN = new Color(0x206155),
            PAPER = new Color(0xFFFBED), GOLD = new Color(0xFCE2A3), HONEY = new Color(0x8A531A),
            EDGE = new Color(0xC8A56D), MUTED = new Color(0x777969), QUIET = new Color(0xEBE8D9),
            RED = new Color(0xA34130), BERRY = new Color(0x983E60);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("uuuu 年 M 月", Locale.CHINA);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("M 月 d 日  EEEE", Locale.CHINA);
    private static final String[] WEEK = {"一", "二", "三", "四", "五", "六", "日"};
    private static final int LEFT = 70, STEP = 112;
    private StudioCalendarView() { }

    static void paint(StudioCanvas c, StudioCalendarPage calendar) {
        var selected = calendar.selected();
        c.title("研究日历", LEFT, 155, 32, INK);
        c.text(MONTH.format(selected), 232, 154, 26, HONEY);
        if (StudioCalendarPage.selectable(selected.minusMonths(1))) {
            c.button("calendar_prev", "上个月", 422, 120, 96, 44, false, false);
        }
        c.button("calendar_today", "回今天", 529, 120, 96, 44, true, false);
        if (StudioCalendarPage.selectable(selected.plusMonths(1))) {
            c.button("calendar_next", "下个月", 636, 120, 96, 44, false, false);
        }
        c.button("report_close", "收起", 757, 120, 96, 44, false, false);

        c.g.setColor(INK);
        c.g.fillRoundRect(LEFT, 184, 7 * STEP, 41, 16, 16);
        for (int i = 0; i < 7; i++) {
            centered(c, "周" + WEEK[i], LEFT + STEP * i + STEP / 2, 212, 20, i > 4 ? GOLD : PAPER);
        }
        LocalDate today = calendar.today();
        for (int i = 0; i < 42; i++) cell(c, calendar, i, today);
        c.g.setColor(EDGE);
        c.g.drawLine(LEFT, 659, 853, 659);
        legend(c, 92, Kind.TODO, "个人提醒");
        legend(c, 248, Kind.DONE, "已完成");
        legend(c, 384, Kind.REVISION, "返修截止");
        legend(c, 543, Kind.BIRTHDAY, "莱雯婷生日");
        c.g.setColor(HONEY);
        c.g.drawRoundRect(733, 681, 25, 24, 7, 7);
        c.text("今天", 771, 700, 19, HONEY);
        agenda(c, calendar, today);
    }

    private static void cell(StudioCanvas c, StudioCalendarPage calendar, int index, LocalDate today) {
        LocalDate date = calendar.cell(index);
        if (!StudioCalendarPage.selectable(date)) return;
        int x = LEFT + STEP * (index % 7), y = 231 + (index / 7) * 70;
        boolean selected = date.equals(calendar.selected()), current = date.equals(today);
        boolean outside = date.getMonth() != calendar.selected().getMonth(), weekend = index % 7 >= 5;
        String id = "calendar_cell_" + index;
        c.area(id, x, y, STEP, 70, false);
        c.g.setColor(selected ? GREEN : c.hovered(id) ? GOLD : outside ? QUIET : weekend ? new Color(0xFCE9CB) : PAPER);
        c.g.fillRoundRect(x + 2, y + 2, STEP - 5, 65, 14, 14);
        c.g.setColor(selected ? INK : outside ? new Color(0xE1DCCB) : new Color(0xE2CCA5));
        c.g.drawRoundRect(x + 2, y + 2, STEP - 5, 65, 14, 14);
        if (current) {
            c.g.setColor(selected ? GOLD : HONEY);
            c.g.drawRoundRect(x + 5, y + 5, STEP - 11, 59, 10, 10);
            c.text("今", x + 76, y + 26, 15, selected ? GOLD : HONEY);
        }
        Color numbers = selected ? PAPER : outside ? MUTED : weekend ? HONEY : INK;
        centered(c, Integer.toString(date.getDayOfMonth()), x + STEP / 2, y + 35, 24, numbers);
        var marks = EnumSet.noneOf(Kind.class);
        for (var item : calendar.on(date)) marks.add(item.kind());
        int dx = x + STEP / 2 - (marks.size() - 1) * 11;
        for (var mark : marks) {
            marker(c, dx, y + 51, mark, selected);
            dx += 22;
        }
    }

    private static void legend(StudioCanvas c, int x, Kind kind, String label) {
        marker(c, x, 693, kind, false);
        c.text(label, x + 19, 700, 19, INK);
    }

    private static void marker(StudioCanvas c, int x, int y, Kind kind, boolean selected) {
        switch (kind) {
            case TODO -> {
                c.g.setColor(selected ? GOLD : GREEN);
                c.g.fillOval(x - 6, y - 6, 12, 12);
            }
            case DONE -> {
                c.g.setColor(selected ? PAPER : MUTED);
                c.g.fillPolygon(new int[]{x-8,x-6,x-2,x+6,x+8,x-2},
                        new int[]{y,y-2,y+2,y-7,y-5,y+6}, 6);
            }
            case REVISION -> {
                c.g.setColor(selected ? new Color(0xFFA98F) : RED);
                c.g.fillPolygon(new int[]{x-7,x,x+7,x}, new int[]{y,y-7,y,y+7}, 4);
            }
            case BIRTHDAY -> centered(c, "π", x, y + 6, 21, selected ? new Color(0xFFC1DA) : BERRY);
        }
    }

    private static void agenda(StudioCanvas c, StudioCalendarPage calendar, LocalDate today) {
        c.g.setColor(new Color(18, 10, 6, 104));
        c.g.fillRoundRect(906, 100, 503, 652, 25, 25);
        c.g.setPaint(new GradientPaint(908, 118, PAPER, 1377, 723, new Color(0xF3E5C8)));
        c.g.fillRoundRect(902, 91, 503, 652, 25, 25);
        c.g.setColor(EDGE);
        c.g.drawRoundRect(909, 98, 489, 638, 20, 20);
        c.title(DAY.format(calendar.selected()), 936, 153, 26, INK);
        if (calendar.editable()) c.button("calendar_add", "＋ 添加提醒", 1220, 120, 150, 44, true, true);
        else c.disabledButton("添加提醒", 1220, 120, 150, 44);
        c.button("calendar_day", "当日议程", 935, 182, 131, 40, !calendar.all(), false);
        c.button("calendar_all", "全部日程", 1078, 182, 131, 40, calendar.all(), false);
        c.button("calendar_summary", "日程摘要", 1221, 182, 149, 40, false, false);
        var entries = calendar.entries();
        if (entries.isEmpty()) {
            centered(c, calendar.editable() ? "还没有安排" : "个人提醒未能读取", 1153, 390, 25, INK);
            centered(c, calendar.editable() ? "点「添加提醒」记下这一天的计划。" : "请核对本机日历档案，原文件已保留。",
                    1153, 436, 18, HONEY);
        }
        for (int row = 0; row < StudioCalendarPage.ROWS; row++) {
            int index = calendar.page() * StudioCalendarPage.ROWS + row;
            if (index >= entries.size()) break;
            entry(c, entries.get(index), row, calendar.all(), today);
        }

        String hint = calendar.all() ? "点日期跳到当天。摘要可核对期刊时区。" : "按本地时间显示。返修截止时间为只读。";
        if (calendar.unknown()) hint = "有待核对的返修截止日，见「全部日程」首项。";
        if (!calendar.editable()) hint = "个人提醒未能读取，请核对本机日历档案。";
        if (calendar.missingLedger()) hint = "返修截止未能读取，请核对投稿档案。";
        c.lines(hint, 936, 636, 437, 18, 1, HONEY);
        if (calendar.page() > 0) c.button("calendar_up", "上一页", 936, 659, 110, 44, false, false);
        centered(c, (calendar.page() + 1) + " / " + calendar.pages() + "  ·  " + entries.size() + " 项",
                1153, 688, 19, INK);
        if (calendar.page() + 1 < calendar.pages()) {
            c.button("calendar_down", "下一页", 1260, 659, 110, 44, false, false);
        }
    }

    private static void entry(StudioCanvas c, Entry entry, int row, boolean all, LocalDate today) {
        int y = 235 + row * 95;
        boolean jump = all && entry.date() != null;
        String id = "calendar_jump_" + row;
        c.g.setColor(c.hovered(id) ? GOLD : new Color(255, 255, 251, 160));
        c.g.fillRoundRect(932, y, 442, 88, 14, 14);
        marker(c, 952, y + 23, entry.kind(), false);
        boolean overdue = entry.date() != null && entry.date().isBefore(today)
                && (entry.kind() == Kind.TODO || entry.kind() == Kind.REVISION);
        String when = entry.time().isEmpty() ? "全天" : entry.time();
        if (entry.date() == null) when = "截止日待核对";
        else if (all) when = entry.date() + "   " + when + "  ›";
        else when += switch (entry.kind()) {
            case TODO -> "    个人提醒";
            case DONE -> "    已完成";
            case REVISION -> "    返修截止";
            case BIRTHDAY -> "    生日";
        };
        c.text(when + (overdue ? "   已过期" : ""), 970, y + 30, 17, overdue ? RED : HONEY);
        if (entry.reminder() != null) {
            c.button("calendar_note_" + row, "编辑", 1213, y + 6, 70, 34, false, true);
            c.button("calendar_toggle_" + row, entry.reminder().done() ? "恢复" : "完成",
                    1291, y + 6, 74, 34, !entry.reminder().done(), true);
        }
        if (jump) {
            c.area(id, 932, y, 278, 88, false);
        }
        c.lines(entry.title(), 948, y + 65, 408, 20, 1, entry.kind() == Kind.DONE ? MUTED : INK);
    }

    private static void centered(StudioCanvas c, String text, int center, int y, int size, Color ink) {
        c.text(text, center - c.width(text, size) / 2, y, size, ink);
    }
}
