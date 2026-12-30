package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

/** Offline desk journeys. Only desktop input may edit or submit the player's draft. */
final class StudioDeskConversationTest {
    @TempDir Path home;

    @Test void enterRecordsOneInstructionWithoutResumingAndTheReceiptSurvivesRestart() throws IOException {
        ResearchRun.Instruction instruction;
        Instant recorded;
        try (var session = open()) {
            start(session, "Trees", "How many leaves can a tree have?");
            for (String id : List.of("paper_tools", "research_record", "pause", "desk")) click(session, id);
            assertEquals(ResearchRun.Status.PAUSED, session.run.status());
            click(session, "desk_input");
            assertTrue(session.textOpen());
            session.chatText("先只考虑无权树。");
            session.chatKey(GLFW_KEY_ENTER, GLFW_MOD_SHIFT);
            session.chatText("请分开证明上下界。");
            assertTrue(session.run.instructions().isEmpty());
            session.chatKey(GLFW_KEY_ENTER, 0);
            session.chatKey(GLFW_KEY_ENTER, 0);
            assertEquals(ResearchRun.Status.PAUSED, session.run.status());
            assertEquals(1, session.run.instructions().size());
            instruction = session.run.instructions().getFirst();
            assertEquals("先只考虑无权树。\n请分开证明上下界。", instruction.text());
            recorded = session.deskTimes.get(instruction.id());
            assertNotNull(recorded);
            assertEquals(session.run, session.notebook.run(session.paper.id()).orElseThrow());
        }
        try (var reopened = open()) {
            click(reopened, "library");
            click(reopened, "book_0");
            assertEquals(ResearchRun.Status.PAUSED, reopened.run.status());
            assertEquals(List.of(instruction), reopened.run.instructions());
            assertEquals(Map.of(instruction.id(), recorded), reopened.deskTimes);
            var entries = StudioDeskEntries.build(reopened).stream().filter(StudioDeskEntries.Entry::player).toList();
            assertEquals(1, entries.size());
            assertEquals(instruction.id(), entries.getFirst().id());
            assertFalse(entries.getFirst().time().isBlank());
            assertTrue(entries.getFirst().title().contains("已记录"));
            assertNull(reopened.run.pending());
            assertFalse(reopened.state().path("busy").asBoolean());
        }
    }

    @Test void switchingPapersKeepsEachUnsentDraftInItsOwnConversation() throws IOException {
        try (var session = open()) {
            String first = start(session, "Paths", "Count the edges in a path.");
            click(session, "desk_input");
            int firstScope = session.textScope();
            session.chatText("请从单点路径开始。");
            String second = start(session, "Cycles", "Which cycles have perfect matchings?");
            assertNotEquals(first, second);
            click(session, "desk_input");
            assertNotEquals(firstScope, session.textScope(), "Queued keys must stay with their original paper");
            session.chatText("请比较奇环与偶环。");
            reopen(session, first);
            click(session, "desk_input");
            session.chatKey(GLFW_KEY_ENTER, 0);
            assertEquals("请从单点路径开始。", session.run.instructions().getFirst().text());
            assertTrue(session.notebook.run(second).orElseThrow().instructions().isEmpty());
            reopen(session, second);
            assertTrue(session.deskTimes.isEmpty());
            click(session, "desk_send");
            assertEquals("请比较奇环与偶环。", session.run.instructions().getFirst().text());
            assertEquals(1, session.notebook.run(first).orElseThrow().instructions().size());
        }
    }

    @Test void automationCannotReadOrSubmitTheDesktopDraft() throws IOException {
        try (var session = open()) {
            start(session, "Sets", "Which finite sets have a minimum?");
            rejectAutomation(session, "desk_input");
            click(session, "desk_input");
            String privateText = "私人想法 α 的下界";
            session.chatText(privateText);
            rejectAutomation(session, "desk_send");
            session.execute("ui_key", JSON.createObjectNode().put("key", "ENTER"));
            assertTrue(session.run.instructions().isEmpty());
            assertFalse(session.state().toString().contains(privateText));
            session.nativeCapture(() -> fail("Private desk screenshots must bypass native capture"));
            var mask = session.screenshot();
            session.chatKey(GLFW_KEY_ENTER, 0);
            assertEquals(privateText, session.run.instructions().getFirst().text());
            assertFalse(session.state().toString().contains(privateText));
            assertArrayEquals(mask, session.screenshot());
        }
    }

    private ResearchSession open() throws IOException {
        return new ResearchSession(home, home.resolve("profile"), false);
    }

    private static String start(ResearchSession session, String title, String question) {
        click(session, "pool");
        session.execute("add_topic", JSON.createObjectNode().put("title", title).put("question", question));
        session.execute("press", JSON.createObjectNode().put("id", "start"));
        assertEquals(ResearchSession.Screen.DESK, session.screen);
        assertFalse(session.state().path("autoResearch").asBoolean());
        return session.paper.id();
    }

    private static void reopen(ResearchSession session, String paperId) {
        click(session, "library");
        int index = session.papers.stream().map(paper -> paper.id()).toList().indexOf(paperId);
        click(session, "book_" + index);
        assertEquals(paperId, session.paper.id());
    }

    private static void rejectAutomation(ResearchSession session, String id) {
        var control = control(session, id);
        assertTrue(control.path("nativeOnly").asBoolean());
        assertThrows(IllegalArgumentException.class,
                () -> session.execute("press", JSON.createObjectNode().put("id", id)));
        assertThrows(IllegalArgumentException.class, () -> session.execute("ui_click", point(control)));
    }

    private static void click(ResearchSession session, String id) {
        assertTrue(session.input("ui_click", point(control(session, id))).path("ok").asBoolean(), id);
    }

    private static JsonNode control(ResearchSession session, String id) {
        for (var control : session.state().path("controls")) {
            if (id.equals(control.path("id").asText())) return control;
        }
        return fail("Missing control " + id + " on " + session.screen);
    }

    private static ObjectNode point(JsonNode control) {
        return JSON.createObjectNode().put("x", control.get("x").intValue()).put("y", control.get("y").intValue());
    }
}
