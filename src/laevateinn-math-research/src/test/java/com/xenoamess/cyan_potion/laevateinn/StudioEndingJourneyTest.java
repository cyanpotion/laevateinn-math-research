package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.career.Career;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.story.StoryBook;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Opt in with -Dlaevateinn.test.ending=true to create a separate local Git history for each paper.
 * The headless room unlocks the ending from actual shelf records after offline, unverified attempts.
 * The first reading reaches the final line. A second session skips the replay and revises the paused paper.
 */
@EnabledIfSystemProperty(named = "laevateinn.test.ending", matches = "true")
@Timeout(1200)
final class StudioEndingJourneyTest {
    // Offline attempts carry no proof or approval. Each step must reach its limit before an explicit skip.
    private static void shelve(Notebook notebook, String id) throws IOException {
        var run = notebook.run(id).orElseThrow();
        for (int step = 1; step <= 7; step++) {
            assertEquals(step, run.step());
            for (int attempt = 0; attempt < run.limit(); attempt++) {
                run = run.dispatch("opening", "offline");
                run = run.finish(run.pending().id(), StepReport.unverified("opening", "Unverified"));
            }
            assertEquals(ResearchRun.Status.LIMIT, run.status());
            run = LegacySkip.skip(run);
        }
        assertEquals(ResearchRun.Status.SHELVED, notebook.saveRun(id, run).status());
    }

    private static void press(ResearchSession room, String... ids) {
        for (String id : ids) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
        }
    }

    private static void assertEnding(ResearchSession room) {
        var story = room.state().path("story");
        assertEquals("END", story.path("view").asText());
        assertTrue(story.path("ended").asBoolean());
        assertEquals(100, story.path("papers").asInt());
        assertEquals(100, story.path("affection").asDouble());
    }

    @Test void hundredthFirstFinishUnlocksTheEndingAndReplayKeepsTheUnfinishedDesk(@TempDir Path root)
            throws IOException {
        var home = root.resolve("game");
        var profile = root.resolve("profile");
        var notebook = new Notebook(home, profile);
        var papers = new ArrayList<String>();
        for (int n = 1; n <= 100; n++) {
            var card = notebook.topics().add("Path " + n, "Count the edges of a path on " + n + " vertices.");
            papers.add(notebook.start(card.id(), "stable", 10).id());
        }
        for (String id : papers.subList(0, 99)) shelve(notebook, id);

        String current;
        ResearchRun paused;
        var career = new Career(profile);
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "story");
            assertEquals(99, room.state().path("story").path("papers").asInt());
            for (int i = 1; i <= 7; i++) press(room, "story_chapter_" + i, "story_skip");
            assertThrows(IllegalArgumentException.class, () -> press(room, "story_chapter_8"));
            assertThrows(IllegalArgumentException.class, () -> press(room, "story_chapter_9"));
            press(room, "room", "pool");
            assertTrue(room.execute("add_topic", JSON.createObjectNode().put("title", "Cycles")
                    .put("question", "Count the edges of a cycle.")).path("ok").asBoolean());
            press(room, "start");
            current = room.paper.id();
            assertTrue(room.execute("save_draft", JSON.createObjectNode().put("title", "Cycles")
                    .put("body", "A triangle has three edges.")).path("ok").asBoolean());
            press(room, "research_record", "pause", "room");
            paused = notebook.run(current).orElseThrow();
            assertEquals(ResearchRun.Status.PAUSED, paused.status());
            assertTrue(paused.unlimited());

            shelve(notebook, papers.getLast());
            press(room, "story");
            assertEquals(100, room.state().path("story").path("papers").asInt());
            assertThrows(IllegalArgumentException.class, () -> press(room, "story_chapter_9"));
            press(room, "story_chapter_8", "story_skip", "story_chapter_9");
            for (var ignored : StoryBook.chapters().getLast().pages()) press(room, "story_next");
            assertEnding(room);
            press(room, "desk");
            assertEquals("DESK", room.state().path("screen").asText());
            assertEquals(current, room.paper.id());
            assertEquals(paused, room.run);
        }
        var completions = career.completions();
        assertEquals(100, completions.size());
        assertTrue(completions.stream().allMatch(entry -> entry.skipped().size() == 7));

        try (var room = new ResearchSession(home, profile, false)) {
            assertEquals("ROOM", room.state().path("screen").asText());
            assertNull(room.paper);
            press(room, "story");
            assertTrue(room.state().path("story").path("ended").asBoolean());
            press(room, "story_chapter_9", "story_skip");
            assertEnding(room);
            press(room, "last_page");
            assertEquals("READER", room.state().path("screen").asText());
            press(room, "reader_close");
            assertEquals("DESK", room.state().path("screen").asText());
            assertEquals(current, room.paper.id());
            assertEquals(paused, room.run);
            press(room, "research_record", "resume", "desk");
            assertEquals(ResearchRun.Status.READY, notebook.run(current).orElseThrow().status());
            assertTrue(room.execute("save_draft", JSON.createObjectNode().put("title", "Cycles")
                    .put("body", "A cycle on n vertices has n edges.")).path("ok").asBoolean());
            assertEquals(2, room.state().path("edition").asInt());
            assertEquals("A triangle has three edges.", notebook.draft(current, 1).orElseThrow().body());
            assertEquals("A cycle on n vertices has n edges.", notebook.draft(current, 2).orElseThrow().body());
            assertEquals(completions, career.refresh(notebook).completions());
        }
    }
}
