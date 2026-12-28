package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicQueue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioQueuePriorityTest {
    @TempDir Path home;

    private ResearchSession open() throws Exception {
        var room = new ResearchSession(home, home.resolve("player"), false);
        press(room, "pool");
        return room;
    }

    private static void press(ResearchSession room, String... ids) {
        for (String id : ids) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
        }
    }

    private static void add(ResearchSession room, String title, String question) {
        assertTrue(room.execute("add_topic", JSON.createObjectNode().put("title", title)
                .put("question", question)).path("ok").asBoolean());
    }

    private static Consumer<String> edit(ResearchSession room) {
        var accept = new AtomicReference<Consumer<String>>();
        room.editor = (title, form, save) -> accept.set(save);
        var button = room.state().path("controls").valueStream()
                .filter(c -> c.path("id").asText().equals("queue_edit")).findFirst().orElseThrow();
        assertTrue(button.path("nativeOnly").asBoolean());
        assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", button.path("x").asInt())
                .put("y", button.path("y").asInt())).path("ok").asBoolean());
        assertNotNull(accept.get());
        return accept.get();
    }

    @Test void priorityAndGoalsSurviveRestartWithoutGrantingPermission() throws Exception {
        try (var room = open()) {
            add(room, "Trees", "Count leaves.");
            add(room, "Paths", "Count edges.");
            add(room, "Cycles", "Count vertices.");
            press(room, "queue_open", "queue_add_all");
            edit(room).accept("统一目标=75%\n3=65%\n1=\n2=");
        }
        try (var room = open()) {
            press(room, "queue_open");
            var rows = room.queue.view().rows();
            assertEquals(List.of("Trees", "Cycles", "Paths"), rows.stream().map(StudioQueueView.Row::title).toList());
            assertEquals(List.of(65, 75, 75), rows.stream().map(StudioQueueView.Row::goal).toList());
            assertFalse(room.queue.active());
            assertTrue(room.notebook.store().list().isEmpty());
        }
    }

    @Test void membershipTracksReorderingRemovalRestartAndReadmission() throws Exception {
        List<String> ids;
        try (var room = open()) {
            add(room, "Trees", "Count leaves.");
            add(room, "Paths", "Count edges.");
            add(room, "Cycles", "Count vertices.");
            ids = room.cards.stream().map(TopicPool.Card::id).toList();
            press(room, "queue_open", "queue_add_all");
            assertTrue(ids.stream().allMatch(room.queue::contains));
            edit(room).accept("3=65%\n1=");
            assertTrue(room.queue.contains(ids.getLast()));
            assertFalse(room.queue.contains(ids.get(1)));
            assertTrue(room.queue.contains(ids.getFirst()));
            assertTrue(room.queue.view().canAddAll());
        }
        try (var room = open()) {
            assertFalse(room.queue.contains(ids.get(1)));
            press(room, "queue_open", "queue_add_all");
            assertTrue(ids.stream().allMatch(room.queue::contains));
            assertEquals(List.of("Trees", "Cycles", "Paths"),
                    room.queue.view().rows().stream().map(StudioQueueView.Row::title).toList());
            edit(room).accept("确认清空");
            assertTrue(ids.stream().noneMatch(room.queue::contains));
        }
    }

    @Test void anOpeningInAnotherWindowLocksTheGoalOfAnAlreadyDisplayedForm() throws Exception {
        try (var room = open()) {
            add(room, "Trees", "Count leaves.");
            press(room, "queue_add", "queue_open");
            var oldForm = edit(room);
            var pool = new TopicPool(home.resolve("player"), home.resolve("math_research_public"));
            pool.markStarted(pool.cards().getFirst().id(), "paper");
            oldForm.accept("1=90");
            var row = room.queue.view().rows().getFirst();
            assertTrue(row.linked());
            assertEquals(70, row.goal());
        }
    }

    @Test void closingAndReopeningTheQueueInvalidatesAnEarlierEditor() throws Exception {
        try (var room = open()) {
            add(room, "Trees", "Count leaves.");
            press(room, "queue_add", "queue_open");
            var oldForm = edit(room);
            press(room, "queue_back", "queue_open");
            oldForm.accept("确认清空");
            assertEquals(1, room.queue.size());
        }
    }

    @Test void aStaleBatchAddCannotReinstateAnItemRemovedInAnotherWindow() throws Exception {
        try (var room = open()) {
            add(room, "Trees", "Count leaves.");
            press(room, "queue_add");
            add(room, "Paths", "Count edges.");
            press(room, "queue_open");
            var other = new TopicQueue(home.resolve("player"), room.collection);
            var cleared = other.replace(other.read(), List.of());
            press(room, "queue_add_all");
            assertEquals(cleared, other.read());
            assertEquals(0, room.queue.size());
            press(room, "queue_add_all");
            assertEquals(2, room.queue.size());
        }
    }

    @Test void addingAStaleSelectionDropsTheButtonWhenNoEligibleCardRemains() throws Exception {
        try (var room = open()) {
            add(room, "Trees", "Count leaves.");
            press(room, "queue_open");
            var pool = new TopicPool(home.resolve("player"), home.resolve("math_research_public"));
            pool.trash(pool.cards().getFirst().id());
            press(room, "queue_add_all");
            assertEquals(0, room.queue.size());
            assertFalse(room.queue.view().canAddAll());
        }
    }
}
