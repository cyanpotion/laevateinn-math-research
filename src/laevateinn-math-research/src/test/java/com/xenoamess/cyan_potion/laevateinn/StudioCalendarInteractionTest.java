package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

/** Exercises the MCP target and the desktop-only input route in the same isolated, headless room. */
class StudioCalendarInteractionTest {
    @TempDir Path home;
    private Path profile() { return home.resolve("profile"); }

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private static void key(ResearchSession room, String key) {
        assertTrue(room.execute("ui_key", JSON.createObjectNode().put("key", key)).path("ok").asBoolean(), key);
    }

    private static JsonNode control(ResearchSession room, String id) {
        return room.state().path("controls").valueStream().filter(b -> id.equals(b.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id));
    }

    private static void click(ResearchSession room, String id, boolean desktop) {
        var button = control(room, id);
        assertEquals(desktop, button.path("nativeOnly").asBoolean(), id);
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        if (desktop) assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
        assertTrue((desktop ? room.input("ui_click", point) : room.execute("ui_click", point)).path("ok").asBoolean(), id);
    }

    @Test void sixMondayWeeksIncludeNextMonthAndKeepTheirCursorAfterTheSummary() throws Exception {
        try (var room = new ResearchSession(home, profile(), false)) {
            press(room, "daily");
            press(room, "calendar");
            var state = room.state();
            assertEquals("REPORT", state.path("screen").asText());
            LocalDate first = LocalDate.parse(state.path("calendarFirst").asText());
            LocalDate today = LocalDate.now();
            assertEquals(DayOfWeek.MONDAY, first.getDayOfWeek());
            assertTrue(first.getDayOfMonth() == 1 || first.getMonth() != today.getMonth());
            assertEquals(42, state.path("controls").valueStream()
                    .filter(b -> b.path("id").asText().startsWith("calendar_cell_")).count());
            var image = ImageIO.read(new ByteArrayInputStream(room.screenshot()));
            var chosen = control(room, "calendar_cell_" + (today.toEpochDay() - first.toEpochDay()));
            var corner = control(room, "calendar_cell_41");
            assertTrue(corner.path("x").asInt() > chosen.path("x").asInt()
                    || corner.path("y").asInt() > chosen.path("y").asInt());
            assertNotEquals(image.getRGB(chosen.path("x").asInt() - 30, chosen.path("y").asInt()),
                    image.getRGB(corner.path("x").asInt() - 30, corner.path("y").asInt()));
            click(room, "calendar_cell_41", false);
            assertEquals(first.plusDays(41).toString(), room.state().path("calendarDate").asText());
            key(room, "RIGHT");
            assertEquals(first.plusDays(41).plusMonths(1), room.calendar.selected());
            key(room, "LEFT");
            press(room, "calendar_summary");
            assertEquals("summary", room.state().path("calendarView").asText());
            press(room, "calendar_back");
            assertEquals(first.plusDays(41), room.calendar.selected());
            press(room, "calendar_today");
            assertEquals(today, room.calendar.selected());
            key(room, "ESCAPE");
            assertEquals(ResearchSession.Screen.DAILY, room.screen);
            press(room, "moment");
            assertFalse(room.state().has("calendarDate"));
        }
    }

