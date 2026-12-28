package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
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

class ReferenceContinuationTest {
    @Test void revisionBeforeSealingKeepsOtherPendingCitationsForTheCoordinatorOnly(@TempDir Path home)
            throws Exception {
        assumeTrue(TexCompiler.available());
        AuditJourneyTest.copyRules(home, 6);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "What happens on one vertex?").id(), "", 2).id();
        String corrected = AuditJourneyTest.FIRST + "\n" + AuditJourneyTest.SECOND
                + "\n# References\n[1] " + AuditJourneyTest.CITATION + " " + AuditJourneyTest.ORIGIN;
        book.saveArticle(id, 0, "Trees", corrected.replace("2025", "2024"));
        String first = Stage.revisionOf(book, id);
        var run = ResearchRun.start(id, 4, 2);
        while (run.step() < 6) {
            while (run.status() == ResearchRun.Status.READY) {
                run = run.dispatch(first, "legacy");
                run = run.finish(run.pending().id(), StepReport.unverified(first, "未核实"));
            }
            run = LegacySkip.skip(run);
        }
        book.saveRun(id, run);
        var script = new AuditJourneyTest.Script(book, id, 2, home, profile);
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                var current = book.run(id).orElseThrow();
                if (current.group() == 1 && current.used() == 0) {
                    return """
                            {"status":"INCOMPLETE","summary":"旧版尚有引文待查","quote":"引文待查","gaps":["旧版待查笔记"],
                             "data":{"mode":"revise","issues":["R1"],"pending":["C1","C99"],
                                     "reason":"按来源首页修正书目出版年份","title":"Trees","body":%s}}
                            """.formatted(new JsonMapper().writeValueAsString(corrected));
                }
                assertEquals(Stage.revisionOf(book, id), current.pending().revision());
                assertNotEquals(first, current.pending().revision());
                assertTrue(message.input().contains(AuditJourneyTest.CITATION));
                String prompt = message.instructions() + message.input();
                for (String key : List.of("I1-R1-EDIT", "I1-C1-PENDING")) {
                    assertEquals(!independent, prompt.contains(key), key);
                }
                assertFalse(prompt.contains("I1-C99-PENDING"));
                if (independent) assertFalse(prompt.contains("旧版待查笔记"));
                if (current.group() == 1) return """
                        {"status":"INCOMPLETE","summary":"尚缺原文","quote":"缺原文","gaps":[],"data":{"mode":"audit"}}
                        """;
                return script.send(request, message, search, independent, step);
            }
        };
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(6, new ReferenceStage()), ignored -> {})) {
            var stopped = pilot.start(run, 70, first, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(ResearchRun.Status.LIMIT, stopped.status(), stopped.gaps()::toString);
            assertTrue(stopped.gaps().stream().anyMatch(ReferenceStage::sourceGuidance));
            AuditJourneyTest.registerSource(book, id, 2, home, profile);
            var resumed = book.saveRun(id, stopped.extend());
            var result = pilot.start(resumed, 70, Stage.revisionOf(book, id), channel)
                    .toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(List.of("6.1.main", "6.2.independent", "6.2.main"), script.calls);
            assertTrue(script.opinions.isEmpty());
            assertEquals(6, result.step());
            assertTrue(result.gaps().stream().anyMatch(gap -> gap.contains("I1-C1-PENDING")), result.gaps()::toString);
        }
    }
}
