package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
