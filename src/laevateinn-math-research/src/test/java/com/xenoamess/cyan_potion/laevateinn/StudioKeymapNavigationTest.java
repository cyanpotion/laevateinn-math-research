package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioKeymapNavigationTest {
    @Test void savedHintAndAllNineDestinationsSurviveAConflictingEdit(@TempDir Path home) throws IOException {
        Path profile = home.resolve("profile");
        try (var room = new ResearchSession(home, profile, false)) {
            room.execute("press", JSON.createObjectNode().put("id", "more"));
            room.execute("press", JSON.createObjectNode().put("id", "guide"));
            var button = room.state().path("controls").valueStream()
                    .filter(c -> "keymap".equals(c.path("id").asText())).findFirst().orElseThrow();
            var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
            room.editor = (title, form, save) -> save.accept("""
                    研究室=Alt+1
                    思维池=alt+9，f12
                    论文书架=F2
                    研究设置=F3
                    更多功能=F4
                    窗边日常=F5
                    研究成就=F6
                    研究状态=F7
                    操作手册=F8
                    """);
            assertTrue(room.input("ui_click", point).path("ok").asBoolean());
            assertTrue(room.message.contains("F12、Alt+9"), room.message);
            var saved = StudioKeymap.load(profile);
            assertEquals("F12、Alt+9", saved.keys("pool"));
            var shortcuts = room.state().path("shortcuts");
            assertEquals(10, shortcuts.size());

            room.editor = (title, form, save) -> {
                assertEquals(saved.template(), form);
                save.accept(form.replace("论文书架=F2", "论文书架=F2,alt+9"));
            };
            assertTrue(room.input("ui_click", point).path("ok").asBoolean());
            for (String conflict : List.of("ALT+9", "思维池", "论文书架")) {
                assertTrue(room.message.contains(conflict), room.message);
            }
            assertEquals(saved.template(), StudioKeymap.load(profile).template());

            var keys = List.of("F12", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "ALT+1", "ALT+9");
            var pages = List.of("pool", "library", "settings", "more", "daily", "career", "resources",
                    "guide", "room", "pool");
            for (int i = 0; i < keys.size(); i++) {
                String key = keys.get(i);
                String page = pages.get(i);
                assertEquals(page, shortcuts.path(key).asText(), key);
                room.execute("ui_key", JSON.createObjectNode().put("key", key));
                var state = room.state();
                assertEquals(page.toUpperCase(Locale.ROOT), state.path("screen").asText(), key);
                assertEquals(shortcuts, state.path("shortcuts"), key);
            }
        }
    }
}
