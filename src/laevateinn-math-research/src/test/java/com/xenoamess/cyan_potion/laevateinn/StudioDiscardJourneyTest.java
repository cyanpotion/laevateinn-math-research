package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioDiscardJourneyTest {
    private static final String REPLY = """
            {"cutoff":"2026-01-01","candidates":[
              {"title":"Trees","question":"How many trees?","field":"图论","source":"https://example.org/trees",
               "evidence":"第 1 节","overlap":"clear","points":[4,4,4,4,4,4,4,4],"confidence":"中",
               "localDecision":true,"reason":"待复核","condition":"核对样例"},
              {"title":"Cycles","question":"How many cycles?","field":"图论","source":"https://example.org/cycles",
               "evidence":"第 2 节","overlap":"clear","points":[4,4,4,4,4,4,4,4],"confidence":"中",
               "localDecision":true,"reason":"已有证明","condition":"核对新条件","freeze":"前作覆盖"}
            ]}
            """;

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private static void click(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id));
        assertFalse(button.path("nativeOnly").asBoolean(), id);
        var point = JSON.createObjectNode().put("x", button.get("x").intValue()).put("y", button.get("y").intValue());
        assertTrue(room.execute("ui_click", point).path("ok").asBoolean(), id);
    }

    private static void unavailable(ResearchSession room, String... ids) {
        var buttons = room.state().path("controls");
        for (String id : ids) {
            assertFalse(buttons.valueStream().anyMatch(c -> id.equals(c.path("id").asText())), id);
            assertThrows(IllegalArgumentException.class, () -> press(room, id), id);
        }
    }

    private static void deckTab(ResearchSession room, String tab, int count) {
        var state = room.state();
        assertEquals("POOL", state.required("screen").asText());
        assertTrue(state.required("deckOpen").asBoolean());
        assertEquals(tab, state.required("deckTab").asText());
        assertEquals(count, state.required("deckCount").asInt());
        if (count == 0) unavailable(room, "deck_row_0");
        unavailable(room, "card_detail", "discard_rescue", "start", "queue_add", "trash", "restore");
    }

    private static void discardList(ResearchSession room, int count) {
        var state = room.state();
        assertEquals("POOL", state.path("screen").asText());
        assertFalse(state.required("deckOpen").asBoolean());
        assertTrue(state.get("discards").booleanValue());
        assertFalse(state.get("trash").booleanValue());
        assertEquals(count, state.get("cards").intValue());
        assertEquals(count, state.get("poolTotal").intValue());
        assertEquals(0, state.get("poolQueueSize").intValue());
        unavailable(room, "start", "add", "queue_add", "trash", "restore");
        assertThrows(IllegalArgumentException.class, () -> room.execute("add_topic",
                JSON.createObjectNode().put("title", "Forbidden").put("question", "New question?")));
        assertThrows(IllegalArgumentException.class, () -> room.execute("filter_topics",
                JSON.createObjectNode().put("conditions", "评级=F")));
    }

    @Test void emptyDiscardListHasNoCardActionsAndReturnsToThePool(@TempDir Path home) throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            press(room, "pool");
            click(room, "deck_tab_f");
            deckTab(room, "F", 0);
            click(room, "deck_tab_pool");
            deckTab(room, "POOL", 0);
            assertTrue(room.notebook.topics().cards().isEmpty());

            // An empty deck has no row. Enter the single-card view with a local topic.
            assertTrue(room.execute("add_topic", JSON.createObjectNode().put("title", "Trees")
                    .put("question", "How many trees?")).path("ok").asBoolean());
            var cards = room.notebook.topics().cards();
            assertEquals(1, cards.size());
            click(room, "discard_view");
            discardList(room, 0);
            unavailable(room, "card_detail", "discard_rescue");
            click(room, "discard_view");
            assertFalse(room.state().get("discards").booleanValue());
            assertEquals(cards, room.notebook.topics().cards());
            assertEquals(cards.getFirst(), room.cards.get(room.selected));
            assertEquals(0, room.state().get("papers").intValue());
        }
    }

    @Test void onlyExplicitRecoveryAllowsManualResearchAndNeverAddsFToTheQueue(@TempDir Path home) throws Exception {
        Path profile = home.resolve("profile");
        var pool = new TopicPool(profile, Path.of("math_research_public"));
        var batch = pool.accept(1, "图论", List.of(), REPLY);
        var rejected = batch.discards().getFirst();
        assertEquals(1, batch.cards().size());
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "pool");
            click(room, "deck_tab_f");
            deckTab(room, "F", 1);
            click(room, "deck_row_0");
            discardList(room, 1);
            assertEquals(rejected, room.cards.get(room.selected));
            assertEquals("F", room.state().get("badge").asText());
            press(room, "card_detail");
            assertEquals("CARD", room.state().get("screen").asText());
            assertTrue(room.state().get("discards").booleanValue());
            unavailable(room, "start", "queue_add");
            press(room, "card_close");
            discardList(room, 1);
            click(room, "deck_open");
            deckTab(room, "F", 1);
            click(room, "deck_row_0");
            discardList(room, 1);
            assertEquals(rejected, room.cards.get(room.selected));
            assertEquals(batch.cards(), pool.cards());

            press(room, "card_detail");
            click(room, "discard_rescue");
            discardList(room, 0);
            unavailable(room, "card_detail", "discard_rescue");
            assertTrue(pool.discards().isEmpty());
            assertEquals(2, pool.cards().size());
            click(room, "discard_view");
            assertFalse(room.state().get("discards").booleanValue());
            click(room, "deck_open");
            click(room, "deck_tab_f");
            deckTab(room, "F", 0);
            click(room, "deck_tab_pending");
            deckTab(room, "PENDING", 0);
            click(room, "deck_tab_trash");
            deckTab(room, "TRASH", 0);
            click(room, "deck_tab_pool");
            deckTab(room, "POOL", 2);
            click(room, "deck_row_0");
            assertEquals(rejected, room.cards.get(room.selected));
            assertTrue(room.execute("filter_topics", JSON.createObjectNode().put("conditions", "评级=F"))
                    .path("ok").asBoolean());
            assertTrue(room.state().get("poolFiltered").booleanValue());
            assertEquals(2, room.state().get("poolTotal").intValue());
            assertEquals(List.of(rejected), room.cards);
            unavailable(room, "queue_add", "discard_rescue");
            press(room, "queue_open");
            unavailable(room, "queue_add_all", "queue_start");
            press(room, "queue_back");
            assertEquals(0, room.state().get("poolQueueSize").intValue());

            press(room, "card_detail");
            unavailable(room, "discard_rescue");
            click(room, "start");
            var desk = room.state();
            assertEquals("DESK", desk.get("screen").asText());
            assertEquals(1, desk.get("papers").intValue());
            assertFalse(desk.get("autoResearch").booleanValue());
            assertFalse(desk.get("busy").booleanValue());
            var opened = pool.cards().stream().filter(c -> c.id().equals(rejected.id())).findFirst().orElseThrow();
            assertEquals("F", opened.badge());
            assertEquals(room.paper.id(), opened.paperId());
            assertEquals(batch, pool.latestReveal().orElseThrow());
        }
    }
}
