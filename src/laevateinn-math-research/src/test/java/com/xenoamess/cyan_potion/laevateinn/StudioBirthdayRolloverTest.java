package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioBirthdayRolloverTest {
    private static final LocalDate BIRTHDAY = LocalDate.of(2028, 3, 14);

    private static long midnight(LocalDate day) {
        return day.atStartOfDay(ZoneId.systemDefault()).toEpochSecond() / 60;
    }

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private static boolean birthdayButton(ResearchSession room) {
        return room.state().path("controls").valueStream()
                .anyMatch(control -> "story_birthday".equals(control.path("id").asText()));
    }

    @Test void openNotebookTracksMidnightWithoutCollectingMailOrInterruptingAnInsert(@TempDir Path home)
            throws IOException {
        var profile = home.resolve("profile");
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "story");
            room.refreshClock(midnight(BIRTHDAY) - 1);
            assertFalse(birthdayButton(room));
            room.refreshClock(midnight(BIRTHDAY));
            assertTrue(birthdayButton(room));
            long revision = room.revision();
            room.refreshClock(midnight(BIRTHDAY) + 1);
            assertEquals(revision, room.revision());

            press(room, "story_birthday");
            press(room, "story_next");
            var page = room.state().path("story");
            room.refreshClock(midnight(BIRTHDAY.plusDays(1)));
            assertEquals(page, room.state().path("story"));
            press(room, "story_menu");
            assertFalse(birthdayButton(room));
            assertThrows(IllegalArgumentException.class, () -> press(room, "story_birthday"));
            room.refreshClock(midnight(BIRTHDAY));
            assertTrue(birthdayButton(room));
            room.refreshClock(midnight(BIRTHDAY) - 1);
            assertFalse(birthdayButton(room));
            assertFalse(Files.exists(profile.resolve("studio/post.json")));
        }
    }

    @Test void archivedBirthdayRemainsReplayableAfterMidnight(@TempDir Path home) throws IOException {
        var profile = home.resolve("profile");
        StudioPost.letters(profile, BIRTHDAY, 0);
        var file = profile.resolve("studio/post.json");
        var original = Files.readAllBytes(file);
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "story");
            room.refreshClock(midnight(BIRTHDAY));
            room.refreshClock(midnight(BIRTHDAY.plusDays(1)));
            assertTrue(birthdayButton(room));
            press(room, "story_birthday");
            press(room, "story_skip");
            assertArrayEquals(original, Files.readAllBytes(file));
        }
    }
}
