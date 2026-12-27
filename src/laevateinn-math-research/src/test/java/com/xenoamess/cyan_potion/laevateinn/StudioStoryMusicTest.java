package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.story.StoryBook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioStoryMusicTest {
    @TempDir Path profile;

    private StudioStory openCentenary() throws IOException {
        var story = new StudioStory(profile);
        story.open(100, 100, false);
        for (int chapter = 1; chapter < 8; chapter++) {
            story.press("story_chapter_" + chapter);
            story.press("story_skip");
            assertNull(story.music());
        }
        story.press("story_chapter_8");
        return story;
    }

    private static void readToLast(StudioStory story, int chapter) throws IOException {
        var pages = StoryBook.chapters().get(chapter - 1).pages();
        for (int i = 0; i < pages.size(); i++) {
            if (!pages.get(i).choices().isEmpty()) story.press("story_choose_1");
            if (i + 1 < pages.size()) story.press("story_next");
            if (chapter == 9) assertSame(StudioMusic.STORY_QUIET, story.music());
            else assertNull(story.music());
        }
    }

    private static boolean canSkipMusic(StudioStory story) throws IOException {
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            story.paint(canvas, true);
            return canvas.find("story_music_skip") != null;
        } finally {
            canvas.g.dispose();
        }
    }

    @Test void onlyFinishingTheFinalLineStartsMusicAndSkippingMusicPreservesTheEnding() throws Exception {
        var story = openCentenary();
        readToLast(story, 8);
        story.press("story_next");
        var centenary = story.music();
        assertNotNull(centenary);
        assertTrue(canSkipMusic(story));
        story.press("story_chapter_9");
        assertSame(StudioMusic.STORY_QUIET, story.music());
        readToLast(story, 9);
        assertFalse(canSkipMusic(story));
        story.press("story_next");
        var ending = story.music();
        assertNotNull(ending);
        assertNotSame(centenary, ending);
        assertTrue(canSkipMusic(story));
        assertSame(ending, story.music());

        var state = story.state();
        var file = profile.resolve("story/notebook.json");
        var saved = Files.readAllBytes(file);
        story.press("story_music_skip");
        assertEquals(state, story.state());
        assertNull(story.music());
        assertFalse(canSkipMusic(story));
        story.press("story_menu");
        story.press("story_chapter_9");
        readToLast(story, 9);
        story.press("story_next");
        assertNotNull(story.music());
        assertNotSame(ending, story.music());
        story.press("story_menu");
        assertNull(story.music());
        assertArrayEquals(saved, Files.readAllBytes(file));
    }

    @Test void skippingChaptersOrFailingToSaveTheFinalLineCannotStartATheme() throws Exception {
        var story = openCentenary();
        story.press("story_skip");
        assertNull(story.music());
        story.press("story_chapter_9");
        readToLast(story, 9);
        var other = new StudioStory(profile);
        other.open(100, 100, false);
        other.press("story_chapter_9");
        other.press("story_next");
        assertThrows(IOException.class, () -> story.press("story_next"));
        assertSame(StudioMusic.STORY_QUIET, story.music());
        story.open(100, 100, false);
        story.press("story_chapter_9");
        story.press("story_skip");
        assertNull(story.music());
        assertFalse(canSkipMusic(story));
        assertEquals("END", story.state().get("view"));
    }

    @Test void silentSessionRetiresTheMusicControlWithoutLeavingTheEnding() throws Exception {
        var story = openCentenary();
        story.press("story_skip");
        story.press("story_chapter_9");
        story.press("story_skip");
        try (var room = new ResearchSession(profile.resolve("game"), profile, false)) {
            room.execute("press", JSON.createObjectNode().put("id", "story"));
            room.execute("press", JSON.createObjectNode().put("id", "story_chapter_9"));
            for (var ignored : StoryBook.chapters().getLast().pages()) {
                room.execute("ui_key", JSON.createObjectNode().put("key", "SPACE"));
                room.tick();
            }
            assertTrue(room.story.music().finished());
            var state = room.state();
            assertEquals("END", state.path("story").path("view").asText());
            assertFalse(state.path("controls").valueStream()
                    .anyMatch(c -> c.path("id").asText().equals("story_music_skip")));
        }
    }
}
