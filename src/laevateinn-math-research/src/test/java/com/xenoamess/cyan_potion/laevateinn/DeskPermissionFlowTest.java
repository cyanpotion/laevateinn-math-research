package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.mcp.AutomationTarget;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the engine's real automation target offline, without opening a window or signing in. */
final class DeskPermissionFlowTest {
    private static final Set<String> DESKS = Set.of("prior", "claims", "venues", "auditdesk",
            "refdesk", "leandesk", "texdesk", "lessonsdesk", "preprints", "letters", "ideas",
            "meetings", "crosspaper", "bibdesk", "sources", "revisiondesk");
    @TempDir Path home;

    @Test void reportNavigationNeverGrantsNativeEditingOrSending() throws Exception {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            AutomationTarget target = session;
            press(target, "pool");
            assertTrue(target.execute("add_topic", JSON.createObjectNode()
                    .put("title", "Paths").put("question", "How many edges does a path have?")).path("ok").asBoolean());
            press(target, "start");
            assertTrue(target.execute("save_draft", JSON.createObjectNode()
                    .put("title", "Paths").put("body", "A path on two vertices has one edge.")).path("ok").asBoolean());
            var baseline = snapshot();
            var desk = target.state();
            assertEquals("DESK", desk.path("screen").asText());
            assertTrue(desk.path("deskConversation").asBoolean());
            rejectButton(target, control(desk, "chat"));
            var input = control(desk, "desk_input");
            rejectButton(target, input);
            // The send button is only enabled for a real desktop draft. Automation must neither
            // disclose that draft in its state nor submit it through a forged button or pointer.
            var point = JSON.createObjectNode().put("x", input.get("x").intValue()).put("y", input.get("y").intValue());
            assertTrue(session.input("ui_click", point).path("ok").asBoolean());
            session.nativeRelease(point.get("x").intValue(), point.get("y").intValue());
            String draft = "Unsent private instruction.";
            session.chatText(draft);
            rejectButton(target, control(target.state(), "desk_send"));
            assertTrue(session.run.instructions().isEmpty());
            assertFalse(target.state().toString().contains(draft));
            rejectForgedEdits(target);
            press(target, "paper_tools");
            press(target, "manuscript");
            var tools = target.state();
            assertEquals("DESK", tools.path("screen").asText());
            assertFalse(tools.path("deskConversation").asBoolean());
            for (String id : List.of("edit", "compile_article", "target_rate", "codex", "discuss")) {
                rejectButton(target, control(tools, id));
            }
            rejectForgedEdits(target);
            assertThrows(IllegalArgumentException.class, () -> target.execute("ui_key",
                    JSON.createObjectNode().put("key", "CTRL+V")));
            assertIdle(session, "DESK");

            press(target, "manuscript_back");
            assertTrue(target.state().path("deskConversation").asBoolean());
            assertFalse(target.state().toString().contains(draft));
            assertTrue(session.run.instructions().isEmpty());
            press(target, "research_record");
            press(target, "assistants");
            var seen = new HashSet<String>();
            for (int page = 0; page < StudioAssistants.PAGES; page++) {
                if (page > 0) press(target, "help_next");
                var state = target.state();
                for (var button : state.path("controls")) {
                    String id = button.path("id").asText();
                    if (!id.startsWith("edit_")) continue;
                    String key = id.substring(5);
                    assertTrue(seen.add(key), key);
                    assertFalse(control(state, "helper_" + key).path("nativeOnly").asBoolean());
                    rejectButton(target, button);
                }
                assertIdle(session, "ASSISTANTS");
            }
            assertTrue(seen.containsAll(DESKS), seen::toString);
            press(target, "helper_sources");
            awaitReport(session);
            var report = target.state();
            assertEquals("REPORT", report.path("screen").asText());
            rejectForgedEdits(target);
            assertThrows(IllegalArgumentException.class, () -> target.execute("save_draft",
                    JSON.createObjectNode().put("title", "Stale editor").put("body", "Replaced")));
            assertThrows(IllegalArgumentException.class, () -> target.execute("instruct",
                    JSON.createObjectNode().put("text", "Unconfirmed report instruction")));
            for (var button : report.path("controls")) {
                String id = button.path("id").asText();
                if (button.path("nativeOnly").asBoolean() || id.startsWith("edit_") || id.equals("chat")
                        || id.equals("report_edit") || id.equals("report_attach")) {
                    rejectButton(target, button);
                }
            }
            for (String id : List.of("codex", "discuss", "review_draft", "steer")) {
                assertThrows(IllegalArgumentException.class, () -> press(target, id), id);
            }
            assertIdle(session, "REPORT");
            press(target, "report_close");
            assertIdle(session, "ASSISTANTS");
            assertEquals(baseline, snapshot(), "Read-only navigation changed a local archive or player profile");
        }
    }

    private static void rejectForgedEdits(AutomationTarget target) {
        for (String key : DESKS) {
            String edit = "edit_" + key;
            assertFalse(target.supportsCommand(edit));
            assertThrows(IllegalArgumentException.class, () -> target.execute(edit, JSON.createObjectNode()), edit);
            assertThrows(IllegalArgumentException.class, () -> press(target, edit), edit);
            assertThrows(IllegalArgumentException.class, () -> target.execute("press",
                    id(edit).put("local", true).put("nativeOnly", false)), edit);
        }
    }

    private static void rejectButton(AutomationTarget target, JsonNode button) {
        String edit = button.path("id").asText();
        assertTrue(button.path("nativeOnly").asBoolean(), edit);
        assertThrows(IllegalArgumentException.class, () -> press(target, edit), edit);
        var point = JSON.createObjectNode().put("x", button.get("x").intValue()).put("y", button.get("y").intValue());
        assertThrows(IllegalArgumentException.class, () -> target.execute("ui_click", point), edit);
        assertThrows(IllegalArgumentException.class, () -> target.execute("ui_click", point.put("local", true)), edit);
        assertFalse(target.state().path("busy").asBoolean(), edit);
    }

    private static void assertIdle(ResearchSession session, String screen) {
        session.tick();
        var state = session.state();
        assertEquals(screen, state.path("screen").asText());
        assertFalse(state.path("busy").asBoolean());
        assertFalse(state.path("shellEnabled").asBoolean());
        assertFalse(session.advisor.planEnabled());
        assertTrue(session.advisor.selectedAccount().isEmpty());
        assertEquals(1, state.path("versions").asInt());
        assertEquals(1, state.path("edition").asInt());
        assertTrue(session.reply.isEmpty());
    }

    private static void awaitReport(ResearchSession session) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            session.tick();
            if (!session.state().path("busy").asBoolean()) return;
            Thread.sleep(5);
        } while (System.nanoTime() < deadline);
        fail("Local report timed out");
    }

    private static JsonNode control(JsonNode state, String id) {
        return state.path("controls").valueStream().filter(c -> id.equals(c.path("id").asText())).findFirst()
                .orElseThrow(() -> new AssertionError("Missing control " + id));
    }

    private static void press(AutomationTarget target, String id) {
        assertTrue(target.execute("press", id(id)).path("ok").asBoolean(), id);
    }

    private static ObjectNode id(String id) {
        return JSON.createObjectNode().put("id", id);
    }

    private Map<Path, String> snapshot() throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        var result = new HashMap<Path, String>();
        try (var entries = Files.walk(home)) {
            for (Path file : entries.filter(Files::isRegularFile).toList()) {
                result.put(home.relativize(file), HexFormat.of().formatHex(digest.digest(Files.readAllBytes(file))));
            }
        }
        return result;
    }
}
