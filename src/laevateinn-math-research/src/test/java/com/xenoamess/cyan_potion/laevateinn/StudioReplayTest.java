package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioReplayTest {
    private static void press(ResearchSession s, String id) {
        s.execute("press", JSON.createObjectNode().put("id", id));
    }

    @Test void replayKeepsTheCurrentCardAndTheArchivedResultAcrossRestarts(@TempDir Path root) throws Exception {
        var profile = root.resolve("player");
        var game = root.resolve("game");
        try (var first = new ResearchSession(game, profile, false)) {
            press(first, "pool");
            first.execute("add_topic", JSON.createObjectNode().put("title", "Orchard").put("question", "How many paths?"));
            press(first, "reveal_replay");
            assertFalse(first.state().path("revealing").asBoolean());
            assertTrue(first.message.contains("手录"));
        }
        var pool = new TopicPool(profile, Path.of("math_research_public"));
        var batch = pool.accept(10, "trees", List.of(), """
                {"cutoff":"2026-01-01","candidates":[
                  {"title":"Trees","question":"How many leaves?","source":"https://example.org/test",
                   "field":"graphs","confidence":"中","decision":"未入选","reason":"需复核","overlap":"clear",
                   "points":[4,4,4,4,4,4,4,4],"condition":"检查推广","evidence":"第 2 节"}]}
                """);
        assertEquals(1, batch.cards().size());
        pool.trash(batch.cards().getFirst().id());
        pool.add("Another tree", "How many edges?");
        var before = pool.cards();
        try (var s = new ResearchSession(game, profile, false)) {
            press(s, "pool");
            press(s, "deck_row_0");
            press(s, "next");
            int index = s.selected;
            var affection = s.career.affection();
            var current = s.cards.get(index);
            press(s, "reveal_replay");
            var state = s.state();
            assertTrue(state.path("revealing").asBoolean());
            assertEquals(1, state.path("controls").size());
            assertTrue(state.path("shortcuts").isEmpty());
            s.execute("ui_key", JSON.createObjectNode().put("key", "F3"));
            assertEquals("POOL", s.state().path("screen").asText());
            press(s, "reveal_skip");
            assertFalse(s.state().path("revealing").asBoolean());
            assertEquals(affection, s.career.affection());
            assertEquals(index, s.selected);
            assertEquals(current, s.cards.get(index));
            assertEquals(before, pool.cards());
            assertEquals(List.of(batch), pool.batches());
            press(s, "trash_view");
            assertThrows(IllegalArgumentException.class, () -> press(s, "reveal_replay"));
        }
    }
}
