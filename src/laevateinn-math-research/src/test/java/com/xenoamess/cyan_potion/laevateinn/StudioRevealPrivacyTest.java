package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioRevealPrivacyTest {
    @Test void discoveryRequiresTheRevealToFinishBeforeFilteringOrAdding() {
        var commands = StudioCommands.catalog();
        for (String name : List.of("filter_topics", "add_topic")) {
            var command = commands.stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow();
            assertTrue(command.description().contains("state.revealing=false"), name);
        }
    }

    @Test void drawAndReplayKeepUnrevealedCardsBehindTheSkipControl(@TempDir Path home) throws Exception {
        var profile = home.resolve("player");
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "pool");
            room.execute("add_topic", JSON.createObjectNode().put("title", "Paths").put("question", "Count paths?"));
            press(room, "start");
            // The bridge retains the caller's arguments, but results and status must not echo the manuscript.
            var saved = room.execute("save_draft", JSON.createObjectNode().put("title", "HiddenDraftTitle")
                    .put("body", "HiddenDraftBody"));
            assertEquals(JSON.createObjectNode().put("ok", true), saved);
            assertFalse(room.state().toString().contains("Hidden"));
            press(room, "pool");
            var pool = new TopicPool(profile, Path.of("math_research_public"));
            var batch = pool.accept(10, "trees", List.of(), """
                    {"cutoff":"2026-01-01","candidates":[
                      {"title":"HiddenTree","question":"HiddenQuestion","source":"https://example.org/test",
                       "field":"graphs","confidence":"中","decision":"未入选","reason":"HiddenReason","overlap":"clear",
                       "points":[4,4,4,4,4,4,4,4],"condition":"检查推广","evidence":"HiddenEvidence"}]}
                    """);
            var badge = batch.cards().getFirst().badge();
            var before = pool.inventory();
            room.showBatch(batch);
            for (int pass = 0; pass < 2; pass++) {
                if (pass > 0) press(room, "reveal_replay");
                var state = room.state();
                assertTrue(state.path("revealing").asBoolean());
                assertEquals(before.cards().size(), state.path("poolTotal").asInt());
                assertEquals(before.cards().size(), state.path("cards").asInt());
                assertEquals(1, state.path("controls").size());
                assertEquals("reveal_skip", state.path("controls").get(0).path("id").asText());
                assertFalse(state.toString().contains("Hidden"));
                assertAll(
                        () -> assertFalse(state.has("badge"), state.path("badge").toString()),
                        () -> assertThrows(IllegalArgumentException.class, () -> room.execute("filter_topics",
                                JSON.createObjectNode().put("conditions", "评级=" + badge))),
                        () -> assertThrows(IllegalArgumentException.class, () -> room.execute("add_topic",
                                JSON.createObjectNode().put("title", "Other").put("question", "Another question?"))));
                press(room, "reveal_skip");
                var after = room.state();
                assertEquals(badge, after.path("badge").asText());
                assertFalse(after.toString().contains("Hidden"));
                assertEquals(before, pool.inventory());
            }

            press(room, "deck_row_0");
            // A pre-existing grade filter could reveal the new grade through its match count.
            room.execute("filter_topics", JSON.createObjectNode().put("conditions", "评级=" + badge));
            room.showBatch(batch);
            var filtered = room.state();
            assertTrue(filtered.path("revealing").asBoolean());
            assertFalse(filtered.has("cards"));
            assertEquals(before.cards().size(), filtered.path("poolTotal").asInt());
            press(room, "reveal_skip");
            assertEquals(1, room.state().path("cards").asInt());
        }
    }

    private static void press(ResearchSession room, String id) {
        var result = room.execute("press", JSON.createObjectNode().put("id", id));
        assertEquals(JSON.createObjectNode().put("ok", true), result);
    }
}
