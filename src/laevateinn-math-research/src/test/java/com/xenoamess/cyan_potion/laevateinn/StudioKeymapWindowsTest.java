package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioKeymapWindowsTest {
    private static Path bindGuide(Path profile) throws IOException {
        var map = StudioKeymap.load(profile);
        map.save(profile, map.template().replace("思维池=F2、Alt+2", "思维池=Alt+2")
                .replace("操作手册=无", "操作手册=F2"));
        return profile.resolve("studio/keymap.txt");
    }

    private static void key(ResearchSession room, String key, String screen) {
        room.execute("ui_key", JSON.createObjectNode().put("key", key));
        assertEquals(screen, room.state().path("screen").asText(), key);
    }

    @Test void windowsLineEndingsPreserveTheGuideBindingAndEditorConflictChecks(@TempDir Path home)
            throws IOException {
        var profile = home.resolve("player");
        var file = bindGuide(profile);
        String windows = Files.readString(file).replace("\n", "\r\n");
        Files.writeString(file, windows);
        try (var room = new ResearchSession(home, profile, true)) {
            key(room, "F2", "GUIDE");
            var edit = room.state().path("controls").valueStream()
                    .filter(c -> "keymap".equals(c.path("id").asText())).findFirst().orElseThrow();
            var point = JSON.createObjectNode().put("x", edit.get("x").asInt()).put("y", edit.get("y").asInt());
            room.editor = (title, form, save) -> save.accept(form.replace("更多功能=无", "更多功能=Esc"));
            assertTrue(room.input("ui_click", point).path("ok").asBoolean());
            assertEquals(windows, Files.readString(file));
            key(room, "ESCAPE", "MORE");
            key(room, "F2", "GUIDE");
            room.editor = (title, form, save) -> save.accept(form.replace("更多功能=无", "更多功能=F8"));
            assertTrue(room.input("ui_click", point).path("ok").asBoolean());
            key(room, "F8", "MORE");
            key(room, "ESCAPE", "ROOM");
            key(room, "ALT+2", "POOL");
        }
        assertEquals("more", StudioKeymap.load(profile).action("F8"));
    }

    @Test void bomDoesNotChangeBindingsOrHideConcurrentChangesAndConflicts(@TempDir Path profile)
            throws IOException {
        var file = bindGuide(profile);
        String canonical = Files.readString(file);
        String windows = "\uFEFF" + canonical.replace("\n", "\r\n");
        Files.writeString(file, windows);
        var opened = StudioKeymap.load(profile);
        assertEquals("guide", opened.action("F2"));
        assertEquals(windows, Files.readString(file));
        Files.writeString(file, canonical);
        assertThrows(IOException.class, () -> opened.save(profile, "清空全部"));
        assertEquals(canonical, Files.readString(file));
        String conflict = windows.replace("more=无", "more=F2");
        Files.writeString(file, conflict);
        assertThrows(IOException.class, () -> StudioKeymap.load(profile));
        assertEquals(conflict, Files.readString(file));
    }
}
