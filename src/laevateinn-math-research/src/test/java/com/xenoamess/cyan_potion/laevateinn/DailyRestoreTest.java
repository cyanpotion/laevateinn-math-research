package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.TimeZone;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Simulate a local date rollover without adjusting the host clock or changing session state. */
@Isolated("Temporarily selects two adjacent local dates in this JVM")
final class DailyRestoreTest {
    @TempDir Path home;

    @Test void quietHoursAndResearchHoldSurviveOpeningTheNextDaysReminders() throws IOException {
        TimeZone original = TimeZone.getDefault();
        try {
            // First local hour is 22, then 02 the next day. Neither observation is close to midnight.
            int utcHour = LocalTime.now(ZoneOffset.UTC).getHour();
            int offset = utcHour < 12 ? -2 - utcHour : 22 - utcHour;
            TimeZone.setDefault(TimeZone.getTimeZone(ZoneOffset.ofHours(offset)));
            var day = LocalDate.now();
            var tomorrow = day.plusDays(1);
            var profile = home.resolve("profile");
            var options = new StudioRoomOptions().template().replace("安静时段=关", "安静时段=21:00-06:00");
            StudioRoomOptions.save(profile, options);
            String form = StudioCalendar.template(profile, day)
                    + day + " | 待办 | 对照旧图\n" + tomorrow + " | 待办 | 复查新引理\n"
                    + day + " | 完成 | 已结束的私人笔记\n";
            assertTrue(StudioCalendar.save(profile, day, form).startsWith("已保存"));

            ResearchRun paused;
            try (var session = new ResearchSession(home, profile, false)) {
                assertEquals("研究室已就绪。", session.message);
                press(session, "pool");
                session.execute("add_topic", JSON.createObjectNode().put("title", "Trees").put("question", "Count leaves."));
                press(session, "start");
                press(session, "paper_tools");
                press(session, "research_record");
                press(session, "pause");
                paused = session.notebook.run(session.paper.id()).orElseThrow();
                assertEquals(ResearchRun.Status.PAUSED, paused.status());
                press(session, "room");
                press(session, "more");
                assertFalse(session.options.greetings());
                var evening = calendar(session);
                assertTrue(evening.contains("今天    " + day));
                assertTrue(evening.contains("即将到来    " + tomorrow));
            }

            TimeZone.setDefault(TimeZone.getTimeZone(ZoneOffset.ofHours(offset + 4)));
            assertEquals(tomorrow, LocalDate.now());
            try (var reopened = new ResearchSession(home, profile, false)) {
                assertFalse(reopened.options.greetings());
                assertEquals("研究室已就绪。", reopened.message);
                press(reopened, "more");
                var morning = calendar(reopened);
                assertTrue(morning.contains("已过期    " + day));
                assertTrue(morning.contains("今天    " + tomorrow));
                assertEquals(1, morning.lines().filter(line -> line.contains("复查新引理")).count());
                assertEquals(morning, calendar(reopened));
                assertEquals(paused, reopened.notebook.run(paused.id()).orElseThrow());
                press(reopened, "room");
                press(reopened, "library");
                press(reopened, "book_0");
                assertEquals("PAUSED", reopened.state().path("status").asText());
                assertFalse(reopened.state().path("busy").asBoolean());
                press(reopened, "paper_tools");
                press(reopened, "research_record");
                press(reopened, "resume");
                assertEquals(paused.resume(), reopened.notebook.run(paused.id()).orElseThrow());
            }
        } finally {
            TimeZone.setDefault(original);
        }
    }

    private static String calendar(ResearchSession session) {
        press(session, "calendar");
        assertEquals(ResearchSession.Screen.REPORT, session.screen);
        assertFalse(session.state().toString().contains("新引理"));
        var result = session.report;
        assertFalse(result.contains("已结束的私人笔记"));
        assertTrue(result.contains("待办 2 项    已完成 1 项"));
        press(session, "report_close");
        assertEquals(ResearchSession.Screen.MORE, session.screen);
        return result;
    }

    private static void press(ResearchSession session, String id) {
        assertTrue(session.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }
}
