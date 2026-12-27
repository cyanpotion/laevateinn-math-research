package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioScheduleTest {
    @TempDir Path root;

    @Test void nativeEditorPersistsSettingsAndThePaperKeepsItsOwnLimit() throws Exception {
        Path home = root.resolve("game");
        Path profile = root.resolve("profile");
        try (var room = new ResearchSession(home, profile, true)) {
            assertEquals(new StudioSchedule(2, 10), room.schedule);
            room.execute("press", JSON.createObjectNode().put("id", "settings"));
            assertThrows(IllegalArgumentException.class, () -> room.execute("press",
                    JSON.createObjectNode().put("id", "schedule")));
            room.editor = (title, form, accept) -> accept.accept(form.replace("论文=2", "论文=４").replace("轮次=10", "轮次=3"));
            var button = room.state().path("controls").valueStream()
                    .filter(c -> c.path("id").asText().equals("schedule")).findFirst().orElseThrow();
            assertTrue(button.path("nativeOnly").asBoolean());
            assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", button.path("x").asInt())
                    .put("y", button.path("y").asInt())).path("ok").asBoolean());
            assertEquals(new StudioSchedule(4, 3), room.schedule);
        }
        try (var room = new ResearchSession(home, profile, true)) {
            assertEquals(new StudioSchedule(4, 3), room.schedule);
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            room.execute("add_topic", JSON.createObjectNode().put("title", "Tree diameter")
                    .put("question", "Which two vertices are farthest apart in a tree?"));
            room.execute("press", JSON.createObjectNode().put("id", "start"));
            assertEquals(3, room.run.limit());
            room.schedule.save(profile, "并行论文=2\n每步轮次=7");
            assertEquals(3, room.notebook.run(room.paper.id()).orElseThrow().limit());
        }
    }

    @Test void staleOrInvalidSettingsNeverReplaceSavedLimits() throws Exception {
        var first = StudioSchedule.load(root);
        var next = first.save(root, "并行论文=1\r\n每步轮次=999");
        assertThrows(IOException.class, () -> first.save(root, first.template()));
        for (String bad : new String[]{"并行论文=0\n每步轮次=4", "并行论文=65\n每步轮次=1",
                "并行论文=5\n每步轮次=0", "并行论文=1\n每步轮次=1000", "并行论文=2\n每步轮次=10\n未知=1"}) {
            assertThrows(IOException.class, () -> next.save(root, bad));
        }
        assertEquals(next, StudioSchedule.load(root));
        var file = root.resolve("studio/schedule.txt");
        Files.writeString(file, "broken");
        assertThrows(IOException.class, () -> StudioSchedule.load(root));
        assertThrows(IOException.class, () -> first.save(root, first.template()));
        assertEquals("broken", Files.readString(file));
    }
}
