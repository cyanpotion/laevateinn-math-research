package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioFolderTest {
    @Test void onlyLocalReadersCanOpenOrCopyTheCheckedDirectory(@TempDir Path root) throws Exception {
        try (var room = new ResearchSession(root.resolve("研究室 Læ"), root.resolve("档案"), true)) {
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            room.execute("add_topic", JSON.createObjectNode().put("title", "Trees").put("question", "How many leaves?"));
            room.execute("press", JSON.createObjectNode().put("id", "start"));
            room.execute("press", JSON.createObjectNode().put("id", "paper_tools"));
            var folder = room.paper.directory();
            assertTrue(Files.isDirectory(folder.resolve(".git")));
            var opened = new ArrayList<Path>();
            var displayed = new ArrayList<String>();
            room.fileManager = opened::add;
            room.editor = (title, text, confirm) -> {
                assertTrue(title.contains("Ctrl+C"));
                displayed.add(text);
                confirm.accept("edited");
            };
            var control = room.state().path("controls").valueStream()
                    .filter(c -> c.path("id").asText().equals("folder")).findFirst().orElseThrow();
            assertTrue(control.path("nativeOnly").asBoolean());
            var point = JSON.createObjectNode().put("x", control.path("x").asInt()).put("y", control.path("y").asInt());
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
            assertThrows(IllegalArgumentException.class, () -> room.execute("press", JSON.createObjectNode().put("id", "folder")));
            assertTrue(opened.isEmpty());
            assertTrue(displayed.isEmpty());
            assertTrue(room.input("ui_click", point).path("ok").asBoolean());
            assertEquals(java.util.List.of(folder), opened);
            assertTrue(displayed.isEmpty());
            room.fileManager = ignored -> { throw new UnsupportedOperationException("private detail"); };
            assertTrue(room.input("ui_click", point).path("ok").asBoolean());
            room.fileManager = ignored -> { throw new IOException("private detail"); };
            assertTrue(room.input("ui_click", point).path("ok").asBoolean());
            assertEquals(java.util.List.of(folder.toString(), folder.toString()), displayed);
            assertFalse(room.message.contains("private"));
            assertFalse(room.message.contains(folder.toString()));
            assertFalse(room.state().toString().contains(folder.getFileName().toString()));
            assertTrue(Files.isDirectory(folder));
            assertEquals(folder, room.notebook.store().open(room.paper.id()).directory());
        }
    }
}
