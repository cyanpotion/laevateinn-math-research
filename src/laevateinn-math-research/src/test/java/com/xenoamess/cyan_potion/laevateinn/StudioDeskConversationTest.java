package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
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
    private static final String MISSING = "第 3 条引用缺少可逐页核对的原文。";
    private static final String RETRY = "desk_reference_retry", NEXT = "desk_reference_next";

    private ResearchRun referenceHold(int limit, String reason, boolean local) throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        var topic = book.topics().add("树的边数", "有限树有多少条边？");
        String id = book.startReviewed(topic, "", limit, Notebook.Harness.CODEX).id();
        book.saveDraft(id, 0, "Trees", "A tree on n vertices has n - 1 edges.");
        String version = Stage.revisionOf(book, id);
        var pending = ResearchRun.start(id, 6, limit).dispatch(version, "rules");
        var report = new StepReport(version, "仍需查证。", StepReport.Meaning.BLOCKED, "仍需查证。",
                List.of(ResearchRun.REFERENCE_CHOICE + reason), List.of(), local ? 1 : 0);
        return book.saveRun(id, pending.finish(pending.pending().id(), report));
    }

    private static void openChoice(ResearchSession s) {
        click(s, "library");
        click(s, "book_0");
        assertTrue(s.run.awaitingReferenceChoice());
        assertFalse(s.approval.showing());
        assertTrue(s.state().path("controls").valueStream().noneMatch(c -> List.of("desk_retry", "desk_decide",
                "auto_start").contains(c.path("id").asText())));
    }

    @Test void referenceChoiceStaysOnTheDeskAndSkippingNeverClaimsAPass() throws Exception {
        var waiting = referenceHold(ResearchRun.UNLIMITED, MISSING, true);
        try (var s = open()) {
            openChoice(s);
            var view = s.conversation.current(s);
            view.events.add(waiting.history().size(), 6, "已保存检查进度");
            assertEquals(MISSING, view.rows(s).getLast().text());
            assertFalse(s.state().toString().contains(MISSING));
            assertFalse(StudioTimeline.report(s.run).contains(MISSING));
            assertEquals(StudioDeskGraph.State.WAIT, StudioDeskGraph.graph(s.run, 1, true, "").nodes().get(6).state());
            for (boolean collapsed : List.of(false, true)) {
                assertEquals(collapsed, view.collapsed);
                rejectAutomation(s, RETRY);
                rejectAutomation(s, NEXT);
                assertTrue(control(s, RETRY).path("x").asInt() < control(s, NEXT).path("x").asInt());
                assertTrue(control(s, NEXT).path("y").asInt() < control(s, "desk_input").path("y").asInt());
                click(s, "desk_graph");
            }
            click(s, "library");
            assertEquals(waiting, s.notebook.run(waiting.id()).orElseThrow());
        }
        try (var s = open()) {
            openChoice(s);
            click(s, "desk_input");
            s.chatText("暂存的草稿");
            click(s, NEXT);
            assertEquals(7, s.run.step());
            assertTrue(s.run.acceptedUnverifiedReferences());
            assertEquals(waiting.gaps(), s.run.history().getLast().gaps());
            assertEquals("暂存的草稿", s.conversation.current(s).composer.text());
            assertTrue(s.run.instructions().isEmpty());
            String timeline = StudioTimeline.report(s.run);
            assertTrue(timeline.contains("引用仍未核实"));
            assertFalse(timeline.contains("已达上限"));
            var skipped = StudioDeskGraph.graph(s.run, 1, true, "").nodes().get(6);
            assertEquals("已跳过", skipped.label());
            assertNotEquals(StudioDeskGraph.State.DONE, skipped.state());
        }
    }

    @Test void retryAtTheGroupLimitPreservesTheDraftAndTheOutstandingChecks() throws Exception {
        var waiting = referenceHold(1, MISSING, true);
        try (var s = open()) {
            openChoice(s);
            assertEquals(ResearchRun.Status.LIMIT, s.run.status());
            assertTrue(StudioTimeline.report(s.run).contains("离开后仍会等待"));
            click(s, "desk_input");
            s.chatText("尚未发送");
            click(s, RETRY);
            assertEquals(waiting.retryReferences(), s.notebook.run(waiting.id()).orElseThrow());
            assertEquals("尚未发送", s.conversation.current(s).composer.text());
            assertTrue(StudioTimeline.report(s.run).contains("再次核对引用"));
        }
    }

    @Test void aCustomReplyUsesTheExistingComposerAndRetriesInsteadOfSkipping() throws Exception {
        var waiting = referenceHold(ResearchRun.UNLIMITED, "password: hidden", true);
        try (var s = open()) {
            openChoice(s);
            assertFalse(StudioDeskEntries.build(s).getLast().text().contains("hidden"));
            click(s, "desk_input");
            String reply = "请先查作者公开的预印本。";
            s.chatText(reply);
            rejectAutomation(s, "desk_send");
            click(s, "desk_send");
            var saved = s.notebook.run(waiting.id()).orElseThrow();
            assertEquals(6, saved.step());
            assertFalse(saved.awaitingReferenceChoice());
            assertTrue(saved.skipped().isEmpty());
            assertEquals(reply, saved.instructions().getFirst().text());
            assertFalse(s.approval.showing());
            assertFalse(s.conversation.current(s).composer.hasContent());
        }
    }

    @Test void aModelGapCannotOfferTheLocalChoice() throws IOException {
        referenceHold(ResearchRun.UNLIMITED, MISSING, false);
        try (var s = open()) {
            click(s, "library");
            click(s, "book_0");
            assertFalse(s.run.awaitingReferenceChoice());
            assertTrue(s.state().path("controls").valueStream().noneMatch(c -> c.path("id").asText()
                    .startsWith("desk_reference_")));
            assertTrue(StudioDeskEntries.build(s).stream().noneMatch(e -> e.text().contains(MISSING)));
        }
    }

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

    @Test void queueAndRecallStayOnTheDeskAndAProposalRequiresThePlayersOwnDecision() throws Exception {
        try (var session = open()) {
            String id = start(session, "Trees", "How many leaves can a tree have?");
            click(session, "desk_input");
            session.chatText("改为只研究二叉树");
            session.chatKey(GLFW_KEY_ENTER, org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL);
            assertTrue(session.run.queuedMessage().isPresent());
            rejectAutomation(session, "desk_recall");
            click(session, "desk_recall");
            assertEquals("改为只研究二叉树", session.conversation.current(session).composer.text());
            assertTrue(session.run.openMessages().isEmpty());
            session.chatKey(GLFW_KEY_ENTER, 0);
            var message = session.run.openMessages().getFirst();
            var working = session.run.dispatch("opening-" + id, "rules");
            var change = new ResearchRun.Proposal(0, "只研究二叉树", "一般树", "二叉树", "本篇");
            var response = new ResearchRun.Instruction("answer", "可以缩小范围。", ResearchRun.MessageKind.ANSWER,
                    message.id(), change);
            var answered = working.post(response);
            session.checkpoint(answered);
            assertEquals(0, session.run.requirementCount());
            assertEquals(answered, session.notebook.run(id).orElseThrow());
            rejectAutomation(session, "desk_change");
            rejectAutomation(session, "desk_decline");
            click(session, "desk_change");
            assertTrue(session.approval.showing());
            assertEquals(0, session.run.requirementCount());
            click(session, "approval_cancel");
            assertTrue(session.run.proposal().isPresent());
            StudioUsageNotice.remember(session.profile);
            click(session, "desk_change");
            click(session, "approval_confirm");
            assertTrue(session.run.proposal().isEmpty(), session.conversation.current(session).notice);
            assertEquals(1, session.run.requirementCount());
            assertEquals(session.run, session.notebook.run(id).orElseThrow());
            assertFalse(session.state().toString().contains("二叉树"));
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
