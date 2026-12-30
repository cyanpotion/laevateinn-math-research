package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioDecisionLimitTest {
    private static final class Dialog implements ResearchSession.Prompt {
        private String form;
        private Consumer<String> confirm;

        @Override public void request(String title, String initial, Consumer<String> onConfirm) {
            form = initial;
            confirm = onConfirm;
        }

        void choose(String decision) {
            confirm.accept(form.replaceFirst("选择=", "选择=" + decision));
        }
    }

    private static void press(ResearchSession session, String action) {
        assertTrue(session.execute("press", JSON.createObjectNode().put("id", action)).path("ok").asBoolean(), action);
    }

    private static Dialog review(ResearchSession session) {
        var dialog = new Dialog();
        session.editor = dialog;
        var control = session.state().path("controls").valueStream()
                .filter(c -> "manual_review".equals(c.path("id").asText())).findFirst().orElseThrow();
        assertTrue(control.path("nativeOnly").asBoolean());
        assertTrue(session.input("ui_click", JSON.createObjectNode().put("x", control.path("x").asInt())
                .put("y", control.path("y").asInt())).path("ok").asBoolean());
        assertNotNull(dialog.confirm, session.message);
        return dialog;
    }

    @ParameterizedTest @ValueSource(ints = {4, 6})
    void requiredChecksCannotBeSkippedByTypingAnOldDecision(int step, @TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var card = notebook.topics().add("Paths", "How many endpoints?");
        var id = notebook.start(card.id(), "stable", 1).id();
        notebook.saveDraft(id, card.title(), "Consider a finite path.");
        var sent = ResearchRun.start(id, step, 1).dispatch("v1", "rules");
        var capped = notebook.saveRun(id, sent.finish(sent.pending().id(), StepReport.unverified("v1", "待核对端点")));
        try (var session = new ResearchSession(home, profile, false)) {
            for (String action : new String[]{"library", "book_0", "research_record"}) press(session, action);
            var dialog = review(session);
            assertTrue(dialog.form.contains(capped.skipBlock()));
            assertFalse(dialog.form.contains("「跳过」"));
            dialog.choose("跳过");
            assertTrue(session.message.contains(capped.skipBlock()), session.message);
            assertEquals(capped, notebook.run(id).orElseThrow());
            for (String hold : new String[]{"暂停", "停下"}) {
                review(session).choose(hold);
                assertEquals("暂停".equals(hold) ? capped.pause().status() : capped.stop().status(), session.run.status());
                press(session, "resume");
                assertEquals(step, session.run.step());
                assertEquals(ResearchRun.Status.LIMIT, session.run.status());
            }
            review(session).choose("续组");
            assertEquals(step, session.run.step());
            assertEquals(2, session.run.group());
            assertEquals(capped.gaps(), session.run.gaps());
            assertEquals(session.run, notebook.run(id).orElseThrow());
        }
    }

    @Test
    void stoppingAndResumingAtTheSameLimitInvalidatesTheOtherWindowsSkip(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var card = notebook.topics().add("Paths", "How many endpoints?");
        var id = notebook.start(card.id(), "stable", 1).id();
        notebook.saveDraft(id, card.title(), "Consider a finite path.");
        var sent = notebook.run(id).orElseThrow().dispatch("v1", "rules");
        var capped = sent.finish(sent.pending().id(), StepReport.unverified("v1", "待核对端点"));
        notebook.saveRun(id, capped);

        try (var first = new ResearchSession(home, profile, false);
             var second = new ResearchSession(home, profile, false)) {
            for (String action : new String[]{"library", "book_0", "research_record"}) {
                press(first, action);
                press(second, action);
            }
            var stale = review(first);
            review(second).choose("停下");
            assertEquals(capped.stop(), notebook.run(id).orElseThrow());
            press(second, "resume");
            var resumed = capped.stop().resume();
            assertEquals(ResearchRun.Status.LIMIT, resumed.status());
            assertEquals(resumed, second.run);

            stale.choose("跳过");
            assertTrue(first.message.contains("重新打开"), first.message);
            assertEquals(resumed, notebook.run(id).orElseThrow());

            var fresh = review(second);
            fresh.choose("跳过");
            assertEquals(resumed.skip(), second.run);
            assertTrue(second.message.contains("仍未核验"), second.message);
            fresh.choose("跳过");
            assertEquals(resumed.skip(), notebook.run(id).orElseThrow());
            assertFalse(second.state().path("busy").asBoolean());
        }
    }
}
