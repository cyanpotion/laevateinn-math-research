package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioStoryReplayTest {
    @TempDir Path profile;

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private static void doubleClick(ResearchSession room, String id, int dx, int dy) {
        for (var control : room.state().path("controls")) {
            if (!id.equals(control.path("id").asText())) continue;
            var point = JSON.createObjectNode().put("x", control.path("x").asInt() + dx)
                    .put("y", control.path("y").asInt() + dy);
            for (int i = 0; i < 2; i++) assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
            return;
        }
        fail("Missing control " + id);
    }

    @Test void skippingNearTheRightEdgeDoesNotTurnTheSeasonDial() throws IOException {
        try (var room = new ResearchSession(profile.resolve("home"), profile, false)) {
            press(room, "more");
            press(room, "prologue");
            doubleClick(room, "prologue_skip", 60, 0);
            assertEquals("ROOM", room.state().path("screen").asText());
            assertFalse(room.state().path("seasonPreview").asBoolean());
        }
    }

    @Test void closingTheIndexDoesNotOpenRoomSettings() throws IOException {
        try (var room = new ResearchSession(profile.resolve("home"), profile, false)) {
            press(room, "story");
            doubleClick(room, "room", 0, 0);
            assertEquals("ROOM", room.state().path("screen").asText());
        }
    }

    @Test void deferringAReplyAndSkippingAReplayLeaveTheFirstReadingIntact() throws IOException {
        try (var room = new ResearchSession(profile.resolve("home"), profile, false)) {
            press(room, "story");
            press(room, "story_chapter_1");
            press(room, "story_skip");
            press(room, "story_chapter_2");
            while (!room.story.shortcut("SPACE").isEmpty()) press(room, "story_next");
            press(room, "story_choose_2");
            var reply = room.state().path("story");
            assertTrue(reply.path("reply").asBoolean());
            doubleClick(room, "story_menu", 0, 0);
            assertEquals("INDEX", room.state().path("story").path("view").asText());
            press(room, "story_chapter_1");
            press(room, "story_next");
            doubleClick(room, "story_skip", 0, 0);
            press(room, "room");
            press(room, "story");
            press(room, "story_chapter_2");
            assertEquals(reply, room.state().path("story"));
        }
    }

    @Test void closingTheLastSavedMomentDoesNotReopenIt() throws IOException {
        Path file = Files.createDirectories(profile.resolve("story")).resolve("notebook.json");
        Files.writeString(file, """
                {"schema":1,"read":[],"bookmark":{"page":0,"choice":-1},
                 "offeredOn":"","kept":["sugar","notes","gate"]}
                """);
        try (var room = new ResearchSession(profile.resolve("home"), profile, false)) {
            press(room, "story");
            press(room, "story_saved_3");
            press(room, "story_next");
            press(room, "story_next");
            press(room, "story_choose_1");
            press(room, "story_next");
            press(room, "story_next");
            doubleClick(room, "story_next", 0, 16);
            assertEquals("INDEX", room.state().path("story").path("view").asText());
        }
    }

    @Test void failedReopenCannotLeaveAPageWithoutASceneAndRepairRestoresItsBookmark() throws IOException {
        var story = new StudioStory(profile);
        story.open(0, 0, false);
        story.press("story_chapter_1");
        story.press("story_next");
        var position = story.state();
        Path file = profile.resolve("story/notebook.json");
        var saved = Files.readAllBytes(file);
        Files.writeString(file, "{");
        assertThrows(IOException.class, () -> story.open(0, 0, false));
        assertEquals("INDEX", story.state().get("view"));
        assertEquals("", story.shortcut("SPACE"));
        assertEquals("room", story.shortcut("ESCAPE"));
        assertEquals("{", Files.readString(file));
        Files.write(file, saved);
        story.open(0, 0, false);
        story.press("story_chapter_1");
        assertEquals(position, story.state());
    }

    @Test void rejectedCareerSnapshotLeavesTheCurrentPageReadable() throws IOException {
        var story = new StudioStory(profile);
        story.open(0, 0, false);
        story.press("story_chapter_1");
        var position = story.state();
        assertThrows(IllegalArgumentException.class, () -> story.open(Double.NaN, 0, false));
        assertEquals(position, story.state());
        story.press(story.shortcut("SPACE"));
        assertEquals(2, story.state().get("line"));
    }
}