    @Test void browsingThroughFebruaryKeepsTheChosenDayUntilAnotherDayIsPicked() throws Exception {
        var december = LocalDate.of(2027, 12, 31);
        var leap = LocalDate.of(2028, 2, 29);
        String form = StudioCalendar.template(profile(), december) + december + " | 待办 | 年末整理\n";
        assertTrue(StudioCalendar.save(profile(), december, form).startsWith("已保存"));
        try (var room = new ResearchSession(home, profile(), false)) {
            room.nativeEditor();
            press(room, "daily");
            press(room, "calendar");
            press(room, "calendar_all");
            press(room, "calendar_jump_0");
            key(room, "RIGHT");
            assertEquals(december.plusMonths(1), room.calendar.selected());
            press(room, "calendar_next");
            assertEquals(leap, room.calendar.selected());
            click(room, "calendar_add", true);
            room.chatText("二月复核\n23:50");
            click(room, "form_confirm", true);
            key(room, "RIGHT");
            assertEquals(december.plusMonths(3), room.calendar.selected());
            press(room, "calendar_prev");
            click(room, "calendar_note_0", true);
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            room.chatText("二月复核\n23:55");
            click(room, "form_confirm", true);
            key(room, "LEFT");
            assertEquals(december.plusMonths(1), room.calendar.selected());
            press(room, "calendar_next");
            press(room, "calendar_cell_" + (leap.toEpochDay() - room.calendar.cell(0).toEpochDay()));
            press(room, "calendar_next");
            assertEquals(leap.plusMonths(1), room.calendar.selected());
        }
        try (var room = new ResearchSession(home, profile(), false)) {
            press(room, "daily");
            press(room, "calendar");
            press(room, "calendar_all");
            press(room, "calendar_jump_1");
            assertEquals(leap, room.calendar.selected());
            assertEquals("23:55", room.calendar.entries().getFirst().time());
        }
    }

    @Test void desktopFormAndToggleAffectOnlyTheChosenReminderAndSurviveReopening() throws Exception {
        try (var room = new ResearchSession(home, profile(), false)) {
            room.nativeEditor();
            press(room, "daily");
            press(room, "calendar");
            click(room, "calendar_cell_41", false);
            var day = room.calendar.selected();
            click(room, "calendar_add", true);
            room.chatText("核对 |x| 和 |y|\n09：15");
            click(room, "form_confirm", true);
            assertEquals(List.of(new StudioCalendar.Reminder(day, day + " 09:15", false, "核对 |x| 和 |y|")),
                    StudioCalendar.load(profile(), LocalDate.now()).reminders());
            assertFalse(room.state().toString().contains("核对"));
            press(room, "calendar_all");
            click(room, "calendar_toggle_0", true);
            assertTrue(room.report.contains("已完成 1 项"));
            press(room, "report_close");
            press(room, "calendar");
            press(room, "calendar_all");
            click(room, "calendar_jump_0", false);
            assertEquals(day, room.calendar.selected());
            assertTrue(room.calendar.entries().getLast().reminder().done());
            int row = room.calendar.entries().size() - 1;
            click(room, "calendar_toggle_" + row, true);
            click(room, "calendar_note_" + row, true);
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            room.chatText("调整证明\n2028-02-29 14:45");
            click(room, "form_confirm", true);
            assertEquals(LocalDate.of(2028, 2, 29), room.calendar.selected());
            assertTrue(room.report.contains("2028-02-29 14:45"));
            assertFalse(room.report.contains("核对 |x|"));
            click(room, "calendar_note_0", true);
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            room.chatKey(GLFW_KEY_BACKSPACE, 0);
            click(room, "form_confirm", true);
            assertTrue(StudioCalendar.load(profile(), LocalDate.now()).reminders().isEmpty());
        }
    }

    @Test void wheelAndArrowsPageWithinOneDayAndArchiveJumpsToTheExactItem() throws Exception {
        var day = LocalDate.of(2028, 3, 14);
        var form = new StringBuilder(StudioCalendar.template(profile(), day));
        for (int i = 0; i < 12; i++) form.append(day).append(" | 待办 | 检查第 ").append(i).append(" 题\n");
        assertTrue(StudioCalendar.save(profile(), day, form.toString()).startsWith("已保存"));
        try (var room = new ResearchSession(home, profile(), false)) {
            press(room, "daily");
            press(room, "calendar");
            press(room, "calendar_all");
            key(room, "DOWN");
            assertEquals(2, room.state().path("calendarPage").asInt());
            press(room, "calendar_down");
            press(room, "calendar_jump_3");
            assertEquals(day, room.calendar.selected());
            assertEquals(StudioCalendarPage.Kind.BIRTHDAY, room.calendar.entries().getFirst().kind());
            assertEquals(4, room.state().path("calendarPage").asInt());
            assertEquals(4, room.state().path("calendarPages").asInt());
            room.chatWheel(-1);
            assertEquals(4, room.state().path("calendarPage").asInt());
            room.chatWheel(1);
            assertEquals(3, room.state().path("calendarPage").asInt());
            key(room, "UP");
            press(room, "calendar_up");
            assertEquals(1, room.state().path("calendarPage").asInt());
            assertFalse(Files.exists(profile().resolve("studio/post.json")));
        }
    }

