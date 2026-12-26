package com.xenoamess.cyan_potion.laevateinn;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioTouchTest {
    private static final List<String> OBJECTS = List.of("face", "clip", "greenbook", "bookmark");

    @Test void roomBookmarkSharesTheLectureExampleWithoutStartingAQuizOrProject(@TempDir Path home)
            throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            double initial = session.career.affection();
            for (String id : List.of("bookmark", "clip", "bookmark", "face", "bookmark", "bookmark")) {
                session.execute("press", JSON.createObjectNode().put("id", id));
            }
            assertTrue(session.message.contains("A—O—B"));
            assertTrue(session.message.contains("C—O—D"));
            assertTrue(session.message.contains("没有公共边"));
            assertEquals("ROOM", session.state().path("screen").asText());
            assertFalse(session.state().path("busy").asBoolean());
            assertEquals(0, session.state().path("papers").asInt());
            assertEquals(initial, session.career.affection());
        }
    }

    @Test void trustThresholdsIncludeFractionalProgressAndNewProfilesStayReserved() {
        for (String id : OBJECTS) {
            String initial = StudioTouch.line(id, 0, 0);
            for (double unknown : new double[]{-0.5, Double.NaN, Double.POSITIVE_INFINITY}) {
                assertEquals(initial, StudioTouch.line(id, unknown, 0));
            }
            for (double start : new double[]{3, 10, 30, 50}) {
                String line = StudioTouch.line(id, start, 0);
                assertNotEquals(line, StudioTouch.line(id, start - 0.25, 0));
                assertEquals(line, StudioTouch.line(id, start + 0.25, 0));
            }
            assertEquals(StudioTouch.line(id, 50, 0), StudioTouch.line(id, 500, 0));
        }
        assertTrue(StudioTouch.line("face", 0, 0).contains("眼镜"));
        assertTrue(StudioTouch.line("greenbook", 0, 0).contains("誊本"));
        assertTrue(StudioTouch.line("greenbook", 50, 0).contains("留"));
    }

    @Test void fiveDistinctShortLinesPerObjectAndStageAreStableAndFitTheOneLineCaption() {
        var used = new HashSet<String>();
        for (String id : OBJECTS) {
            for (double stage : new double[]{0, 3, 10, 30, 50}) {
                for (int count = 0; count < 5; count++) {
                    String line = StudioTouch.line(id, stage, count);
                    assertTrue(used.add(line), line);
                    assertFalse(line.isBlank());
                    assertTrue(line.length() <= 36 && line.lines().count() == 1, line);
                    assertEquals(line, StudioTouch.line(id, stage, count + 5));
                }
                assertNotEquals(StudioTouch.line(id, stage, Integer.MAX_VALUE),
                        StudioTouch.line(id, stage, Integer.MIN_VALUE));
            }
        }
        assertEquals("", StudioTouch.line(null, 0, 0));
        assertEquals("", StudioTouch.line("desk", 50, 1));
    }
}
