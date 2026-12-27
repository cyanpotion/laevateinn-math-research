package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Headless offline journey through the same controls and hit tests as the desktop room. */
final class StudioRoomInteractionTest {
    private static final List<String> TOUCH = List.of("face", "clip", "greenbook", "bookmark");
    @TempDir Path home;

    @Test void privateRoomSettingsSurviveReopeningAndLeaveTheResearchDeskUsable() throws Exception {
        Path profile = home.resolve("player");
        var canvas = new StudioCanvas();
        var touchPoints = new HashMap<String, JsonNode>();
        int[] lit;
        try (var session = new ResearchSession(home, profile, false)) {
            at(session, "ROOM");
            lit = windowLight(canvas, session);
            for (String id : TOUCH) {
                var button = control(session, id);
                var point = JSON.createObjectNode().put("x", button.get("x").asInt()).put("y", button.get("y").asInt());
                touchPoints.put(id, point);
                assertTrue(session.execute("ui_click", point).path("ok").asBoolean());
                assertEquals(StudioTouch.line(id, 0, 0), session.message);
            }
            go(session, "daily", "DAILY");
            assertTrue(control(session, "room_options").path("nativeOnly").asBoolean());
            assertThrows(IllegalArgumentException.class, () -> press(session, "room_options"));
            assertFalse(Files.exists(profile.resolve("studio/room.txt")));
        }

        // The preference editor is desktop-only. Seed the next launch via its actual save routine.
        StudioRoomOptions.save(profile, "触碰=关\n动态光照=关\n按时问候=关");
        try (var session = new ResearchSession(home, profile, false)) {
            at(session, "ROOM");
            var unlit = windowLight(canvas, session);
            assertFalse(Arrays.equals(lit, unlit), "The room still renders the timed light layer");
            assertEquals("研究室已就绪。", session.message);
            for (var point : touchPoints.values()) {
                assertTrue(session.execute("ui_click", point).path("ok").asBoolean());
                assertEquals("研究室已就绪。", session.message);
            }
            for (String id : TOUCH) {
                assertNull(control(session, id));
                assertThrows(IllegalArgumentException.class, () -> press(session, id));
            }
            go(session, "notebook", "POOL");
            assertTrue(session.execute("add_topic", JSON.createObjectNode().put("title", "Tree paths")
                    .put("question", "Do two longest paths in a tree meet?")).path("ok").asBoolean());
            go(session, "start", "DESK");
            save(session, "Fix a finite tree.", 1);
            String paper = session.paper.id();
            var expected = snapshot();
            Path inbox = home.relativize(profile.resolve("studio/post.json"));
            assertFalse(expected.containsKey(inbox));
            go(session, "room", "ROOM");
            go(session, "daily", "DAILY");
            go(session, "post", "POST");
            var delivered = List.copyOf(session.letters);
            assertFalse(delivered.isEmpty());
            // The first visit delivers letters. Only this one new profile file may change.
            var firstVisit = snapshot();
            assertNotNull(firstVisit.get(inbox));
            expected.put(inbox, firstVisit.get(inbox));
            assertEquals(expected, firstVisit);
            go(session, "daily", "DAILY");
            go(session, "post", "POST");
            assertEquals(delivered, session.letters);
            assertEquals(expected, snapshot(), "Reopening the inbox must not duplicate or rewrite letters");
            go(session, "daily", "DAILY");
            for (String id : List.of("calendar", "moment")) {
                go(session, id, "REPORT");
                assertFalse(session.report.isBlank());
                go(session, "report_close", "DAILY");
            }
            go(session, "lecture", "LECTURE");
            for (int level = 0; level < 4; level++) {
                go(session, "lecture_" + level, "REPORT");
                assertEquals(StudioLecture.page(level), session.report);
                go(session, "report_close", "LECTURE");
            }
            go(session, "daily", "DAILY");
            go(session, "rest", "DAILY");
            go(session, "room", "ROOM");
            assertArrayEquals(unlit, windowLight(canvas, session));
            for (String id : TOUCH) assertNull(control(session, id));
            go(session, "desk", "DESK");
            assertEquals(paper, session.paper.id());
            assertEquals(expected, snapshot(), "Room interactions changed the paper or profile");
            save(session, "Fix a finite nonempty tree.", 2);
            assertEquals("Fix a finite tree.", session.notebook.draft(paper, 1).orElseThrow().body());
            assertEquals("Fix a finite nonempty tree.", session.notebook.draft(paper, 2).orElseThrow().body());
            assertEquals(0, session.notebook.run(paper).orElseThrow().total());
        }
    }

    private static int[] windowLight(StudioCanvas canvas, ResearchSession session) {
        // The tower's minute hand crosses this patch even with lighting off. Keep the clock fixed.
        canvas.paint(session, LocalDateTime.of(2026, 12, 28, 1, 43));
        return canvas.frame.getRGB(1250, 210, 150, 120, null, 0, 150);
    }

    private static JsonNode control(ResearchSession session, String id) {
        for (var button : session.state().path("controls")) {
            if (id.equals(button.path("id").asText())) return button;
        }
        return null;
    }

    private static void press(ResearchSession session, String id) {
        assertTrue(session.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private static void go(ResearchSession session, String id, String destination) {
        press(session, id);
        at(session, destination);
    }

    private static void at(ResearchSession session, String screen) {
        var state = session.state();
        assertEquals(screen, state.path("screen").asText());
        assertFalse(state.path("busy").asBoolean());
        assertFalse(state.path("shellEnabled").asBoolean());
    }

    private static void save(ResearchSession session, String body, int version) {
        assertTrue(session.execute("save_draft", JSON.createObjectNode()
                .put("title", "Tree paths").put("body", body)).path("ok").asBoolean());
        assertEquals(version, session.state().path("edition").asInt());
    }

    private Map<Path, String> snapshot() throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        var snapshot = new HashMap<Path, String>();
        try (var files = Files.walk(home)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                snapshot.put(home.relativize(file), HexFormat.of().formatHex(digest.digest(Files.readAllBytes(file))));
            }
        }
        return snapshot;
    }
}
