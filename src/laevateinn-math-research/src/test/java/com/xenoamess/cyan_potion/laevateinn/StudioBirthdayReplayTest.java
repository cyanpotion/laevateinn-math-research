package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioBirthdayReplayTest {
    @TempDir Path home;

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    @Test void theLocalDayNeedsNoPapersOrMailAndReadingEligibilityNeverDelivers() throws IOException {
        var profile = home.resolve("profile");
        var birthday = LocalDate.of(2028, 3, 14);
        assertFalse(StudioPost.birthdayAvailable(profile, birthday.minusDays(1)));
        assertTrue(StudioPost.birthdayAvailable(profile, birthday));
        assertFalse(StudioPost.birthdayAvailable(profile, birthday.plusDays(1)));
        assertFalse(Files.exists(profile));
        StudioPost.letters(profile, birthday.minusDays(1), 0);
        assertFalse(StudioPost.birthdayAvailable(profile, birthday.plusDays(1)));
        StudioPost.letters(profile, birthday.plusDays(1), 0);
        assertTrue(StudioPost.birthdayAvailable(profile, birthday.plusYears(3).plusDays(1)));
        var inbox = profile.resolve("studio/post.json");
        Files.writeString(inbox, "birthday-2028");
        assertFalse(StudioPost.birthdayAvailable(profile, birthday.plusDays(2)));
        assertEquals("birthday-2028", Files.readString(inbox));
    }

    @Test void deliveredCardOpensAReplayWithoutChangingTheMainBookmarkOrDeliveringAgain() throws IOException {
        var profile = home.resolve("profile");
        var birthday = LocalDate.of(LocalDate.now().getYear() - 1, 3, 14);
        StudioPost.letters(profile, birthday, 0);
        var file = profile.resolve("studio/post.json");
        var original = Files.readAllBytes(file);
        var options = StudioRoomOptions.save(profile, new StudioRoomOptions().template()
                .replace("静音=关", "静音=开").replace("按时问候=开", "按时问候=关"));
        var notebook = profile.resolve("story/notebook.json");
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "story");
            press(room, "story_chapter_1");
            press(room, "story_next");
            var position = room.state().path("story");
            press(room, "story_menu");
            var saved = Files.readAllBytes(notebook);
            var button = room.state().path("controls").valueStream()
                    .filter(item -> item.path("id").asText().equals("story_birthday")).findFirst().orElseThrow();
            assertFalse(button.path("nativeOnly").asBoolean());
            assertTrue(room.execute("ui_click", JSON.createObjectNode()
                    .put("x", button.get("x").asInt()).put("y", button.get("y").asInt())).path("ok").asBoolean());
            assertEquals(1, room.state().path("story").path("line").asInt());
            press(room, "story_skip");
            assertEquals("INDEX", room.state().path("story").path("view").asText());
            for (int choice = 1; choice <= 3; choice++) {
                press(room, "story_birthday");
                for (int i = 0; i < StudioBirthday.PAGE.pages().size(); i++) {
                    if (!StudioBirthday.PAGE.pages().get(i).choices().isEmpty()) {
                        press(room, "story_choose_" + choice);
                        assertTrue(room.state().path("story").path("reply").asBoolean());
                    }
                    press(room, "story_next");
                }
                assertEquals("INDEX", room.state().path("story").path("view").asText());
            }
            assertArrayEquals(saved, Files.readAllBytes(notebook));
            press(room, "story_chapter_1");
            assertEquals(position, room.state().path("story"));
            assertEquals(0, room.career.completed());
            assertEquals(0, room.career.affection());
        }
        try (var reopened = new ResearchSession(home, profile, false)) {
            press(reopened, "story");
            press(reopened, "story_birthday");
            reopened.execute("ui_key", JSON.createObjectNode().put("key", "ESCAPE"));
            assertEquals("INDEX", reopened.state().path("story").path("view").asText());
            assertThrows(IllegalArgumentException.class, () -> press(reopened, "story_chapter_2"));
            assertEquals(options, reopened.options);
        }
        assertArrayEquals(original, Files.readAllBytes(file));
    }
}
