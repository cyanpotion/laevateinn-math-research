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
            assertEquals(new StudioSchedule(-1, -1), room.schedule);
            room.execute("press", JSON.createObjectNode().put("id", "settings"));
            assertThrows(IllegalArgumentException.class, () -> room.execute("press",
                    JSON.createObjectNode().put("id", "schedule")));
            room.editor = (title, form, accept) -> accept.accept(
                    form.replace("论文=不限", "论文=４").replace("轮次=不限", "轮次=3"));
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

    @Test void unlimitedIsTheDefaultAndRoundTripsIndependentlyForEachField() throws IOException {
        var settings = StudioSchedule.load(root);
        var file = root.resolve("studio/schedule.txt");
        assertEquals(new StudioSchedule(-1, -1), settings);
        assertEquals("不限", settings.parallelText());
        assertEquals("不限", settings.attemptsText());
        assertTrue(settings.template().endsWith("并行论文=不限\n每步轮次=不限\n"));
        assertTrue(Files.notExists(file));
        for (var expected : new StudioSchedule[]{
                new StudioSchedule(-1, Integer.MAX_VALUE), new StudioSchedule(Integer.MAX_VALUE, -1),
                new StudioSchedule(Integer.MAX_VALUE, Integer.MAX_VALUE), StudioSchedule.INITIAL}) {
            settings.save(root, expected.template());
            settings = StudioSchedule.load(root);
            assertEquals(expected, settings);
            assertEquals("并行论文=" + settings.parallelText() + "\n每步轮次=" + settings.attemptsText() + "\n",
                    Files.readString(file));
        }
        assertEquals("并行论文=不限\n每步轮次=不限\n", Files.readString(file));
    }

    @Test void existingFiniteSettingsSurviveTheDefaultChange() throws IOException {
        var file = Files.createDirectories(root.resolve("studio")).resolve("schedule.txt");
        String previous = "并行论文=2\n每步轮次=10\n";
        Files.writeString(file, previous);
        var settings = StudioSchedule.load(root);
        assertEquals(new StudioSchedule(2, 10), settings);
        assertEquals("2", settings.parallelText());
        assertEquals("10", settings.attemptsText());
        assertThrows(IOException.class, () -> StudioSchedule.INITIAL.save(root, StudioSchedule.INITIAL.template()));
        settings.save(root, settings.template());
        assertEquals(previous, Files.readString(file));
    }

    @Test void staleOrInvalidSettingsNeverReplaceSavedLimits() throws Exception {
        var first = StudioSchedule.load(root);
        var next = first.save(root, "并行论文=1\r\n每步轮次=999");
        assertThrows(IOException.class, () -> first.save(root, first.template()));
        for (int invalid : new int[]{0, -2, Integer.MIN_VALUE}) {
            assertThrows(IllegalArgumentException.class, () -> new StudioSchedule(invalid, -1));
            assertThrows(IllegalArgumentException.class, () -> new StudioSchedule(-1, invalid));
        }
        for (String bad : new String[]{"0", "-2", "2147483648", "不限1", "", "不限\n未知=1"}) {
            assertThrows(IOException.class, () -> next.save(root, "并行论文=" + bad + "\n每步轮次=不限"));
            assertThrows(IOException.class, () -> next.save(root, "并行论文=不限\n每步轮次=" + bad));
        }
        assertEquals(next, StudioSchedule.load(root));
        var file = root.resolve("studio/schedule.txt");
        Files.writeString(file, "broken");
        assertThrows(IOException.class, () -> StudioSchedule.load(root));
        assertThrows(IOException.class, () -> first.save(root, first.template()));
        assertEquals("broken", Files.readString(file));
    }
}
