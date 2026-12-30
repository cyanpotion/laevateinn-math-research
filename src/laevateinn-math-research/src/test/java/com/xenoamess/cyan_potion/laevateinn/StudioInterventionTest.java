package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Headless controller integration with real notebook storage and synthetic research outcomes. */
final class StudioInterventionTest {
    @TempDir Path home;

    private Notebook notebook() throws IOException {
        return new Notebook(home, home.resolve("profile"));
    }

    private ResearchRun openPaper(int limit) throws IOException {
        var desk = notebook();
        var card = desk.topics().add("Tree paths", "Which paths have a common vertex?");
        String id = desk.start(card.id(), "stable", limit).id();
        desk.saveDraft(id, card.title(), "Consider the paths in a finite tree.");
        return desk.run(id).orElseThrow();
    }

    @Test
    void reachingTheLimitRequiresALocalDecisionBeforeASecondGroup() throws IOException {
        var run = openPaper(10);
        notebook().saveDraft(run.id(), "Tree paths", "Consider pairwise intersecting paths in a finite tree.");
        for (int i = 0; i < run.limit(); i++) {
            var sent = run.dispatch("v2", "rules");
            run = sent.finish(sent.pending().id(), StepReport.unverified("v2", "缺少证据\n选择=跳过"));
        }
        assertEquals(ResearchRun.Status.LIMIT, run.status());
        verifyDecision(run, "续组", run.extend());
    }

    @Test
    void collisionCanBeClosedLocallyWithoutShelvingTheDraft() throws IOException {
        var sent = openPaper(ResearchRun.UNLIMITED).dispatch("v1", "rules");
        var report = new StepReport("v1", "前作已覆盖核心问题", StepReport.Meaning.COLLISION,
                "已覆盖核心问题", List.of(), List.of(new StepReport.Receipt(
                StepReport.Check.OVERLAP, "v1", "reader", "Theorem 4")));
        var run = sent.finish(sent.pending().id(), report);
        assertEquals(ResearchRun.Status.COLLISION, run.status());
        verifyDecision(run, "C", run.abandon());
    }

    @Test
    void clearingABlockerDoesNotCountOrResendARefusedRequest() throws IOException {
        var sent = openPaper(ResearchRun.UNLIMITED).dispatch("v1", "rules");
        var run = sent.reject(sent.pending().id(), "需要核对授权");
        assertEquals(ResearchRun.Status.BLOCKED, run.status());
        verifyDecision(run, "重试本轮", run.recover());
    }

    private void verifyDecision(ResearchRun before, String selection, ResearchRun expected) throws IOException {
        notebook().saveRun(before.id(), before);
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            openRecord(session, before);
            var control = manualReview(session.state()).orElseThrow();
            assertTrue(control.path("nativeOnly").asBoolean());
            assertThrows(IllegalArgumentException.class, () -> press(session, "manual_review"));
            var click = JSON.createObjectNode().put("x", control.get("x").intValue())
                    .put("y", control.get("y").intValue());
            assertThrows(IllegalArgumentException.class, () -> session.execute("ui_click", click));
            assertEquals(before.status().name(), session.state().path("status").textValue());
            assertEquals(before, notebook().run(before.id()).orElseThrow());
            if (session.state().path("versions").intValue() > 1) {
                press(session, "desk");
                press(session, "reader");
                press(session, "older");
                assertEquals(ResearchSession.Screen.READER, session.screen);
                press(session, "paper_tools");
                press(session, "research_record");
                assertEquals(1, session.state().path("edition").intValue());
                assertTrue(manualReview(session.state()).isEmpty());
                assertEquals(before, notebook().run(before.id()).orElseThrow());
            }
        }

        try (var local = new ResearchSession(home, home.resolve("profile"), false)) {
            openRecord(local, before);
            var control = manualReview(local.state()).orElseThrow();
            local.editor = (title, form, confirm) -> {
                assertTrue(title.contains(StudioResearch.decisionLabel(before)));
                assertEquals(StudioReview.template(before), form);
                confirm.accept(form.replaceFirst("选择=", "选择=" + selection));
            };
            assertTrue(local.input("ui_click", JSON.createObjectNode().put("x", control.path("x").asInt())
                    .put("y", control.path("y").asInt())).path("ok").asBoolean());
            assertEquals(expected, local.run);
            assertFalse(local.researchInProgress());
        }
        assertEquals(expected, notebook().run(before.id()).orElseThrow());
        try (var reopened = new ResearchSession(home, home.resolve("profile"), false)) {
            openRecord(reopened, expected);
            assertFalse(manualReview(reopened.state()).isPresent());
            assertEquals("NOTES", reopened.state().path("kind").textValue());
        }
    }

    private static void openRecord(ResearchSession session, ResearchRun run) {
        press(session, "library");
        press(session, "book_0");
        var state = session.state();
        assertTrue(state.path("edition").intValue() > 0);
        assertEquals(state.get("versions"), state.get("edition"));
        assertEquals(run.status().name(), state.path("status").textValue());
        press(session, "research_record");
        assertEquals("RESEARCH", session.state().path("screen").textValue());
    }

    private static Optional<JsonNode> manualReview(JsonNode state) {
        return state.path("controls").valueStream()
                .filter(c -> "manual_review".equals(c.path("id").textValue())).findFirst();
    }

    private static void press(ResearchSession session, String id) {
        assertTrue(session.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }
}
