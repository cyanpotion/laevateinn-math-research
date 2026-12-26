package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(120)
final class StudioAssistantNavigationTest {
    @TempDir Path home;

    @Test void buttonsAndArrowKeysSharePagesAndEscapeReturnsToTheRightPlace() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            write(room, "Paths", "Claim 1. A path on n vertices has n - 1 edges.");
            assistants(room);
            key(room, "LEFT");
            assertNull(control(room, "help_prev"));
            assertNotNull(control(room, "helper_claims"));
            click(room, "help_next");
            assertNotNull(control(room, "helper_leandesk"));
            key(room, "RIGHT");
            assertNotNull(control(room, "helper_preprints"));
            key(room, "RIGHT");
            assertNotNull(control(room, "helper_revisiondesk"));
            assertNull(control(room, "help_next"));
            key(room, "RIGHT");
            key(room, "LEFT");
            assertNotNull(control(room, "helper_preprints"));
            click(room, "help_prev");
            click(room, "helper_leandesk");
            finish(room);
            assertEquals(ResearchSession.Screen.REPORT, room.screen, room.message);
            key(room, "ESCAPE");
            assertEquals(ResearchSession.Screen.ASSISTANTS, room.screen);
            assertNotNull(control(room, "helper_leandesk"));
            key(room, "ESCAPE");
            assertEquals(ResearchSession.Screen.RESEARCH, room.screen);
            click(room, "assistants");
            assertNotNull(control(room, "helper_claims"));
            assertNull(control(room, "help_prev"));
        }
    }

    @Test void pendingReportCannotFollowTheReaderToAnotherPapersFirstEdition() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            write(room, "Sums", "Claim 1. Two even integers have an even sum.");
            String first = room.paper.id();
            write(room, "Products", "Claim 1. Two odd integers have an odd product.\n"
                    + "Claim 2. The square of an odd integer is odd.");
            assertNotEquals(first, room.paper.id());
            assertEquals(1, room.edition);
            assistants(room);
            click(room, "helper_claims");
            assertTrue(room.state().path("busy").asBoolean());
            assertNull(control(room, "helper_claims"));

            // A worker only enqueues its completion. Deliver it on the next game tick, after navigation.
            key(room, "ALT+3");
            int index = room.papers.getFirst().id().equals(first) ? 0 : 1;
            click(room, "book_" + index);
            assertEquals(first, room.paper.id());
            assertEquals(1, room.edition);
            assistants(room);
            finish(room);
            assertEquals(ResearchSession.Screen.ASSISTANTS, room.screen);
            assertTrue(room.report.isEmpty());
            assertFalse(room.hasHelper());
            assertTrue(room.message.contains("未在其他稿件上显示报告"), room.message);

            click(room, "helper_claims");
            finish(room);
            assertEquals(ResearchSession.Screen.REPORT, room.screen, room.message);
            assertTrue(room.report.contains("候选 1 行"), room.report);
            assertFalse(room.report.contains("候选 2 行"));
            assertTrue(room.hasHelper());
        }
    }

    private static void write(ResearchSession room, String title, String body) {
        key(room, "ALT+2");
        room.execute("add_topic", JSON.createObjectNode().put("title", title).put("question", body));
        click(room, "start");
        room.execute("save_draft", JSON.createObjectNode().put("title", title).put("body", body));
    }

    private static void assistants(ResearchSession room) {
        click(room, "research_record");
        click(room, "assistants");
        assertEquals(ResearchSession.Screen.ASSISTANTS, room.screen);
    }

    private static void finish(ResearchSession room) throws InterruptedException {
        while (room.state().path("busy").asBoolean()) {
            room.tick();
            if (!room.progress.isEmpty()) Thread.sleep(5);
        }
    }

    private static JsonNode control(ResearchSession room, String id) {
        for (var button : room.state().path("controls")) {
            if (button.path("id").asText().equals(id)) return button;
        }
        return null;
    }

    private static void click(ResearchSession room, String id) {
        var button = control(room, id);
        assertNotNull(button, () -> room.screen + " missing " + id);
        var point = JSON.createObjectNode().put("x", button.get("x").asInt()).put("y", button.get("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }

    private static void key(ResearchSession room, String key) {
        assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", key)).path("ok").asBoolean(), key);
    }
}
