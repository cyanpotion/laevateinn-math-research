package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.story.StoryBook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioStoryKeyboardTest {
    @TempDir Path profile;

    // A restored notebook with two nonconsecutive inserts and no live research collection.
    private Path notebook(int completed) throws IOException {
        StudioRoomOptions.save(profile, "触碰=关\n动态光照=关\n按时问候=关");
        var saved = JSON.createObjectNode().put("schema", 1).put("offeredOn", "");
        saved.putObject("bookmark").put("page", 0).put("choice", -1);
        var read = saved.putArray("read");
        for (var chapter : StoryBook.chapters().subList(0, completed)) {
            read.addObject().put("chapter", chapter.id()).put("day", "2026-01-01").put("skipped", true);
        }
        saved.putArray("kept").add(StoryBook.moments().get(0).id()).add(StoryBook.moments().get(2).id());
        var file = Files.createDirectories(profile.resolve("story")).resolve("notebook.json");
        return Files.write(file, JSON.writeValueAsBytes(saved));
    }

    private static void press(ResearchSession s, String id) {
        s.execute("press", JSON.createObjectNode().put("id", id));
    }

    private static void keys(ResearchSession s, String... names) {
        for (String key : names) s.execute("ui_key", JSON.createObjectNode().put("key", key));
    }

    private static JsonNode progress(ResearchSession s) {
        var state = s.state();
        assertEquals("STORY", state.path("screen").asText());
        String metadata = state.toString();
        Stream.concat(StoryBook.chapters().stream(), StoryBook.moments().stream()).forEach(scene -> {
            assertFalse(metadata.contains(scene.title()));
            for (var page : scene.pages()) {
                assertFalse(metadata.contains(page.text()));
                for (var choice : page.choices()) assertFalse(metadata.contains(choice.reply()));
            }
        });
        return state.path("story");
    }

    private static void readToLast(ResearchSession s, StoryBook.Chapter scene) {
        for (int i = 0; i < scene.pages().size(); i++) {
            var before = progress(s);
            assertEquals(i + 1, before.path("line").asInt());
            var choices = scene.pages().get(i).choices();
            if (!choices.isEmpty()) {
                keys(s, "ENTER", "SPACE", "TAB", "RIGHT");
                assertEquals(before, progress(s));
                press(s, "story_choose_" + choices.size());
                assertTrue(progress(s).path("reply").asBoolean());
            }
            if (i + 1 < scene.pages().size()) keys(s, i % 2 == 0 ? "SPACE" : "ENTER");
        }
    }

    @Test void sparseSavedInsertsAndLockedChaptersStaySeparateDuringKeyboardReplay() throws IOException {
        var file = notebook(1);
        var saved = Files.readAllBytes(file);
        try (var s = new ResearchSession(profile.resolve("home"), profile, false)) {
            press(s, "story");
            var index = progress(s);
            for (String id : List.of("story_saved_2", "story_moment", "story_chapter_3")) {
                assertFalse(s.state().path("controls").toString().contains(id));
                assertThrows(IllegalArgumentException.class, () -> press(s, id));
                assertEquals(index, progress(s));
            }
            for (int slot : List.of(1, 3)) {
                press(s, "story_saved_" + slot);
                assertEquals(0, progress(s).path("chapter").asInt());
                readToLast(s, StoryBook.moments().get(slot - 1));
                keys(s, "ENTER", "SPACE");
                assertEquals(index, progress(s));
            }
            assertArrayEquals(saved, Files.readAllBytes(file));
        }
    }

    @Test void keyboardCanExploreAndLeaveTheOverlayWithoutCopyingAQuestionOrRestartingTheEnding() throws IOException {
        var file = notebook(StoryBook.chapters().size());
        var saved = Files.readAllBytes(file);
        try (var s = new ResearchSession(profile.resolve("home"), profile, false)) {
            press(s, "story");
            press(s, "story_chapter_7");
            readToLast(s, StoryBook.chapters().get(6));
            var last = progress(s);
            press(s, "story_experiment");
            int[] first = s.render().getRGB(106, 165, 560, 320, null, 0, 560);
            keys(s, "LEFT");
            assertFalse(Arrays.equals(first, s.render().getRGB(106, 165, 560, 320, null, 0, 560)));
            keys(s, "RIGHT");
            assertArrayEquals(first, s.render().getRGB(106, 165, 560, 320, null, 0, 560));
            keys(s, "ESCAPE");
            assertEquals(last, progress(s));
            press(s, "story_question");
            keys(s, "ENTER", "SPACE", "CTRL+V", "F2");
            assertEquals("QUESTION", progress(s).path("view").asText());
            assertEquals(0, s.state().path("cards").asInt());
            keys(s, "ESCAPE");
            assertEquals(last, progress(s));
            keys(s, "ENTER");
            press(s, "story_chapter_9");
            readToLast(s, StoryBook.chapters().getLast());
            keys(s, "SPACE", "SPACE", "ENTER");
            assertEquals("END", progress(s).path("view").asText());
            keys(s, "ESCAPE");
            assertEquals("INDEX", progress(s).path("view").asText());
            keys(s, "ESCAPE");
            assertFalse(s.state().has("story"));
            assertArrayEquals(saved, Files.readAllBytes(file));
        }
    }
}
