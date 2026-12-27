package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioDecisionLimitTest {
    private static final class Dialog implements StudioDecisions.Dialog {
        private String form;
        private ResearchSession.Edit confirm;

        @Override public void edit(String title, String initial, ResearchSession.Edit onConfirm) {
            form = initial;
            confirm = onConfirm;
        }

        void choose(String decision) throws IOException {
            confirm.accept(form.replaceFirst("选择=", "选择=" + decision));
        }
    }

    private static void press(ResearchSession session, String action) {
        assertTrue(session.execute("press", JSON.createObjectNode().put("id", action)).path("ok").asBoolean(), action);
    }

    private static Dialog review(ResearchSession session, Path profile) throws IOException {
        var dialog = new Dialog();
        StudioDecisions.handle(session, profile, "manual_review", dialog);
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
            var dialog = review(session, profile);
            assertTrue(dialog.form.contains(capped.skipBlock()));
            assertFalse(dialog.form.contains("「跳过」"));
            dialog.choose("跳过");
            assertTrue(session.message.contains(capped.skipBlock()), session.message);
            assertEquals(capped, notebook.run(id).orElseThrow());
            for (String hold : new String[]{"暂停", "停下"}) {
                review(session, profile).choose(hold);
                assertEquals("暂停".equals(hold) ? capped.pause().status() : capped.stop().status(), session.run.status());
                press(session, "resume");
                assertEquals(step, session.run.step());
                assertEquals(ResearchRun.Status.LIMIT, session.run.status());
            }
            review(session, profile).choose("续组");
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
            var stale = review(first, profile);
            review(second, profile).choose("停下");
            assertEquals(capped.stop(), notebook.run(id).orElseThrow());
            press(second, "resume");
            var resumed = capped.stop().resume();
            assertEquals(ResearchRun.Status.LIMIT, resumed.status());
            assertEquals(resumed, second.run);

            stale.choose("跳过");
            assertTrue(first.message.contains("重新打开"), first.message);
            assertEquals(resumed, notebook.run(id).orElseThrow());

            var fresh = review(second, profile);
            fresh.choose("跳过");
            assertEquals(resumed.skip(), second.run);
            assertTrue(second.message.contains("仍未核验"), second.message);
            fresh.choose("跳过");
            assertEquals(resumed.skip(), notebook.run(id).orElseThrow());
            assertFalse(second.state().path("busy").asBoolean());
        }
    }
}
