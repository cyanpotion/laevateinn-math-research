package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioShortcutTest {
    @TempDir Path home;

    private static void key(ResearchSession s, String name, String destination) {
        s.execute("ui_key", JSON.createObjectNode().put("key", name));
        assertEquals(destination, s.state().path("screen").asText(), name);
    }

    private static void press(ResearchSession s, String id) {
        s.execute("press", JSON.createObjectNode().put("id", id));
    }

    @Test void editOnlyAtDesktopAndNavigateWithEitherBindingAfterRestart() throws Exception {
        var profile = home.resolve("profile");
        try (var s = new ResearchSession(home, profile, true)) {
            key(s, "F2", "POOL");
            key(s, "ALT+1", "ROOM");
            press(s, "more");
            press(s, "guide");
            assertThrows(IllegalArgumentException.class, () -> press(s, "keymap"));
            var button = s.state().path("controls").valueStream()
                    .filter(c -> "keymap".equals(c.path("id").asText())).findFirst().orElseThrow();
            var click = JSON.createObjectNode().put("x", button.get("x").asInt()).put("y", button.get("y").asInt());
            assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", click));
            s.editor = (title, initial, accept) -> accept.accept(initial.replace("操作手册=无", "操作手册=F2"));
            assertTrue(s.input("ui_click", click).get("ok").asBoolean());
            assertEquals("pool", s.state().path("shortcuts").path("F2").asText());
            s.editor = (title, initial, accept) -> accept.accept(initial.replace("思维池=F2、Alt+2", "思维池=Alt+2")
                    .replace("操作手册=无", "操作手册=F2").replace("研究状态=无", "研究状态=Alt+9")
                    .replace("更多功能=无", "更多功能=F12"));
            assertTrue(s.input("ui_click", click).get("ok").asBoolean());
            assertEquals("guide", s.state().path("shortcuts").path("F2").asText());
            key(s, "ALT+2", "POOL");
            key(s, "F2", "GUIDE");
            key(s, "ALT+9", "RESOURCES");
            key(s, "F12", "MORE");
        }
        try (var s = new ResearchSession(home, profile, false)) {
            key(s, "F2", "GUIDE");
            key(s, "F1", "ROOM");
            key(s, "F12", "MORE");
            key(s, "ESCAPE", "ROOM");
            press(s, "story");
            assertTrue(s.state().path("shortcuts").isEmpty());
            key(s, "ALT+9", "STORY");
        }
        try (var s = StudioPrologue.openDesktop(home.resolve("new-room"), home.resolve("new-player"))) {
            assertTrue(s.state().path("shortcuts").isEmpty());
            key(s, "F2", "PROLOGUE");
            key(s, "ESCAPE", "ROOM");
        }
    }
}
