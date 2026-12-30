package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicQueue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioQueueRecoveredFTest {
    @TempDir Path home;

    private TopicPool pool;
    private Card rejected;

    private Path profile() {
        return home.resolve("profile");
    }

    @BeforeEach void rejectOneIncompleteCandidate() throws IOException {
        pool = new TopicPool(profile(), Path.of("math_research_public"));
        var batch = pool.accept(1, "图论", List.of(), """
                {"cutoff":"2025-01-01","candidates":[{"title":"Trees","question":"Count trees.",
                "field":"图论","source":"https://synthetic.invalid/trees","condition":"逐条核对假设"}]}
                """);
        assertTrue(batch.cards().isEmpty());
        rejected = pool.discards().getFirst();
        assertEquals("F", rejected.grade());
    }

    private ResearchSession reopened() throws IOException {
        assertEquals(rejected, pool.rescue(rejected.id()));
        return new ResearchSession(home, profile(), false);
    }

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    @Test void onlyAPoolMemberCanOpenManuallyAndTheOriginalRiskSurvives() throws Exception {
        try (var room = new ResearchSession(home, profile(), false)) {
            assertThrows(IOException.class, () -> room.notebook.start(rejected.id(), "stable"));
            assertThrows(IOException.class, () -> room.notebook.startReviewed(rejected, "stable", 1));
            press(room, "pool");
            press(room, "deck_tab_f");
            press(room, "deck_row_0");
            assertThrows(IllegalStateException.class, () -> room.queue.act("queue_add"));
            assertThrows(IllegalStateException.class, () -> room.queue.act("queue_open"));
            assertTrue(room.notebook.store().list().isEmpty());
        }
        try (var room = reopened()) {
            assertThrows(IOException.class, () -> room.notebook.checkQueued(rejected));
            assertThrows(IOException.class, () -> room.notebook.startQueued(rejected, "stable", 1));
            press(room, "pool");
            press(room, "deck_row_0");
            assertTrue(room.execute("filter_topics", JSON.createObjectNode().put("conditions", "评级=F"))
                    .path("ok").asBoolean());
            assertEquals(List.of(rejected), room.cards);
            press(room, "card_detail");
            assertTrue(room.notebook.store().list().isEmpty());
            press(room, "start");
            String id = room.paper.id();
            assertEquals(rejected, room.notebook.origin(id).orElseThrow());
            assertFalse(room.researchInProgress());
            press(room, "pool");
            press(room, "deck_row_0");
            var linked = room.cards.getFirst();
            assertEquals("F", linked.grade());
            assertTrue(StudioCard.guidance(linked).contains("风险"));
            press(room, "card_detail");
            press(room, "start");
            assertEquals(id, room.paper.id());
            assertEquals(1, room.notebook.store().list().size());
        }
    }

    @Test void neitherSingleNorBulkAdditionCanQueueARecoveredF() throws Exception {
        try (var room = reopened()) {
            press(room, "pool");
            room.queue.act("queue_add");
            assertEquals(0, room.queue.size());
            assertTrue(room.message.contains("手动开题"));
            room.queue.act("queue_open");
            assertFalse(room.queue.view().canAddAll());
            var ordinary = room.notebook.topics().add("Paths", "Count paths.");
            room.queue.act("queue_refresh");
            assertTrue(room.queue.view().canAddAll());
            room.queue.act("queue_add_all");
            assertEquals(1, room.queue.size());
            assertTrue(room.queue.contains(ordinary.id()));
            assertFalse(room.queue.contains(rejected.id()));
            assertFalse(room.queue.view().canAddAll());
            assertTrue(room.queue.view().canStart());
            assertFalse(room.queue.active());
        }
    }

    @Test void evenAPersistedMatchingFEntryCannotBeAuthorized() throws Exception {
        try (var room = reopened()) {
            var queue = new TopicQueue(profile(), room.collection);
            queue.replace(queue.read(), List.of(TopicQueue.Entry.of(rejected, 70)));
            press(room, "pool");
            room.queue.act("queue_open");
            var view = room.queue.view();
            assertFalse(view.canStart());
            assertTrue(view.rows().getFirst().status().contains("手动开题"));
            assertFalse(room.queue.tick());
            assertTrue(room.notebook.store().list().isEmpty());
        }
    }
}
