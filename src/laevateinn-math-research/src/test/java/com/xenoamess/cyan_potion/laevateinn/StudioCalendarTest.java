package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudioCalendarTest {
    private static final LocalDate TODAY = LocalDate.of(2028, 2, 29);
    @TempDir Path profile;

    @Test
    void localRemindersSurviveReopeningAndCanBeRescheduledCompletedOrRemoved() throws IOException {
        String blank = StudioCalendar.template(profile, TODAY);
        assertTrue(StudioCalendar.report(profile, TODAY).contains("暂无待办"));
        assertFalse(Files.exists(profile.resolve("calendar.txt")));
        String input = blank + """
                2028-03-01 | 待办 | 对照新稿
                2028-02-29 08:45 ｜ 待办 ｜ 检查 |x| 的定义
                2028-02-28 | 待办 | 写图注
                """;
        assertTrue(StudioCalendar.save(profile, TODAY, input).contains("已保存"));
        String report = StudioCalendar.report(profile, TODAY);
        assertTrue(report.contains("今天    2028-02-29 08:45"));
        assertTrue(report.contains("已过期"));
        assertTrue(report.indexOf("写图注") < report.indexOf("检查 |x|"));
        assertTrue(report.indexOf("检查 |x|") < report.indexOf("对照新稿"));
        String edit = StudioCalendar.template(profile, TODAY).replace("2028-03-01 | 待办 | 对照新稿\n", "")
                .replace("2028-02-28", "2028-03-02").replace("待办 | 检查", "完成 | 检查");
        assertTrue(StudioCalendar.save(profile, TODAY, edit).contains("已保存"));
        String later = StudioCalendar.report(profile, TODAY.plusDays(2));
        assertTrue(later.contains("今天    2028-03-02"));
        assertTrue(later.contains("已完成 1 项"));
        assertFalse(later.contains("对照新稿"));
        assertFalse(later.contains("检查 |x|"));
        assertTrue(StudioCalendar.template(profile, TODAY).contains("完成 | 检查"));
    }

    @Test
    void staleWrongDayWrongProfileAndMalformedFormsCannotOverwriteSavedWork() throws IOException {
        String blank = StudioCalendar.template(profile, TODAY);
        String row = "2028-02-29 | 待办 | 验算\n";
        assertTrue(StudioCalendar.save(profile, TODAY, blank + row).startsWith("已保存"));
        String current = StudioCalendar.template(profile, TODAY);
        assertTrue(StudioCalendar.save(profile, TODAY, blank).startsWith("未保存"));
        assertTrue(StudioCalendar.save(profile, TODAY.plusDays(1), current).startsWith("未保存"));
        assertTrue(StudioCalendar.save(profile.resolve("elsewhere"), TODAY, current).startsWith("未保存"));
        for (String invalid : List.of("2027-02-29", "2028-02-29 25:00", "02/29/2028", "2028-02-30")) {
            assertTrue(StudioCalendar.save(profile, TODAY, current + invalid + " | 待办 | 验算").startsWith("未保存"));
        }
        assertTrue(StudioCalendar.save(profile, TODAY, current + row).startsWith("未保存"));
        assertEquals(current, StudioCalendar.template(profile, TODAY));
        Path file = Files.writeString(profile.resolve("calendar.txt"), "truncated");
        assertThrows(IOException.class, () -> StudioCalendar.save(profile, TODAY, current));
        assertEquals("truncated", Files.readString(file));
    }

    @Test
    void journalDeadlinesUseBothZonesAndNeverEnterThePersonalEditor() throws IOException {
        var ledger = new SubmissionLedger(profile);
        var registration = new Registration(UUID.randomUUID(), "paper1", "Example Journal", "Article");
        ledger.open(registration, new Event(UUID.randomUUID(), Type.SUBMITTED, null,
                new Delivery(1, "", ""), null, null, null));
        var due = ZonedDateTime.parse("2028-03-05T20:00:00-05:00[America/New_York]");
        ledger.record(registration.id(), new Event(UUID.randomUUID(), Type.MAJOR_REVISION, null, null,
                due, null, null));
        var before = ledger.timelines();
        String report = StudioCalendar.report(profile, TODAY);
        assertTrue(report.contains(due.toString()));
        assertTrue(report.contains(due.withZoneSameInstant(ZoneId.systemDefault()).toString()));
        String form = StudioCalendar.template(profile, TODAY);
        assertFalse(form.contains("Example Journal"));
        assertTrue(StudioCalendar.save(profile, TODAY, form + "2028-03-04 | 待办 | 检查修订稿").startsWith("已保存"));
        assertEquals(before, ledger.timelines());
    }

    @Test
    void activeRoundsSortByInstantAndOnlyTheEffectiveDeadlineCounts() throws IOException {
        var ledger = new SubmissionLedger(profile);
        var local = TODAY.atStartOfDay(ZoneId.systemDefault());
        var first = revision(ledger, "first", local.plusDays(2));
        var second = revision(ledger, "second", local.minusHours(1).withZoneSameInstant(ZoneId.of("Pacific/Kiritimati")));
        String report = StudioCalendar.report(profile, TODAY);
        assertTrue(report.contains("已过截止日 1 天"));
        assertTrue(report.contains("距截止日 2 天"));
        assertTrue(report.indexOf("论文 second") < report.indexOf("论文 first"));
        ledger.record(second, new Event(UUID.randomUUID(), Type.EXTENSION, null, null, local.plusHours(1), null, null));
        report = StudioCalendar.report(profile, TODAY);
        assertTrue(report.contains("截止日为今天"));
        assertFalse(report.contains("已过截止日"));
        ledger.record(first, new Event(UUID.randomUUID(), Type.RESUBMITTED, null,
                new Delivery(3, "", ""), null, null, null));
        assertFalse(StudioCalendar.report(profile, TODAY).contains("论文 first"));
        ledger.record(first, Event.decision(UUID.randomUUID(), Type.MINOR_REVISION, null, null));
        report = StudioCalendar.report(profile, TODAY);
        assertTrue(report.contains("论文 first  ·  第 3 版  ·  返修第 2 轮（小修）"));
        assertTrue(report.contains("截止时间未知"));
        assertFalse(report.contains("距截止日 2 天"));
    }

    @Test
    void newYearAndLeapDayKeepEachCurrentDeadlineAndLongReminderDiscoverable() throws IOException {
        var ledger = new SubmissionLedger(profile);
        var zone = ZoneId.systemDefault();
        var yearEnd = LocalDate.of(2027, 12, 31);
        var first = yearEnd.plusDays(1).atStartOfDay(zone);
        var leap = TODAY.atTime(16, 30).atZone(zone);
        var old = first.minusHours(12);
        String journal = "Journal " + "𝑥".repeat(980) + " Special Issue";
        var registration = new Registration(UUID.randomUUID(), "annual", journal, "Article");
        ledger.open(registration, new Event(UUID.randomUUID(), Type.SUBMITTED, null,
                new Delivery(1, "", ""), null, null, null));
        ledger.record(registration.id(), new Event(UUID.randomUUID(), Type.MAJOR_REVISION, null, null,
                old, null, null));
        ledger.record(registration.id(), new Event(UUID.randomUUID(), Type.EXTENSION, null, null,
                first, null, null));
        revision(ledger, "leap", leap);
        String note = "核对" + "𝑥".repeat(5_000) + "引理";
        String form = StudioCalendar.template(profile, yearEnd)
                + "2028-02-29 | 待办 | 复查结论\n2027-12-31 | 待办 | " + note + "\n";
        assertTrue(StudioCalendar.save(profile, yearEnd, form).startsWith("已保存"));
        String report = StudioCalendar.report(profile, yearEnd);
        assertEquals(2, report.lines().filter(l -> l.contains("返修截止（只读）")).count());
        for (var due : List.of(first, leap)) {
            assertEquals(1, report.lines().filter(line -> line.contains(due.toString())).count());
            assertTrue(report.lines().anyMatch(line -> line.contains(due.toString())
                    && line.contains("期刊时间") && line.contains("本地时间")));
        }
        assertFalse(report.contains(old.toString()));
        assertTrue(report.contains("距截止日 1 天"));
        assertTrue(report.contains("距截止日 60 天"));
        assertTrue(report.indexOf("今天    2027-12-31") < report.indexOf("即将到来    2028-02-29"));
        assertTrue(report.contains("复查结论"));
        assertTrue(report.contains("Special Issue") && report.contains("引理"));
        assertTrue(report.contains("全名见投稿记录") && report.contains("全文见编辑框"));
        assertTrue(report.length() < 1200);
        assertTrue(java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(report));
        assertTrue(StudioCalendar.template(profile, TODAY).contains(note));
        assertTrue(ledger.timelines().stream().anyMatch(t -> t.registration().journal().equals(journal)));
        String leapReport = StudioCalendar.report(profile, TODAY);
        assertTrue(leapReport.contains("截止日为今天"));
        assertTrue(leapReport.contains("今天    2028-02-29"));
    }

    @Test
    void calendarButtonStillShowsMissingDeadlineWhenPersonalFileIsDamaged() throws IOException {
        revision(new SubmissionLedger(profile), "sample", null);
        Path damaged = Files.writeString(profile.resolve("calendar.txt"), "broken");
        try (var session = new ResearchSession(profile.resolve("home"), profile, false)) {
            for (String id : List.of("daily", "calendar")) {
                assertTrue(session.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean());
            }
            assertEquals("研究日历", session.reportTitle);
            assertTrue(session.report.contains("论文 sample"));
            assertTrue(session.report.contains("截止时间未知，请核对期刊来信"));
            assertTrue(session.report.contains("个人提醒暂时无法读取"));
            assertFalse(session.report.contains("暂无待办"));
        }
        assertEquals("broken", Files.readString(damaged));
    }

    private static UUID revision(SubmissionLedger ledger, String paper, ZonedDateTime due) throws IOException {
        var registration = new Registration(UUID.randomUUID(), paper, "Journal", "Article");
        ledger.open(registration, new Event(UUID.randomUUID(), Type.SUBMITTED, null,
                new Delivery(1, "", ""), null, null, null));
        ledger.record(registration.id(), new Event(UUID.randomUUID(), Type.MAJOR_REVISION, null, null,
                due, null, null));
        return registration.id();
    }
}
