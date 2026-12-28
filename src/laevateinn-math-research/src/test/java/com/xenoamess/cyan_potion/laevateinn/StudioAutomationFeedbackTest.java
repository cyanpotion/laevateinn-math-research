package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioAutomationFeedbackTest {
    private static ObjectNode searchButton(ResearchSession room) {
        var button = room.state().path("controls").valueStream()
                .filter(control -> "chat_search".equals(control.path("id").textValue())).findFirst().orElseThrow();
        assertTrue(button.path("nativeOnly").asBoolean());
        return JSON.createObjectNode().put("x", button.get("x").intValue()).put("y", button.get("y").intValue());
    }

    @Test void rejectedSearchActionsPreserveTheRoomMessageAfterChatCloses(@TempDir Path home) throws IOException {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            String greeting = room.message;
            room.execute("press", JSON.createObjectNode().put("id", "chat"));
            var point = searchButton(room);
            var denied = assertThrows(IllegalArgumentException.class,
                    () -> room.execute("press", JSON.createObjectNode().put("id", "chat_search")));
            assertEquals("Research room action unavailable", denied.getMessage());
            assertEquals(greeting, room.message);
            var click = assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
            assertEquals(denied.getMessage(), click.getMessage());
            assertTrue(room.state().path("chatAutoSearch").asBoolean());
            room.execute("press", JSON.createObjectNode().put("id", "chat_close"));
            assertEquals(ResearchSession.Screen.ROOM, room.screen);
            assertEquals(greeting, room.message);
        }
    }

    @Test void localInputStillTogglesSearchAndReportsUnavailableActions(@TempDir Path home) throws IOException {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.execute("press", JSON.createObjectNode().put("id", "chat"));
            assertTrue(room.input("ui_click", searchButton(room)).path("ok").asBoolean());
            assertFalse(room.state().get("chatAutoSearch").booleanValue());
            assertFalse(room.input("ui_key", JSON.createObjectNode().put("key", "LEFT")).get("ok").booleanValue());
            assertTrue(room.message.contains("这次操作没有完成"));
        }
    }
}
