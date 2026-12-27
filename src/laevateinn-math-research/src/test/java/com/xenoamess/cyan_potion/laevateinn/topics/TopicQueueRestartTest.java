package com.xenoamess.cyan_potion.laevateinn.topics;

import com.xenoamess.cyan_potion.laevateinn.ResearchSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class TopicQueueRestartTest {
    @TempDir Path home;

    private static void press(ResearchSession room, String... ids) {
        for (String id : ids) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
        }
    }

    private static void add(ResearchSession room, String title, String question) {
        assertTrue(room.execute("add_topic", JSON.createObjectNode().put("title", title)
                .put("question", question)).path("ok").asBoolean());
    }

    @Test void restoringTheMiddleCardRequiresExplicitReentryAtTheTail() throws IOException {
        Path profile = home.resolve("profile");
        var queue = new TopicQueue(profile, home.resolve("researches"));
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "pool");
            add(room, "Trees", "Count leaves.");
            press(room, "queue_add");
            add(room, "Paths", "Count edges.");
            press(room, "queue_add");
            add(room, "Cycles", "Count vertices.");
            press(room, "queue_add");
        }
        var original = queue.read();
        var cards = new TopicPool(profile, home.resolve("math_research_public")).cards();
        assertEquals(cards.stream().map(c -> TopicQueue.Entry.of(c, 70)).toList(), original.entries());
        var first = original.entries().getFirst();
        var middle = original.entries().get(1);
        var last = original.entries().getLast();
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "pool", "next", "trash");
            assertEquals(List.of(first, last), queue.read().entries());
            press(room, "trash_view", "restore", "trash_view");
            assertEquals(2, room.state().path("poolQueueSize").asInt());
        }
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "pool", "queue_open");
            assertEquals(List.of(first, last), queue.read().entries());
            press(room, "queue_add_all");
            var state = room.state();
            assertEquals(3, state.path("poolQueueSize").asInt());
            assertFalse(state.path("poolQueueActive").asBoolean());
            assertEquals(0, state.path("papers").asInt());
        }
        assertThrows(IOException.class, () -> queue.replace(original, original.entries()));
        assertEquals(List.of(first, last, middle), queue.read().entries());
    }

    @Test void unreadableQueueStopsTrashBeforeTheTopicCanBeLost() throws IOException {
        Path profile = home.resolve("profile");
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "pool");
            add(room, "Cycles", "Count vertices.");
            press(room, "queue_add");
            var pool = new TopicPool(profile, home.resolve("math_research_public"));
            var original = pool.cards();
            Path record;
            try (var files = Files.list(profile.resolve("topic-queues"))) {
                record = files.filter(p -> p.toString().endsWith(".txt")).findFirst().orElseThrow();
            }
            Files.writeString(record, "truncated");
            assertThrows(IllegalArgumentException.class, () -> press(room, "trash"));
            assertEquals(original, pool.cards());
            assertEquals("truncated", Files.readString(record));
        }
    }
}
