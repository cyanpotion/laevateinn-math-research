package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioSkinGalleryTest {
    @TempDir Path home;

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean());
    }

    private static void key(ResearchSession room, String key) {
        assertTrue(room.execute("ui_key", JSON.createObjectNode().put("key", key)).path("ok").asBoolean());
    }

    private static JsonNode find(ResearchSession room, String id) {
        return room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow();
    }

    @Test void controlsPreviewEverySkinAndEveryBadgeWithoutCreatingData() throws Exception {
        Path profile = home.resolve("user");
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "pool");
            press(room, "card_skins");
            assertEquals("CARD_SKINS", room.state().path("screen").textValue());
            assertTrue(room.state().path("shortcuts").isEmpty());
            var controls = room.state().path("controls");
            assertEquals(19, controls.size());
            for (var control : controls) assertFalse(control.path("nativeOnly").asBoolean());
            for (var skin : StudioCardSkin.values()) {
                var point = find(room, "skin_pick_" + skin.key());
                room.execute("ui_click", JSON.createObjectNode().put("x", point.get("x").asInt())
                        .put("y", point.get("y").asInt()));
                assertEquals(skin.key(), room.state().path("skinPreview").textValue());
                assertEquals("campus", room.state().path("cardSkin").textValue());
            }
            for (var view : List.of("a", "b", "c", "d", "f", "x", "back")) {
                press(room, "skin_view_" + view);
                assertEquals(view, room.state().path("skinView").textValue());
            }
            assertThrows(IllegalArgumentException.class, () -> press(room, "skin_pick_unknown"));
            assertThrows(IllegalArgumentException.class, () -> press(room, "start"));
            press(room, "skin_cancel");
            assertEquals("POOL", room.state().path("screen").textValue());
            assertFalse(room.state().has("skinPreview"));
            assertTrue(room.cards.isEmpty() && room.papers.isEmpty());
            assertFalse(Files.exists(profile.resolve("studio/card-skin.txt")));
        }
    }

    @Test void discardPreviewSharesTheKeyboardCycleAndKeepsTheSelectedSkin() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("user"), false)) {
            press(room, "pool");
            press(room, "card_skins");
            var point = find(room, "skin_view_f");
            room.execute("ui_click", JSON.createObjectNode().put("x", point.path("x").asInt())
                    .put("y", point.path("y").asInt()));
            assertEquals("f", room.state().path("skinView").textValue());
            press(room, "skin_pick_ink");
            assertEquals("f", room.state().path("skinView").textValue());
            for (var view : List.of("x", "back", "a", "b", "c", "d", "f")) {
                key(room, view.equals("f") ? "SPACE" : "TAB");
                assertEquals(view, room.state().path("skinView").textValue());
                assertEquals("ink", room.state().path("skinPreview").textValue());
            }
            key(room, "ENTER");
            assertEquals("ink", room.state().path("cardSkin").textValue());
            assertTrue(room.notebook.topics().cards().isEmpty());
            assertTrue(room.notebook.topics().batches().isEmpty());
        }
    }

    @Test void keyboardAndMouseShareSelectionAndDoNotAlterTheOriginalCard() throws Exception {
        Path profile = home.resolve("user");
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "pool");
            room.execute("add_topic", JSON.createObjectNode().put("title", "Tree").put("question", "How tall?"));
            var original = room.cards;
            press(room, "card_skins");
            key(room, "LEFT");
            assertEquals("chalk", room.state().path("skinPreview").textValue());
            key(room, "UP");
            assertEquals("ink", room.state().path("skinPreview").textValue());
            key(room, "TAB");
            assertEquals("b", room.state().path("skinView").textValue());
            key(room, "ESCAPE");
            assertEquals("campus", room.state().path("cardSkin").textValue());
            press(room, "card_skins");
            key(room, "RIGHT");
            key(room, "DOWN");
            key(room, "SPACE");
            key(room, "ENTER");
            assertEquals("POOL", room.state().path("screen").textValue());
            assertEquals("folded", room.state().path("cardSkin").textValue());
            assertEquals(original, room.cards);
            assertEquals(0, room.state().path("papers").intValue());
            assertThrows(IllegalArgumentException.class, () -> press(room, "skin_apply"));
        }
        try (var room = new ResearchSession(home, profile, false)) {
            assertEquals("folded", room.state().path("cardSkin").textValue());
            press(room, "pool");
            press(room, "card_skins");
            assertEquals("folded", room.state().path("skinPreview").textValue());
            assertEquals("a", room.state().path("skinView").textValue());
            press(room, "skin_pick_campus");
            press(room, "skin_apply");
            assertEquals(StudioCardSkin.CAMPUS, StudioCardSkin.load(profile));
            assertEquals("X", room.state().path("badge").textValue());
        }
    }

    @Test void anUnwritablePreferenceKeepsTheCurrentSkinAndLetsThePlayerCancel() throws IOException {
        Path profile = home.resolve("user");
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "pool");
            press(room, "card_skins");
            press(room, "skin_pick_print");
            Path target = Files.createDirectories(profile.resolve("studio/card-skin.txt"));
            assertThrows(IllegalArgumentException.class, () -> press(room, "skin_apply"));
            assertEquals("CARD_SKINS", room.state().path("screen").asText());
            assertEquals("campus", room.state().path("cardSkin").asText());
            assertEquals("print", room.state().path("skinPreview").asText());
            assertTrue(Files.isDirectory(target));
            press(room, "skin_cancel");
            assertEquals("POOL", room.state().path("screen").asText());
        }
    }
}