    @Test void damagedRemindersDoNotHideUndatedOrLocalTimeRevisionEntries() throws Exception {
        var ledger = new SubmissionLedger(profile());
        var due = LocalDate.of(2028, 2, 29).atTime(0, 15).atZone(ZoneOffset.ofHours(14));
        revision(ledger, "letter", null);
        revision(ledger, "due", due);
        var damaged = Files.writeString(profile().resolve("calendar.txt"), "broken");
        try (var room = new ResearchSession(home, profile(), false)) {
            press(room, "daily");
            press(room, "calendar");
            press(room, "calendar_all");
            assertFalse(room.calendar.editable());
            assertTrue(room.calendar.unknown());
            assertTrue(room.calendar.entries().getFirst().title().contains("letter"));
            assertFalse(room.state().path("controls").valueStream().anyMatch(c ->
                    c.path("id").asText().matches("calendar_(add|toggle_.*|note_.*|jump_0)")));
            press(room, "calendar_jump_1");
            assertEquals(due.withZoneSameInstant(ZoneId.systemDefault()).toLocalDate(), room.calendar.selected());
            assertEquals(StudioCalendarPage.Kind.REVISION, room.calendar.entries().getFirst().kind());
            assertEquals("broken", Files.readString(damaged));
        }
    }

    private static void revision(SubmissionLedger ledger, String paper, ZonedDateTime deadline) throws IOException {
        var registration = new Registration(UUID.randomUUID(), paper, "Journal", "Article");
        ledger.open(registration, new Event(UUID.randomUUID(), Type.SUBMITTED, null,
                new Delivery(1, "", ""), null, null, null));
        ledger.record(registration.id(), new Event(UUID.randomUUID(), Type.MINOR_REVISION, null, null,
                deadline, null, null));
    }

    @Test void quickAddNeverExposesBindingAndDoesNotOverwriteAnotherWindow() throws Exception {
        try (var room = new ResearchSession(home, profile(), false)) {
            var today = LocalDate.now();
            room.editor = (title, initial, submit) -> {
                assertTrue(title.contains(today.toString()));
                assertEquals("", initial);
                try {
                    var form = StudioCalendar.template(profile(), today) + today + " | 待办 | 另一窗口\n";
                    assertTrue(StudioCalendar.save(profile(), today, form).startsWith("已保存"));
                } catch (IOException e) {
                    throw new AssertionError(e);
                }
                submit.accept("这份修改已过时");
            };
            press(room, "daily");
            click(room, "calendar_edit", true);
            assertTrue(room.message.startsWith("未保存"));
            assertTrue(room.report.contains("另一窗口"));
            assertFalse(room.report.contains("这份修改已过时"));
        }
    }

    @Test void midnightPreservesTheOpenDraftButRefusesItsStaleConfirmation() throws Exception {
        try (var room = new ResearchSession(home, profile(), false)) {
            room.nativeEditor();
            press(room, "daily");
            click(room, "calendar_edit", true);
            room.chatText("核对原稿\n25:00");
            click(room, "form_confirm", true);
            assertTrue(room.formOpen());
            assertFalse(Files.exists(profile().resolve("calendar.txt")));
            var day = room.calendar.selected();
            var midnight = day.plusDays(1).atStartOfDay(ZoneId.systemDefault());
            room.refreshClock(midnight.toEpochSecond() / 60);
            assertTrue(room.formOpen());
            assertEquals(day, room.calendar.selected());
            assertEquals(day.plusDays(1), room.calendar.today());
            assertTrue(room.report.contains(day.plusDays(1).toString()));
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            room.chatText("核对原稿\n15:00");
            click(room, "form_confirm", true);
            assertFalse(room.formOpen());
            assertTrue(room.message.startsWith("未保存"));
            assertFalse(Files.exists(profile().resolve("calendar.txt")));
        }
    }
}
