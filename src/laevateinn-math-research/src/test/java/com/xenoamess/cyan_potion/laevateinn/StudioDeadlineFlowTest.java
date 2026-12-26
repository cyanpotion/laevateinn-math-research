package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioDeadlineFlowTest {
    private static final String JOURNAL = "Synthetic Graph Journal";
    private static final ZonedDateTime FIRST = ZonedDateTime.parse("2028-03-05T22:30-05:00[America/New_York]");
    private static final ZonedDateTime EXTENDED = FIRST.plusWeeks(2);
    private static final LocalDate DAY = LocalDate.of(2028, 3, 1);

    @TempDir Path home;

    private Path profile() {
        return home.resolve("profile");
    }

    private String form(String event) throws IOException {
        return StudioSubmissions.template(profile(), "paper")
                .replace("\n事件=", "\n事件=" + event);
    }

    private void register(String form) throws IOException {
        var result = StudioSubmissions.record(profile(), "paper", form);
        assertTrue(result.startsWith("已在本机登记"), result);
    }

    private void openRevision() throws IOException {
        register(form("投稿").replace("\n期刊=", "\n期刊=" + JOURNAL)
                .replace("\n版本=", "\n版本=1").replace("\n稿号=", "\n稿号=sample-private-number"));
        register(form("大修").replace("\n截止=", "\n截止=" + FIRST));
    }

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).get("ok").asBoolean(), id);
    }

    private static String calendar(ResearchSession room) {
        press(room, "calendar");
        assertEquals(ResearchSession.Screen.REPORT, room.screen);
        assertEquals("研究日历", room.reportTitle);
        String report = room.report;
        press(room, "report_close");
        assertEquals(ResearchSession.Screen.DAILY, room.screen);
        assertFalse(report.contains("sample-private"));
        assertFalse(report.contains("暂时无法读取"));
        return report;
    }

    private static void checkDeadline(String report, ZonedDateTime due) {
        assertTrue(report.contains(JOURNAL));
        assertEquals(1, report.lines().filter(line -> line.contains("返修截止（只读）")).count());
        assertTrue(report.lines().anyMatch(line -> line.contains("期刊时间") && line.contains(due.toString())));
        var local = due.withZoneSameInstant(ZoneId.systemDefault());
        assertTrue(report.lines().anyMatch(line -> line.contains("本地时间") && line.contains(local.toString())));
    }

    @Test void reopeningCalendarTracksAnExtensionAndKeepsItUntilWithdrawalIsConfirmed() throws IOException {
        try (var room = new ResearchSession(home, profile(), false)) {
            press(room, "daily");
            openRevision();
            checkDeadline(calendar(room), FIRST);
            register(form("延期").replace("\n截止=", "\n截止=" + EXTENDED));
            String changed = calendar(room);
            checkDeadline(changed, EXTENDED);
            assertFalse(changed.contains(FIRST.toString()));
            register(form("申请撤回"));
            assertTrue(StudioSubmissions.record(profile(), "paper", form("确认撤回")).startsWith("未登记"));
            checkDeadline(calendar(room), EXTENDED);
            register(form("确认撤回").replace("\n依据=", "\n依据=sample-private-receipt")
                    .replace("\n已核对=否", "\n已核对=是"));
            String closed = calendar(room);
            assertFalse(closed.contains(JOURNAL));
            assertFalse(closed.contains(EXTENDED.toString()));
            assertTrue(StudioSubmissions.report(profile(), "paper").contains("确认撤回"));
        }
    }

    @Test void reminderEditedAcrossAnExtensionCannotMoveOrCancelTheJournalDeadline() throws IOException {
        openRevision();
        String old = StudioCalendar.template(profile(), DAY);
        assertFalse(old.contains(JOURNAL));
        assertFalse(old.contains(FIRST.toString()));
        register(form("延期").replace("\n截止=", "\n截止=" + EXTENDED));
        var before = new SubmissionLedger(profile()).timelines();
        String row = "2028-03-05 22:30 | 待办 | 确认返修时间\n";
        assertTrue(StudioCalendar.save(profile(), DAY, old + row).startsWith("已保存"));
        String edited = StudioCalendar.template(profile(), DAY);
        assertTrue(StudioCalendar.save(profile(), DAY, edited + "截止=2028-04-01T10:00Z").startsWith("未保存"));
        assertEquals(edited, StudioCalendar.template(profile(), DAY));
        assertTrue(StudioCalendar.save(profile(), DAY, edited.replace(row, row.replace("待办", "完成")))
                .startsWith("已保存"));
        String report = StudioCalendar.report(profile(), DAY);
        assertTrue(report.contains("已完成 1 项"));
        checkDeadline(report, EXTENDED);
        assertEquals(before, new SubmissionLedger(profile()).timelines());

        register(form("修回").replace("\n版本=", "\n版本=2"));
        String submitted = StudioCalendar.report(profile(), DAY);
        assertFalse(submitted.contains(JOURNAL));
        assertTrue(submitted.contains("已完成 1 项"));
        var next = EXTENDED.plusWeeks(3);
        register(form("小修").replace("\n截止=", "\n截止=" + next));
        checkDeadline(StudioCalendar.report(profile(), DAY), next);
        assertTrue(StudioCalendar.save(profile(), DAY,
                StudioCalendar.template(profile(), DAY).replace(row.replace("待办", "完成"), "")).startsWith("已保存"));
        String cleared = StudioCalendar.report(profile(), DAY);
        assertTrue(cleared.contains("已完成 0 项"));
        checkDeadline(cleared, next);
    }
}
