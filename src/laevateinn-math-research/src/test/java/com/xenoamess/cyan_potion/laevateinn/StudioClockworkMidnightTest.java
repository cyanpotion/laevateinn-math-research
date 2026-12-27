package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioClockworkMidnightTest {
    private static final LocalTime START = LocalTime.of(22, 30), END = LocalTime.of(5, 45);

    @Test void closingDailyPagesTwiceNeverOpensRoomSettings(@TempDir Path home) throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), true)) {
            var forms = new ArrayList<String>();
            s.editor = (title, content, accept) -> forms.add(title);
            s.execute("press", JSON.createObjectNode().put("id", "daily"));
            for (var page : List.of("calendar", "moment", "post")) {
                s.execute("press", JSON.createObjectNode().put("id", page));
                click(s, page.equals("post") ? "daily" : "report_close", 2);
                assertEquals(ResearchSession.Screen.DAILY, s.screen);
                assertTrue(forms.isEmpty(), page);
            }
            click(s, "room_options", 1);
            assertEquals(1, forms.size());
        }
    }

    private static void click(ResearchSession session, String id, int count) {
        var button = session.state().path("controls").valueStream()
                .filter(c -> c.path("id").asText().equals(id)).findFirst().orElseThrow();
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        for (int i = 0; i < count; i++) assertTrue(session.input("ui_click", point).path("ok").asBoolean());
    }

    @Test void musicHasItsOwnQuietNoticeEvenIfGreetingsAreDisabled() {
        var musicOnly = new StudioRoomOptions(true, true, false, START, END);
        var both = new StudioRoomOptions(true, true, true, START, END);
        assertEquals("按时问候已关闭", StudioClockwork.quietStatus(musicOnly, START.minusNanos(1), false));
        assertTrue(StudioClockwork.quietStatus(musicOnly, START, false).endsWith("音乐暂停至明天 05:45"));
        assertTrue(StudioClockwork.quietStatus(musicOnly, LocalTime.MIDNIGHT, false).endsWith("音乐暂停至今天 05:45"));
        assertTrue(StudioClockwork.quietStatus(both, END.minusNanos(1), false).endsWith("问候和音乐暂停至今天 05:45"));
        assertEquals("按时问候已关闭", StudioClockwork.quietStatus(musicOnly, END, false));
        for (var options : List.of(new StudioRoomOptions(true, true, true, START, END, 28, true),
                new StudioRoomOptions(true, true, false, START, END, 0, false))) {
            assertFalse(StudioClockwork.quietStatus(options, START, false).contains("音乐暂停至"));
        }
        assertFalse(StudioClockwork.quietStatus(both, START, true).contains("音乐暂停至"));
    }

    @Test void birthdayMarkOnlyAppearsOnTheLocalDayAndQuietTextFits(@TempDir Path home) throws IOException {
        var birthday = LocalDateTime.of(2028, 3, 14, 0, 0);
        var c = new StudioCanvas();
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.options = new StudioRoomOptions(true, true, true, START, END);
            var before = mark(c, s, birthday.minusNanos(1));
            var today = mark(c, s, birthday);
            assertFalse(Arrays.equals(before, today));
            assertArrayEquals(today, mark(c, s, birthday.plusDays(1).minusNanos(1)));
            assertArrayEquals(before, mark(c, s, birthday.plusDays(1)));
        }
    }

    private static int[] mark(StudioCanvas c, ResearchSession s, LocalDateTime now) {
        c.controls.clear();
        c.g = c.frame.createGraphics();
        try {
            c.g.setBackground(new java.awt.Color(0, true));
            c.g.clearRect(0, 0, c.frame.getWidth(), c.frame.getHeight());
            StudioClockwork.paint(c, s, now);
            var notice = StudioClockwork.quietStatus(s.options, now.toLocalTime(), false);
            assertTrue(434 + c.width(notice, 18) <= 840);
            return c.frame.getRGB(551, 214, 28, 26, null, 0, 28);
        } finally {
            c.g.dispose();
        }
    }
}
