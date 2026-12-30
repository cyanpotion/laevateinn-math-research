package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_A;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

/** Headless studio controls with local topic records and no account or model request. */
final class StudioDeckJourneyTest {
    @TempDir Path home;

    private static void click(ResearchSession room, String... ids) {
        for (String id : ids) {
            var button = room.state().required("controls").valueStream()
                    .filter(c -> id.equals(c.path("id").asText())).findFirst()
                    .orElseThrow(() -> new AssertionError(id + " on " + room.screen));
            boolean local = id.equals("deck_filter") || id.startsWith("form_");
            assertEquals(local, button.required("nativeOnly").asBoolean(), id);
            var point = JSON.createObjectNode().put("x", button.required("x").asInt())
                    .put("y", button.required("y").asInt());
            if (local) {
                assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point), id);
                assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
            } else {
                assertTrue(room.execute("ui_click", point).path("ok").asBoolean(), id);
            }
        }
    }

    private static void key(ResearchSession room, String key) {
        assertTrue(room.execute("ui_key", JSON.createObjectNode().put("key", key)).path("ok").asBoolean(), key);
    }

    private static boolean available(JsonNode state, String id) {
        return state.required("controls").valueStream().anyMatch(c -> id.equals(c.path("id").asText()));
    }

    private static void unavailable(ResearchSession room, String... ids) {
        for (String id : ids) {
            assertFalse(available(room.state(), id), id);
            assertThrows(IllegalArgumentException.class,
                    () -> room.execute("press", JSON.createObjectNode().put("id", id)), id);
        }
    }

    private static void page(ResearchSession room, String tab, int page, int count) {
        var state = room.state();
        assertEquals("POOL", state.required("screen").asText());
        assertTrue(state.required("deckOpen").asBoolean());
        assertEquals(tab, state.required("deckTab").asText());
        assertEquals(page, state.required("deckPage").asInt());
        int pages = Math.max(1, Math.ceilDiv(count, 6));
        assertEquals(pages, state.required("deckPages").asInt());
        assertEquals(count, state.required("deckCount").asInt());
        assertEquals(state.required("deckFiltered").asBoolean(), available(state, "deck_clear"));
        assertEquals(page > 1, available(state, "deck_prev"));
        assertEquals(page < pages, available(state, "deck_next"));
        for (int i = 0; i < 6; i++) {
            String id = "deck_row_" + i;
            assertEquals((page - 1) * 6 + i < count, available(state, id), id);
        }
        assertFalse(available(state, "card_detail"));
        assertFalse(available(state, "deck_back"));
        assertTrue(available(state, "deck_draw"));
    }

    private static void single(ResearchSession room, Card expected) {
        var state = room.state();
        assertEquals("POOL", state.required("screen").asText());
        assertFalse(state.required("deckOpen").asBoolean());
        assertTrue(available(state, "deck_open"));
        assertTrue(available(state, "card_detail"));
        assertFalse(available(state, "deck_row_0"));
        assertEquals(expected, room.cards.get(room.selected));
        assertEquals(expected.badge(), state.required("badge").asText());
        assertFalse(state.required("busy").asBoolean());
    }

    private static void detail(ResearchSession room, int row, Card expected) {
        click(room, "deck_row_" + row);
        single(room, expected);
        click(room, "card_detail");
        assertEquals("CARD", room.state().required("screen").asText());
        assertEquals(expected, room.cards.get(room.selected));
        assertTrue(available(room.state(), "card_close"));
    }

    @Test void emptyDeckCanVisitTheDrawPageAndReturnWithoutDrawing() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            click(room, "pool");
            page(room, "ALL", 1, 0);
            unavailable(room, "deck_row_0", "deck_prev", "deck_next", "start", "trash", "deck_back");
            assertTrue(available(room.state(), "add"));
            click(room, "deck_draw");
            assertFalse(room.state().required("deckOpen").asBoolean());
            assertFalse(room.state().required("drawing").asBoolean());
            assertFalse(room.state().required("busy").asBoolean());
            click(room, "draw_pool_back");
            page(room, "ALL", 1, 0);
            click(room, "deck_tab_trash");
            page(room, "TRASH", 1, 0);
            key(room, "ESCAPE");
            assertEquals(ResearchSession.Screen.ROOM, room.screen);
            var inventory = room.notebook.topics().inventory();
            assertTrue(inventory.cards().isEmpty());
            assertTrue(inventory.batches().isEmpty());
        }
    }

    @Test void everyTabAndTheShortLastPageOpenTheRightCardAndReturnToTheSamePage() throws Exception {
        Path profile = home.resolve("profile");
        var pool = new TopicPool(profile, Path.of("math_research_public"));
        var batch = pool.accept(1, "图论", List.of(), """
                {"cutoff":"2026-01-01","candidates":[
                  {"title":"同构待核","question":"请核对前作中的树同构条件。","field":"图论",
                   "source":"https://example.org/tree","evidence":"第 1 节","overlap":"uncertain",
                   "points":[4,4,4,4,4,4,4,4],"confidence":"中","localDecision":true,"reason":"待核","condition":"查后作"},
                  {"title":"前作已覆盖","question":"已知路径的端点数。","field":"图论",
                   "source":"https://example.org/path","evidence":"第 2 节","overlap":"duplicate",
                   "points":[4,4,4,4,4,4,4,4],"confidence":"中","localDecision":true,"reason":"重复","condition":"查前提"}
                ]}
                """);
        assertEquals(List.of("待核", "F"), batch.discards().stream().map(Card::grade).toList());
        for (int i = 1; i <= 15; i++) pool.add("路径专题 " + i, "路径上选出 " + i + " 个点有几种方法？");
        try (var room = new ResearchSession(home, profile, false)) {
            click(room, "pool");
            page(room, "ALL", 1, 17);
            click(room, "deck_row_1");
            single(room, pool.cards().reversed().get(1));
            click(room, "trash", "next", "start");
            assertEquals(ResearchSession.Screen.DESK, room.screen);
            String paper = room.paper.id();
            var all = pool.cards().reversed();
            assertEquals(15, all.size());
            assertTrue(all.get(1).trashed());
            assertEquals(paper, all.get(3).paperId());
            click(room, "pool");
            page(room, "ALL", 1, 17);
            detail(room, 3, all.get(3));
            click(room, "card_close");
            single(room, all.get(3));
            click(room, "deck_open", "deck_next");
            page(room, "ALL", 2, 17);
            detail(room, 5, all.get(11));
            key(room, "ESCAPE");
            single(room, all.get(11));
            key(room, "ESCAPE");
            page(room, "ALL", 2, 17);
            click(room, "deck_draw", "draw_pool_back");
            page(room, "ALL", 2, 17);
            click(room, "deck_next");
            page(room, "ALL", 3, 17);
            unavailable(room, "deck_row_5", "deck_next");
            detail(room, 3, batch.discards().getFirst());
            unavailable(room, "start", "discard_rescue");
            click(room, "card_close");
            single(room, batch.discards().getFirst());
            assertTrue(room.state().required("discards").asBoolean());
            unavailable(room, "start", "discard_rescue");
            click(room, "deck_open");
            page(room, "ALL", 3, 17);
            detail(room, 4, batch.discards().getLast());
            unavailable(room, "start");
            key(room, "ESCAPE");
            single(room, batch.discards().getLast());
            assertTrue(available(room.state(), "discard_rescue"));
            key(room, "ESCAPE");
            page(room, "ALL", 3, 17);
            click(room, "deck_prev");
            page(room, "ALL", 2, 17);
            key(room, "HOME");
            page(room, "ALL", 1, 17);
            key(room, "END");
            page(room, "ALL", 3, 17);
            click(room, "deck_tab_trash");
            page(room, "TRASH", 1, 1);
            detail(room, 0, all.get(1));
            unavailable(room, "start");
            click(room, "card_close");
            single(room, all.get(1));
            assertTrue(room.state().required("trash").asBoolean());
            assertTrue(available(room.state(), "restore"));
            click(room, "deck_open");
            page(room, "TRASH", 1, 1);
            click(room, "deck_tab_f");
            page(room, "F", 1, 1);
            detail(room, 0, batch.discards().getLast());
            key(room, "ESCAPE");
            key(room, "ESCAPE");
            page(room, "F", 1, 1);
            click(room, "deck_tab_pending");
            page(room, "PENDING", 1, 1);
            detail(room, 0, batch.discards().getFirst());
            click(room, "card_close", "deck_open", "deck_tab_pool");
            page(room, "POOL", 1, 14);
            detail(room, 1, all.get(2));
            click(room, "card_close", "deck_open", "deck_tab_all");
            page(room, "ALL", 1, 17);
            detail(room, 3, all.get(3));
            click(room, "start");
            assertEquals(ResearchSession.Screen.DESK, room.screen);
            assertEquals(paper, room.paper.id());
            assertEquals(1, room.state().required("papers").asInt());
            assertEquals(all, pool.cards().reversed());
            assertEquals(batch.discards(), pool.discards());
        }
    }

    private static void filter(ResearchSession room, String conditions) {
        click(room, "deck_filter");
        assertTrue(room.form.showing());
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText(conditions);
        click(room, "form_confirm");
        assertFalse(room.form.showing());
    }

    @Test void nativeDeckFilterDoesNotReplaceTheSingleCardFilterOrSelection() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.nativeEditor();
            click(room, "pool");
            for (String name : List.of("树甲", "环乙", "树丙", "树丁")) {
                room.execute("add_topic", JSON.createObjectNode().put("title", name).put("question", name + "有几条边？"));
                assertEquals(name, room.cards.get(room.selected).title());
                single(room, room.notebook.topics().cards().getLast());
            }
            room.execute("filter_topics", JSON.createObjectNode().put("conditions", "关键词=树\n来源=手录"));
            click(room, "next");
            var original = room.cards;
            var selected = original.get(room.selected);
            assertEquals("树丙", selected.title());
            assertEquals(3, original.size());
            click(room, "deck_open");
            page(room, "ALL", 1, 4);
            unavailable(room, "deck_clear");
            room.execute("filter_topics", JSON.createObjectNode().put("conditions", "关键词=树丙"));
            page(room, "ALL", 1, 1);
            assertFalse(room.state().toString().contains("树丙"));
            assertThrows(IllegalArgumentException.class, () -> room.execute("filter_topics",
                    JSON.createObjectNode().put("conditions", "开题=非法")));
            click(room, "deck_filter", "form_cancel");
            page(room, "ALL", 1, 1);
            assertEquals(original, room.cards);
            assertEquals(selected, room.cards.get(room.selected));
            detail(room, 0, selected);
            click(room, "card_close");
            single(room, selected);
            assertTrue(room.state().required("poolFiltered").asBoolean());
            assertEquals(original, room.cards);
            click(room, "clear_topic_filter");
            assertEquals(4, room.cards.size());
            assertEquals(selected, room.cards.get(room.selected));
            click(room, "deck_open");
            page(room, "ALL", 1, 1);
            assertTrue(room.state().required("deckFiltered").asBoolean());
            filter(room, "关键词=环乙");
            page(room, "ALL", 1, 1);
            assertFalse(room.state().toString().contains("环乙"));
            var ring = room.notebook.topics().cards().get(1);
            detail(room, 0, ring);
            key(room, "ESCAPE");
            single(room, ring);
            key(room, "ESCAPE");
            page(room, "ALL", 1, 1);
            filter(room, "关键词=本机空结果");
            page(room, "ALL", 1, 0);
            assertFalse(room.state().toString().contains("本机空结果"));
            unavailable(room, "deck_row_0");
            click(room, "deck_clear");
            page(room, "ALL", 1, 4);
            assertFalse(room.state().required("deckFiltered").asBoolean());
            assertEquals(4, room.notebook.topics().cards().size());
        }
    }
}
