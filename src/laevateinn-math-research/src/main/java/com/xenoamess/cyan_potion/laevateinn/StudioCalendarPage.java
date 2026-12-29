package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.StudioCalendar.Book;
import com.xenoamess.cyan_potion.laevateinn.StudioCalendar.Reminder;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Timeline;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;

import java.io.IOException;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.MonthDay;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The selected date is a cursor, never a replacement for the local date used by the studio. */
final class StudioCalendarPage {
    static final int ROWS = 4;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final String GUIDE = "点一天看议程，左右键翻月，上下键或滚轮翻议程。提醒只保存在本机。";

    enum Kind { TODO, DONE, REVISION, BIRTHDAY }

    record Entry(Kind kind, LocalDate date, String time, String title, Reminder reminder) {
        static Entry deadline(Timeline revision) {
            String title = (revision.status() == Type.MAJOR_REVISION ? "大修" : "小修")
                    + " · " + revision.registration().journal() + " · " + revision.registration().paperId();
            if (revision.deadline() != null) {
                try {
                    var local = revision.deadline().withZoneSameInstant(ZoneId.systemDefault());
                    if (selectable(local.toLocalDate())) {
                        return new Entry(Kind.REVISION, local.toLocalDate(), TIME.format(local), title, null);
                    }
                } catch (DateTimeException outsideLocalRange) {
                    // The complete report still shows the original journal date.
                }
            }
            return new Entry(Kind.REVISION, null, "", title, null);
        }
    }

    private Book book;
    private final Map<LocalDate, List<Entry>> days = new HashMap<>();
    private final List<Entry> archive = new ArrayList<>();
    private LocalDate selected;
    private int preferredDay;
    private LocalDate first;
    private boolean all, summary;
    private int page;

    StudioCalendarPage(Book book) {
        index(book);
        select(book.opened());
    }

    static void open(ResearchSession s, boolean add) throws IOException {
        var book = StudioCalendar.load(s.profile, LocalDate.now());
        s.reportFromHere(book.report());
        s.reportTitle = "研究日历";
        s.calendar = new StudioCalendarPage(book);
        s.message = GUIDE;
        if (add) s.calendar.edit(s, null);
    }

