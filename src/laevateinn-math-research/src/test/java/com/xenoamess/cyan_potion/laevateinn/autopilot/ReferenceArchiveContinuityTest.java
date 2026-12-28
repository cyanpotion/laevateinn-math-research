package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReferenceArchiveContinuityTest {
    @Test void reauditAfterLegacySkipKeepsUnresolvedFindingsButRequiresANewSeal(@TempDir Path home)
            throws Exception {
        assumeTrue(TexCompiler.available());
        AuditJourneyTest.copyRules(home, 6);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "What happens on one vertex?").id(), "", 2).id();
        book.saveArticle(id, 0, "Trees", AuditJourneyTest.FIRST + "\n" + AuditJourneyTest.SECOND
                + "\n# References\n[1] " + AuditJourneyTest.CITATION + " " + AuditJourneyTest.ORIGIN);
        AuditJourneyTest.registerSource(book, id, 1, home, profile);
        String revision = Stage.revisionOf(book, id);
        var run = ResearchRun.start(id, 4, 2);
        while (run.step() < 6) {
            while (run.status() == ResearchRun.Status.READY) {
                run = run.dispatch(revision, "legacy");
                run = run.finish(run.pending().id(), StepReport.unverified(revision, "未核实"));
            }
            run = LegacySkip.skip(run);
        }
        book.saveRun(id, run);
        var first = new AuditJourneyTest.Script(book, id, 1, home, profile);
        var interrupted = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                if (independent) throw ResearchPilot.Unavailable.accepted(ResearchPilot.Unavailable.Issue.DISCONNECTED);
                var initial = new JsonMapper().readTree(first.send(request, message, search, false, step));
                ((ObjectNode) initial.at("/data/rows/1/checks/MATHEMATICS"))
                        .put("result", "FAIL").put("basis", "旧版初核指出定理前提不符");
                return initial.toString();
            }
        };
        var stage = new ReferenceStage();
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(6, stage), ignored -> {})) {
            var blocked = pilot.start(run, 70, revision, interrupted).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(ResearchRun.Action.INTERRUPT, blocked.history().getLast().action(), blocked.gaps()::toString);
            var skipped = LegacySkip.skip(blocked.recover());
            var lesson = skipped.dispatch(revision, "lesson");
            var reopened = book.saveRun(id, lesson.finish(lesson.pending().id(),
                    StepReport.unverified(revision, "未整理")).reaudit());
            var context = new Stage.Context(book, home, profile, reopened, 1, 70, revision);
            assertFalse(stage.needsIndependent(context));
            String prompt = stage.context(context);
            assertFalse(prompt.contains("旧版初核"));
            assertTrue(prompt.contains("I1-C1-MATHEMATICS"), prompt);

            var fresh = new AuditJourneyTest.Script(book, id, 1, home, profile);
            var result = pilot.start(reopened, 70, revision, fresh).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(List.of("6.1.main", "6.2.independent", "6.2.main"), fresh.calls);
            assertTrue(fresh.opinions.isEmpty());
            assertEquals(6, result.step());
            assertTrue(result.gaps().stream().anyMatch(gap -> gap.contains("I1-C1-MATHEMATICS")), result.gaps()::toString);
        }
    }
}
