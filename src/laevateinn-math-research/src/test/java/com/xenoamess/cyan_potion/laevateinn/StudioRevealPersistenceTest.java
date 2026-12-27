package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioRevealPersistenceTest {
    private static String candidates(int start, int count) {
        var reply = JSON.createObjectNode().put("cutoff", "2026-01-01");
        var rows = reply.putArray("candidates");
        for (int i = start; i < start + count; i++) {
            var row = rows.addObject().put("title", "Tree " + i).put("question", "Count paths " + i)
                    .put("field", "graphs").put("source", "https://example.org/test").put("overlap", "clear")
                    .put("confidence", "中").put("decision", "未入选").put("reason", "需复核")
                    .put("condition", "检查推广").put("evidence", "第 2 节");
            for (int j = 0; j < 8; j++) row.withArray("points").add(4);
        }
        return reply.toString();
    }

    private static void press(ResearchSession room, String id) {
        room.execute("press", JSON.createObjectNode().put("id", id));
    }

    @Test void doubleClickSkipAndQuitDuringReplayKeepBothReviewsAndTheDeficit(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var file = profile.resolve("topics/pool.json");
        var pool = new TopicPool(profile, Path.of("math_research_public"));
        var requests = new AtomicInteger();
        var draw = new TopicDraw(pool, UUID.randomUUID(), home.resolve("researches"), 30, "graphs",
                Map.of(), List::of, () -> true, request -> switch (requests.incrementAndGet()) {
                    case 1 -> candidates(1, 10);
                    case 2 -> candidates(11, 1);
                    default -> fail("Revealing a saved draw must never start another search");
                }, 2);
        var batch = draw.run(draw.preview(), ignored -> {}).batch();
        assertEquals(11, batch.cards().size());
        assertEquals(19, batch.deficit());
        var saved = Files.readAllBytes(file);
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "pool");
            room.showBatch(batch);
            room.tick();
            var skip = room.state().path("controls").get(0);
            assertEquals("reveal_skip", skip.path("id").asText());
            var point = JSON.createObjectNode().put("x", skip.get("x").intValue()).put("y", skip.get("y").intValue());
            room.execute("ui_click", point);
            room.execute("ui_click", point);
            assertFalse(room.state().path("revealing").asBoolean());
            assertEquals("收录 11 张，缺额 19 张。", room.message);
            assertEquals(0, room.state().path("papers").asInt());
            assertArrayEquals(saved, Files.readAllBytes(file));

            press(room, "reveal_replay");
            assertTrue(room.state().path("revealing").asBoolean());
            room.execute("quit", JSON.createObjectNode());
            assertTrue(room.quitting());
        }
        assertArrayEquals(saved, Files.readAllBytes(file));
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "pool");
            assertFalse(room.state().path("revealing").asBoolean());
            assertEquals(batch, room.notebook.topics().latestReveal().orElseThrow());
            for (String key : List.of("ESCAPE", "SPACE")) {
                press(room, "reveal_replay");
                assertEquals(10_000_000_000L, room.reveal.durationNanos());
                room.execute("ui_key", JSON.createObjectNode().put("key", key));
                assertFalse(room.state().path("revealing").asBoolean());
                assertEquals("POOL", room.state().path("screen").asText());
            }
        }
        assertEquals(2, requests.get());
        assertArrayEquals(saved, Files.readAllBytes(file));
    }
}