    private void index(Book book) {
        this.book = book;
        archive.clear();
        days.clear();
        if (book.revisions() != null) {
            for (var revision : book.revisions()) archive.add(Entry.deadline(revision));
        }
        for (var item : book.reminders()) {
            archive.add(new Entry(item.done() ? Kind.DONE : Kind.TODO, item.date(), item.time(), item.note(), item));
        }
        archive.sort(Comparator.comparing(Entry::date, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(Entry::time));
        for (var entry : archive) {
            if (entry.date() != null) days.computeIfAbsent(entry.date(), _ -> new ArrayList<>()).add(entry);
        }
    }

    static boolean selectable(LocalDate date) { return date.getYear() >= 1 && date.getYear() <= 9999; }
    LocalDate today() { return book.opened(); }

    boolean clock(ResearchSession s, LocalDate date) {
        if (date.equals(today())) return false;
        if (!all && !s.formOpen() && selected.equals(today())) select(date);
        book = book.atDate(date);
        s.report = book.report();
        return true;
    }

    LocalDate selected() { return selected; }
    LocalDate cell(int index) { return first.plusDays(index); }
    boolean summary() { return summary; }
    boolean all() { return all; }
    boolean editable() { return book.editable(); }
    boolean unknown() { return !archive.isEmpty() && archive.getFirst().date() == null; }
    boolean missingLedger() { return book.revisions() == null; }
    int page() { return page; }
    int pages() { return Math.max(1, Math.ceilDiv(entries().size(), ROWS)); }
    List<Entry> entries() { return all ? archive : on(selected); }

    List<Entry> on(LocalDate date) {
        List<Entry> items = days.getOrDefault(date, List.of());
        if (!StudioCalendar.BIRTHDAY.equals(MonthDay.from(date))) return items;
        var birthday = new ArrayList<>(items);
        birthday.addFirst(new Entry(Kind.BIRTHDAY, date, "", "莱雯婷的生日，也是圆周率日。", null));
        return birthday;
    }

    void state(ObjectNode state) {
        state.put("calendarDate", selected.toString()).put("calendarFirst", first.toString())
                .put("calendarView", summary ? "summary" : all ? "all" : "day");
        if (!summary) state.put("calendarPage", page + 1).put("calendarPages", pages());
    }

    private void select(LocalDate date) {
        showMonth(date, date.getDayOfMonth());
    }

    private void showMonth(LocalDate month, int day) {
        if (!selectable(month)) return;
        // A short month only clips the displayed date. Keep the chosen day for the next turn.
        preferredDay = day;
        selected = month.withDayOfMonth(Math.min(day, month.lengthOfMonth()));
        first = month.withDayOfMonth(1).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        page = 0;
        all = false;
    }

    void scroll(int step) { page = Math.clamp(page + step, 0, pages() - 1); }

    boolean key(String key) {
        if (summary) return false;
        switch (key) {
            case "LEFT" -> showMonth(selected.minusMonths(1), preferredDay);
            case "RIGHT" -> showMonth(selected.plusMonths(1), preferredDay);
            case "UP" -> scroll(-1);
            case "DOWN" -> scroll(1);
            default -> { return false; }
        }
        return true;
    }

    void press(ResearchSession s, String id) throws IOException {
        switch (id) {
            case "calendar_prev" -> key("LEFT");
            case "calendar_next" -> key("RIGHT");
            case "calendar_today" -> {
                refresh(s);
                select(book.opened());
                s.message = GUIDE;
            }
            case "calendar_day" -> { all = false; page = 0; }
            case "calendar_all" -> { all = true; page = 0; }
            case "calendar_back" -> { summary = false; s.message = GUIDE; }
            case "calendar_summary" -> {
                summary = true;
                s.reportPage = 0;
                s.message = "按左右键翻阅原始日程摘要。点「返回月历」继续查看所选日期。";
            }
            case "calendar_up" -> scroll(-1);
            case "calendar_down" -> scroll(1);
            case "calendar_add" -> edit(s, null);
            default -> {
                int index = Integer.parseInt(id.substring(id.lastIndexOf('_') + 1));
                if (id.startsWith("calendar_cell_")) {
                    select(cell(index));
                    return;
                }
                Entry item = entries().get(page * ROWS + index);
                if (id.startsWith("calendar_jump_")) {
                    select(item.date());
                    page = entries().indexOf(item) / ROWS;
                } else if (id.startsWith("calendar_note_")) {
                    edit(s, item.reminder());
                } else if (id.startsWith("calendar_toggle_")) {
                    change(s, item.reminder(), item.reminder().toggle());
                } else throw new IllegalArgumentException();
            }
        }
    }

    private void edit(ResearchSession s, Reminder original) {
        if (!editable()) {
            s.message = "个人提醒未能读取，请核对本机日历档案。原文件已保留。";
            return;
        }
        LocalDate day = original == null ? selected : original.date();
        String initial = original == null ? "" : original.note()
                + (original.time().isEmpty() ? "" : "\n" + original.time());
        edit(s, original, day, initial, "");
    }

    private void edit(ResearchSession s, Reminder original, LocalDate day, String initial, String error) {
        Book owner = book;
        String title = (original == null ? "添加提醒" : "编辑提醒") + "  ·  " + error + day
                + "。第一行写内容。第二行可填时刻，如 09:30，留空为全天。"
                + (original == null ? "" : "移期可写 2028-03-14 09:30。清空全文并确认会删除这条提醒。");
        s.edit(title, initial, value -> {
            if (s.calendar != this || owner != book) {
                s.message = "未保存。日期或日历已变更，请重新打开提醒。";
                return;
            }
            Reminder next;
            try {
                next = original != null && value.isEmpty() ? null
                        : Reminder.fromEditor(day, original != null && original.done(), value);
            } catch (DateTimeException | IllegalArgumentException invalid) {
                s.message = "未保存。第一行写内容，第二行可填 09:30 或日期与时刻。";
                if (s.editor == s.approval) edit(s, original, day, value, "请检查内容和时刻。");
                return;
            }
            change(s, original, next);
        });
    }

    private void change(ResearchSession s, Reminder original, Reminder next) throws IOException {
        String result = book.replace(LocalDate.now(), original, next);
        refresh(s);
        s.message = result;
        if (next != null && result.startsWith("已保存")) {
            if (original == null || !original.date().equals(next.date())) {
                if (selected.equals(next.date())) all = false;
                else select(next.date());
            }
            var entries = entries();
            for (int i = 0; i < entries.size(); i++) {
                if (next.equals(entries.get(i).reminder())) {
                    page = i / ROWS;
                    break;
                }
            }
        }
    }

    private void refresh(ResearchSession s) throws IOException {
        index(StudioCalendar.load(s.profile, LocalDate.now()));
        s.report = book.report();
        scroll(0);
    }
}
