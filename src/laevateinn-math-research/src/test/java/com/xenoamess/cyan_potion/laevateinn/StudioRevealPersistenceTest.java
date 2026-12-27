package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioRevealPersistenceTest {
    private static String candidates(int count) {
        var reply = JSON.createObjectNode().put("cutoff", "2026-01-01");
        var rows = reply.putArray("candidates");
        for (int i = 1; i <= count; i++) {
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

    private static void finishDraw(ResearchSession room, int target, TopicDraw draw) throws Exception {
        room.startDraw(target, new StudioDraw.Output(), progress -> draw.run(draw.preview(), progress));
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (room.drawing() && System.nanoTime() < deadline) {
            Thread.sleep(5);
            room.tick();
        }
        assertFalse(room.drawing());
        assertFalse(room.hasDrawResult());
    }

    @Test void noRevealOrReplayingEarlierCardsAfterAnEmptySingleDraw(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var pool = new TopicPool(profile, Path.of("math_research_public"));
        var earlier = pool.accept(1, "graphs", List.of(), candidates(1));
        assertEquals(1, earlier.cards().size());
        var requests = new AtomicInteger();
        var draw = new TopicDraw(pool, UUID.randomUUID(), home.resolve("researches"), 1, "graphs",
                Map.of(), List::of, () -> true, request -> {
                    requests.incrementAndGet();
                    return candidates(0);
                });
        for (boolean restart : List.of(false, true)) {
            try (var room = new ResearchSession(home, profile, false)) {
                press(room, "pool");
                if (!restart) {
                    finishDraw(room, 1, draw);
                    assertEquals("实际收录 0 张。", room.message);
                }
                assertNull(room.reveal);
                press(room, "reveal_replay");
                assertNull(room.reveal);
                assertTrue(room.message.contains("没有可重播的题卡"));
                assertEquals(earlier.cards(), room.notebook.topics().cards());
            }
        }
        assertEquals(1, requests.get());
    }

    @ParameterizedTest
    @CsvSource({"1, 2, 5900", "1, 3, 5900", "10, 8, 5900", "10, 12, 10000"})
    void skippingAndRestartingReplayKeepEveryCardFromOneResponse(int target, int count, long durationMs,
                                                                @TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var file = profile.resolve("topics/pool.json");
        var pool = new TopicPool(profile, Path.of("math_research_public"));
        var requests = new AtomicInteger();
        var draw = new TopicDraw(pool, UUID.randomUUID(), home.resolve("researches"), target, "graphs",
                Map.of(), List::of, () -> true, request -> {
                    requests.incrementAndGet();
                    return candidates(count);
                });
        TopicPool.Batch batch;
        byte[] saved;
        int[] replayTitle;
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "pool");
            finishDraw(room, target, draw);
            assertEquals("实际收录 " + count + " 张。", room.message);
            batch = pool.batches().getLast();
            assertEquals(count, batch.cards().size());
            assertEquals(target, batch.target());
            saved = Files.readAllBytes(file);
            assertEquals(durationMs * 1_000_000L, room.reveal.durationNanos());
            var title = room.render().getRGB(620, 48, 200, 55, null, 0, 200);
            var summary = room.render().getRGB(330, 817, 780, 46, null, 0, 780);
            var skip = room.state().path("controls").get(0);
            assertEquals("reveal_skip", skip.path("id").asText());
            var point = JSON.createObjectNode().put("x", skip.get("x").intValue()).put("y", skip.get("y").intValue());
            room.execute("ui_click", point);
            room.execute("ui_click", point);
            assertFalse(room.state().path("revealing").asBoolean());
            assertEquals(0, room.state().path("papers").asInt());
            assertArrayEquals(saved, Files.readAllBytes(file));

            press(room, "reveal_replay");
            assertTrue(room.state().path("revealing").asBoolean());
            replayTitle = room.render().getRGB(620, 48, 200, 55, null, 0, 200);
            assertFalse(Arrays.equals(title, replayTitle));
            assertArrayEquals(summary, room.render().getRGB(330, 817, 780, 46, null, 0, 780));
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
                assertArrayEquals(replayTitle, room.render().getRGB(620, 48, 200, 55, null, 0, 200));
                assertTrue(room.message.contains("收录的 " + count + " 张"));
                assertEquals(durationMs * 1_000_000L, room.reveal.durationNanos());
                room.execute("ui_key", JSON.createObjectNode().put("key", key));
                assertFalse(room.state().path("revealing").asBoolean());
                assertEquals("POOL", room.state().path("screen").asText());
            }
        }
        assertEquals(1, requests.get());
        assertArrayEquals(saved, Files.readAllBytes(file));
    }
}
