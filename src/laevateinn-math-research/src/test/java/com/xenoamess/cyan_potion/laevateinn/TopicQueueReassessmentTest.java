package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicQueue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class TopicQueueReassessmentTest {
    private static void press(ResearchSession room, String... ids) {
        for (String id : ids) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
        }
    }

    private static boolean available(ResearchSession room, String id) {
        return room.state().path("controls").valueStream().anyMatch(c -> id.equals(c.path("id").asText()));
    }

    private static void removeChangedEntry(ResearchSession room) {
        var edit = room.state().path("controls").valueStream()
                .filter(c -> "queue_edit".equals(c.path("id").asText())).findFirst().orElseThrow();
        room.editor = (title, form, accept) -> {
            assertTrue(form.contains("已复评或变更"));
            accept.accept("确认清空");
        };
        assertTrue(room.input("ui_click", JSON.createObjectNode()
                .put("x", edit.path("x").asInt()).put("y", edit.path("y").asInt())).path("ok").asBoolean());
        assertEquals(0, room.state().path("poolQueueSize").asInt());
    }

    @Test void aLiveQueueRequiresReentryAfterReviewAndRefusesReentryAfterFreeze(@TempDir Path home)
            throws IOException {
        Path profile = home.resolve("profile");
        var reviewer = new TopicPool(profile, Path.of("math_research_public"));
        var store = new TopicQueue(profile, home.resolve("researches"));
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "pool");
            room.execute("add_topic", JSON.createObjectNode().put("title", "Paths").put("question", "Count paths."));
            press(room, "queue_add", "queue_open");
            assertTrue(available(room, "queue_start"));
            var original = store.read();
            var card = reviewer.cards().getFirst();
            var data = JSON.createObjectNode().put("cutoff", "2025-01-01");
            var row = data.putArray("candidates").addObject().put("title", card.title()).put("question", card.question())
                    .put("field", "图论").put("source", "https://example.invalid/paths").put("overlap", "clear")
                    .put("confidence", "中").put("decision", "未入选").put("reason", "待复核").put("condition", "查前作")
                    .put("evidence", "第 3 节").put("previousId", card.id()).put("previousBatchId", card.batchId())
                    .put("change", "明确图的范围");
            var points = row.putArray("points");
            for (int i = 0; i < 8; i++) points.add(2);

            var revised = reviewer.accept(10, "", List.of(), data.toString()).cards().getFirst();
            press(room, "queue_refresh");
            assertFalse(available(room, "queue_start"));
            assertFalse(available(room, "queue_add_all"));
            assertEquals(original, store.read());
            removeChangedEntry(room);
            press(room, "queue_add_all");
            var rejoined = store.read();
            assertEquals(List.of(TopicQueue.Entry.of(revised, 70)), rejoined.entries());
            assertNotEquals(original.entries(), rejoined.entries());
            assertTrue(available(room, "queue_start"));

            row.put("previousBatchId", revised.batchId()).put("freeze", "前作已覆盖");
            reviewer.accept(10, "", List.of(), data.toString());
            assertEquals("冻结", reviewer.cards().getFirst().grade());
            press(room, "queue_refresh");
            assertFalse(available(room, "queue_start"));
            assertEquals(rejoined, store.read());
            removeChangedEntry(room);
            assertFalse(available(room, "queue_add_all"));
            press(room, "queue_back");
            assertFalse(available(room, "queue_add"));
            assertTrue(store.read().entries().isEmpty());
            assertFalse(room.researchInProgress());
            assertEquals(0, room.state().path("papers").asInt());
        }
    }
}
