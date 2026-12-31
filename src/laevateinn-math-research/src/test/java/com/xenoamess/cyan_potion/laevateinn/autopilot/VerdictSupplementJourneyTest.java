package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class VerdictSupplementJourneyTest {
    @TempDir Path home;

    @Test void aMissingReferenceJudgmentOnlyRepeatsTheReadOnlyCheckAndKeepsItsOriginalReceipt() throws Exception {
        assumeTrue(TexCompiler.available());
        copyRules(home, 5);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "Count the edges.").id(), "", 2).id();
        book.saveArticle(id, 0, "Trees", FIRST + "\n" + SECOND + "\n# References\n[1] " + CITATION + " " + ORIGIN);
        registerSource(book, id, 1, home, profile);
        var revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, afterProofSkip(id, revision, 2));
        var script = new Script(book, id, 1, home, profile);
        var opinions = new ArrayList<UUID>();
        var history = new HashMap<UUID, String>();
        var json = new JsonMapper();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                if (step != 6 || search || !independent) return script.send(request, message, search, independent, step);
                opinions.add(request);
                var part = (ObjectNode) json.readTree(ReferenceVerdictTest.pass(message.input()));
                if (opinions.size() == 1) {
                    part.withObject("checks").remove("tableAgreement");
                } else {
                    assertEquals(2, opinions.size());
                    assertTrue(message.instructions().contains("只补审 tableAgreement"));
                    assertTrue(message.instructions().contains(opinions.getFirst().toString()));
                    part.putObject("checks").put("tableAgreement", "PASS");
                }
                return part.toString();
            }

            @Override public void remember(int step, UUID request, String edition, String text, String data) {
                if (opinions.contains(request)) history.put(request, text);
            }
        };
        var stages = Map.<Integer, Stage>of(5, new ReviewStage(), 6, new ReferenceStage(), 7, new LessonsStage());
        ResearchRun finished;
        try (var pilot = new ResearchPilot(book, home, profile, 1, stages, ignored -> {})) {
            finished = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(210, TimeUnit.SECONDS);
        }
        assertEquals(ResearchRun.Status.SHELVED, finished.status(), finished.gaps()::toString);
        script.verifyCalls();
        assertEquals(2, opinions.stream().distinct().count());
        assertEquals(1, history.size());
        var saved = json.readTree(history.get(opinions.getFirst()));
        assertEquals(ReferenceVerdict.REFERENCES.checks().size(), saved.path("checks").size());
        var reopened = new Notebook(home, profile).run(id).orElseThrow();
        assertEquals(finished, reopened);
        var passed = reopened.history().stream().filter(e -> e.step() == 6 && e.action() == ResearchRun.Action.PASS)
                .findFirst().orElseThrow();
        var receipt = passed.report().receipts().stream().filter(r -> r.check() == StepReport.Check.MODEL_OPINION)
                .findFirst().orElseThrow();
        assertEquals(opinions.getFirst().toString(), receipt.source());
        assertTrue(receipt.location().contains(saved.path("executionSha256").textValue()));
    }
}
