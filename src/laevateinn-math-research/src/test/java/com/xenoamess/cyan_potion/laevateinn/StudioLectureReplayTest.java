package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;

import static com.xenoamess.cyan_potion.laevateinn.ResearchSession.Screen.*;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioLectureReplayTest {
    @TempDir Path home;

    private static void press(ResearchSession session, String id) {
        session.execute("press", JSON.createObjectNode().put("id", id));
    }

    private static void key(ResearchSession session, String key) {
        session.execute("ui_key", JSON.createObjectNode().put("key", key));
    }

    private static void doubleClick(ResearchSession session, String id, int offsetY) {
        for (var button : session.state().path("controls")) {
            if (!id.equals(button.path("id").asText())) continue;
            var point = JSON.createObjectNode().put("x", button.path("x").asInt())
                    .put("y", button.path("y").asInt() + offsetY);
            session.execute("ui_click", point);
            session.execute("ui_click", point);
            return;
        }
        fail("Missing control " + id);
    }

    @Test void openingTheLectureTwiceDoesNotChooseALevel() throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            press(session, "daily");
            doubleClick(session, "lecture", 0);
            assertEquals(LECTURE, session.screen);
            // The bottom edge of the last option must also miss the next-page button.
            doubleClick(session, "lecture_3", 18);
            assertEquals(REPORT, session.screen);
            assertEquals(0, session.reportPage);
        }
    }

    @Test void closingTheHandoutTwiceStopsAtTheLevelPicker() throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            press(session, "daily");
            press(session, "lecture");
            press(session, "lecture_2");
            key(session, "RIGHT");
            doubleClick(session, "report_close", 0);
            assertEquals(LECTURE, session.screen);
            doubleClick(session, "daily", 0);
            assertEquals(DAILY, session.screen);
        }
    }

    // Compare just the rendered board, excluding the changing title and page controls.
    private static int[] board(ResearchSession session) {
        return session.render().getRGB(80, 176, 752, 470, null, 0, 752);
    }

    @Test void pageBoundariesBacktrackingAndReplayKeepTheSameOpeningBoard() throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            press(session, "daily");
            press(session, "lecture");
            press(session, "lecture_2");
            var opening = board(session);
            key(session, "LEFT");
            assertArrayEquals(opening, board(session));
            press(session, "report_next");
            var proof = board(session);
            assertFalse(Arrays.equals(opening, proof));
            key(session, "RIGHT");
            var answer = board(session);
            assertFalse(Arrays.equals(proof, answer));
            key(session, "RIGHT");
            assertArrayEquals(answer, board(session));
            press(session, "report_prev");
            assertArrayEquals(proof, board(session));
            key(session, "ESCAPE");
            press(session, "lecture_2");
            assertArrayEquals(opening, board(session));
            key(session, "RIGHT");
            assertArrayEquals(proof, board(session));
            press(session, "report_close");
            press(session, "lecture_3");
            assertArrayEquals(opening, board(session));
            key(session, "RIGHT");
            assertFalse(Arrays.equals(proof, board(session)));
            key(session, "ESCAPE");
            key(session, "ESCAPE");
            assertEquals(DAILY, session.screen);
        }
    }
}
