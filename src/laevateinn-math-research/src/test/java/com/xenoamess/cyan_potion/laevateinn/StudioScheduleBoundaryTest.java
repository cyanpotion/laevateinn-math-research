package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioScheduleBoundaryTest {
    @TempDir Path profile;

    @Test void commentsCannotSwallowAnInvalidDuplicateAfterALineBreak() throws IOException {
        var saved = StudioSchedule.INITIAL.save(profile, "并行论文=1\u2028每步轮次=1");
        for (var lineBreak : List.of("\n", "\r\n", "\r", "\u2028", "\u2029", "\u0085")) {
            String form = "# 调度" + lineBreak + "并行论文=65\n并行论文=64\n每步轮次=999";
            assertThrows(IOException.class, () -> saved.save(profile, form));
            assertEquals(saved, StudioSchedule.load(profile));
        }
    }

    @Test void restartShowsBothUpperBoundsAndInvalidEditsKeepBothLimits(@TempDir Path home) throws IOException {
        var maximum = StudioSchedule.INITIAL.save(profile, "并行论文=６４\r\n每步轮次=９９９");
        assertEquals(new StudioSchedule(64, 999), maximum);
        try (var room = new ResearchSession(home, profile, false)) {
            assertEquals(maximum, room.schedule);
            room.execute("press", JSON.createObjectNode().put("id", "settings"));
            var button = room.state().path("controls").valueStream()
                    .filter(c -> "schedule".equals(c.path("id").asText())).findFirst().orElseThrow();
            var at = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
            for (var invalid : List.of("并行论文=６５\n每步轮次=1", "并行论文=1\n每步轮次=１０００", "")) {
                room.editor = (title, form, accept) -> {
                    assertEquals(maximum.template(), form);
                    accept.accept(invalid);
                };
                assertTrue(room.input("ui_click", at).path("ok").asBoolean());
                assertTrue(room.message.contains("未更新"));
                assertEquals(maximum, room.schedule);
                assertEquals(maximum, StudioSchedule.load(profile));
            }
        }
    }

    @Test void damagedRecordsCannotBeReplacedFromStartupFallback() throws IOException {
        var file = Files.createDirectories(profile.resolve("studio")).resolve("schedule.txt");
        for (var damaged : List.of("", "并行论文=2\n每步轮次=10", "并行论文=65\n每步轮次=10\n", "x".repeat(129))) {
            Files.writeString(file, damaged);
            assertThrows(IOException.class, () -> StudioSchedule.load(profile));
            assertThrows(IOException.class,
                    () -> StudioSchedule.INITIAL.save(profile, "并行论文=1\n每步轮次=1"));
            assertEquals(damaged, Files.readString(file));
        }
    }
}
