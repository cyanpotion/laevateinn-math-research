package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioGoalSessionTest {
    private static void press(ResearchSession room, String id) {
        room.execute("press", JSON.createObjectNode().put("id", id));
    }

    private static String edit(ResearchSession room, String input) {
        var displayed = new AtomicReference<String>();
        room.editor = (title, initial, accept) -> {
            displayed.set(initial);
            if (input != null) accept.accept(input);
        };
        var button = room.state().path("controls").valueStream()
                .filter(c -> c.path("id").asText().equals("target_rate")).findFirst().orElseThrow();
        var point = JSON.createObjectNode().put("x", button.get("x").intValue()).put("y", button.get("y").intValue());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean());
        return displayed.get();
    }

    @Test void rejectedEditsLeaveTheConfirmedPercentageOnBothScreensAfterRestart(@TempDir Path home)
            throws Exception {
        var profile = home.resolve("profile");
        String id;
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "pool");
            room.execute("add_topic", JSON.createObjectNode().put("title", "Trees").put("question", "Count leaves"));
            press(room, "start");
            id = room.paper.id();
            press(room, "paper_tools");
            press(room, "manuscript");
            assertEquals("70%", edit(room, "　８３\u202f％\u00a0"));
            press(room, "research_record");
            for (String invalid : List.of("", " \t　", "１０１％", "-1%", "8 3％")) {
                assertEquals("83%", edit(room, invalid));
                assertEquals(83, StudioGoal.target(profile, id));
            }
        }
        try (var reopened = new ResearchSession(home, profile, false)) {
            press(reopened, "library");
            press(reopened, "book_0");
            assertEquals(id, reopened.paper.id());
            press(reopened, "paper_tools");
            press(reopened, "manuscript");
            assertEquals("83%", edit(reopened, null));
            press(reopened, "research_record");
            assertEquals("83%", edit(reopened, null));
        }
    }
}
