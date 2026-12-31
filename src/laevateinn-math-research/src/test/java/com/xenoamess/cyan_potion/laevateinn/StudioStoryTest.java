package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.story.StoryBook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioStoryTest {
    @TempDir Path profile;

    @Test void desktopAndAutomationShareTheSavedPositionWithoutExposingLockedScenes() throws IOException {
        Path home = profile.resolve("game");
        try (var room = new ResearchSession(home, profile, false)) {
            room.execute("press", JSON.createObjectNode().put("id", "story"));
            assertEquals("STORY", room.state().path("screen").asText());
            assertFalse(room.state().path("controls").toString().contains("story_chapter_9"));
            assertThrows(IllegalArgumentException.class, () ->
                    room.execute("press", JSON.createObjectNode().put("id", "story_chapter_9")));
            room.execute("press", JSON.createObjectNode().put("id", "story_chapter_1"));
            room.execute("ui_key", JSON.createObjectNode().put("key", "SPACE"));
            assertEquals(2, room.state().path("story").path("line").asInt());
            room.execute("ui_key", JSON.createObjectNode().put("key", "ESCAPE"));
            assertEquals("INDEX", room.state().path("story").path("view").asText());
            room.execute("ui_key", JSON.createObjectNode().put("key", "ESCAPE"));
            assertEquals("ROOM", room.state().path("screen").asText());
        }
        try (var resumed = new ResearchSession(home, profile, false)) {
            resumed.execute("press", JSON.createObjectNode().put("id", "story"));
            resumed.execute("press", JSON.createObjectNode().put("id", "story_chapter_1"));
            assertEquals(2, resumed.state().path("story").path("line").asInt());
            assertEquals(0, resumed.state().path("cards").asInt());
            assertFalse(resumed.state().path("story").toString().contains(StoryBook.chapters().getLast().title()));
        }
    }

    private static void frame(StudioStory story, StudioCanvas c, boolean hasDesk) {
        c.controls.clear();
        c.g = c.frame.createGraphics();
        try {
            story.paint(c, hasDesk);
        } finally {
            c.g.dispose();
        }
        var keys = new HashSet<String>();
        var buttons = new HashSet<Rectangle>();
        for (var button : c.controls) {
            assertTrue(keys.add(button.id()));
            assertFalse(button.nativeOnly());
            assertEquals(button.id(), c.hit(button.x() + button.w() / 2, button.y() + button.h() / 2));
            var box = new Rectangle(button.x(), button.y(), button.w(), button.h());
            assertTrue(new Rectangle(1440, 900).contains(box));
            assertTrue(buttons.stream().noneMatch(box::intersects), button.id());
            buttons.add(box);
        }
        assertNotNull(c.find(story.shortcut("ESCAPE")));
    }

    @Test void everyChapterIsReadableByLocalControlsAndEndingKeepsTheResearchExits() throws IOException {
        var c = new StudioCanvas();
        var story = new StudioStory(profile);
        story.open(100, 100, false);
        for (int i = 1; i <= StoryBook.chapters().size(); i++) {
            frame(story, c, true);
            assertEquals("INDEX", story.state().get("view"));
            assertNull(c.find("story_chapter_" + (i + 1)));
            String id = "story_chapter_" + i;
            assertNotNull(c.find(id));
            story.press(id);
            while (story.state().get("view").equals("PAGE")) {
                frame(story, c, true);
                String next = story.shortcut("SPACE");
                if (next.isEmpty()) {
                    assertNotNull(c.find("story_choose_1"));
                    assertNull(c.find("story_next"));
                    story.press("story_choose_1");
                    assertTrue((Boolean) story.state().get("reply"));
                } else {
                    assertNotNull(c.find(next));
                    story.press(next);
                }
            }
        }
        assertEquals("END", story.state().get("view"));
        assertEquals(true, story.state().get("ended"));
        frame(story, c, true);
        assertNotNull(c.find("desk"));
        assertNull(c.find("last_page"));
        assertNotNull(c.find("library"));
        assertNotNull(c.find("room"));
        frame(story, c, false);
        assertNull(c.find("desk"));
        assertNotNull(c.find("last_page"));
        story.press("story_menu");
        story.open(100, 100, false);
        frame(story, c, false);
        assertEquals("INDEX", story.state().get("view"));
        assertNotNull(c.find("story_chapter_9"));
        assertNull(c.find("story_add"));
        assertFalse(Files.exists(profile.resolve("topics")));
    }

    @Test void deferringReturnsToTheSameChoiceAndSkippingNeverChoosesAnAnswer() throws IOException {
        var c = new StudioCanvas();
        var story = new StudioStory(profile);
        story.open(0, 0, false);
        assertThrows(IllegalStateException.class, () -> story.press("story_chapter_9"));
        story.press("story_chapter_1");
        while (!story.shortcut("SPACE").isEmpty()) story.press("story_next");
        var atChoice = story.state();
        assertEquals("", story.shortcut("ENTER"));
        story.press(story.shortcut("ESCAPE"));
        var resume = new StudioStory(profile);
        resume.open(0, 0, false);
        resume.press("story_chapter_1");
        assertEquals(atChoice, resume.state());
        resume.press("story_skip");
        frame(resume, c, false);
        assertNotNull(c.find("story_chapter_2"));
        assertNull(c.find("story_chapter_3"));
        assertEquals(false, resume.state().get("ended"));
    }

    @Test void onlyExplicitConsentCopiesAnUnreviewedCardAndDoesNotStartAPaper() throws IOException {
        var c = new StudioCanvas();
        var book = new Notebook(profile.resolve("home"), profile);
        var story = new StudioStory(profile);
        story.open(50, 50, false);
        assertThrows(IllegalStateException.class, () -> story.addQuestion(book));
        for (int i = 1; i < 7; i++) {
            story.press("story_chapter_" + i);
            story.press("story_skip");
        }
        story.press("story_chapter_7");
        frame(story, c, false);
        while (c.find("story_experiment") == null) {
            story.press(c.find("story_next") == null ? "story_choose_1" : "story_next");
            frame(story, c, false);
        }
        var bookmark = story.state();
        story.press("story_experiment");
        frame(story, c, false);
        story.press(story.shortcut("LEFT"));
        story.press("story_replace");
        story.press(story.shortcut("RIGHT"));
        frame(story, c, false);
        assertNull(c.find("story_add"));
        story.press(story.shortcut("ESCAPE"));
        assertEquals(bookmark, story.state());
        story.press("story_question");
        frame(story, c, false);
        assertNotNull(c.find("story_add"));
        assertTrue(book.topics().cards().isEmpty());
        story.addQuestion(book);
        assertEquals(1, book.topics().cards().size());
        var card = book.topics().cards().getFirst();
        assertTrue(card.manual());
        assertFalse(card.started());
        assertEquals("莱雯婷的笔记", card.source());
        assertEquals(StoryBook.question(), card.question());
        assertTrue(book.store().list().isEmpty());
        assertThrows(IllegalStateException.class, () -> story.addQuestion(book));
    }
}
