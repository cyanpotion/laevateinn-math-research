package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.notebook.RevisionRecovery;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@Timeout(180)
final class OptimizeTypesettingJourneyTest {
    @Test void theAuthorRepairsTheRejectedFormulaAndThePilotAdvancesToProof(@TempDir Path profile)
            throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a local MiKTeX or TeX Live installation");
        var home = Path.of(".");
        var collection = profile.resolve("researches");
        var book = new Notebook(home, profile, collection);
        var article = ManuscriptJourneyTest.paths();
        var original = new Notebook.Draft(article.title(),
                ManuscriptJourneyTest.withReference(article.opening().required("body").asText()));
        String id = book.start(book.topics().add(article.title(), article.question()).id(), "stable").id();
        var script = new ManuscriptJourneyTest.Script(book, id, home, article);
        String broken = article.revised().replace("\n\n# References",
                "\nFor example, the cube of a square is $x^2^3$.\n\n# References");
        String corrected = broken.replace("$x^2^3$", "$(x^2)^3$");
        assertNotEquals(broken, corrected);
        assertTrue(TexPreflight.inspect(ArticleSource.write(article.title(), broken)).issues().isEmpty());
        // The editor counts the title and blank lines, independently of the TeX template.
        long line = 2 + broken.lines().takeWhile(row -> !row.contains("$x^2^3$")).count();
        String diagnostic = "修订稿第 " + line + " 行排版未通过";
        var channel = new ResearchPilot.Channel() {
            final JsonMapper json = new JsonMapper();
            String originalRevision;
            String rejected;
            String proofRevision;

            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                if (step == 4) {
                    proofRevision = Stage.revisionOf(book, id);
                    assertEquals(proofRevision, json.readTree(message.input()).required("本轮获准版本").asText());
                    assertEquals(corrected, book.draft(id).orElseThrow().body());
                    assertFalse(message.input().contains("$x^2^3$"));
                    // Stop at the real proof dispatch, before any proof work is accepted.
                }
                var reply = script.send(request, message, search, independent, step);
                if (step != 3) return reply;
                var envelope = json.readTree(reply);
                var data = (ObjectNode) envelope.required("data");
                // Replace the script's deliberately invalid quotation with the actual excerpt.
                data.set("before", article.optimization().required("before"));
                if (rejected == null) {
                    originalRevision = Stage.revisionOf(book, id);
                    data.put("body", broken);
                    rejected = envelope.toString();
                    return rejected;
                }
                assertEquals(originalRevision, Stage.revisionOf(book, id));
                assertEquals(1, book.store().open(id).versions().size());
                assertTrue(book.articleBuildVerified(id, 1));
                assertEquals(original, book.draft(id).orElseThrow());
                assertTrue(RevisionRecovery.load(book, id, 1, profile).isEmpty());
                String input = message.input();
                assertTrue(input.contains("未采纳的交付草稿"), "未说明上一轮交稿未被采纳");
                assertTrue(input.contains(diagnostic), diagnostic);
                assertTrue(input.contains(rejected), "主笔未收到完整的待修答复");
                assertFalse(input.contains("Double superscript"));
                assertFalse(input.contains(profile.toAbsolutePath().toString()));
                data.put("body", corrected);
                return envelope.toString();
            }
        };
        ResearchRun result;
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(1, new OpeningStage(),
                2, new JournalStage(), 3, new OptimizeStage(), 4, new ProofStage()), ignored -> {})) {
            result = pilot.start(book.run(id).orElseThrow(), 35, Stage.revisionOf(book, id), channel)
                    .toCompletableFuture().get(150, TimeUnit.SECONDS);
        }
        assertEquals(List.of(1, 2, 3, 3), script.steps, result.gaps()::toString);
        assertEquals(4, result.step());
        assertEquals(ResearchRun.Status.BLOCKED, result.status());
        assertEquals(0, result.used());
        var reopened = new Notebook(home, profile, collection);
        assertEquals(result, reopened.run(id).orElseThrow());
        assertEquals(2, reopened.store().open(id).versions().size());
        assertEquals(original, reopened.draft(id, 1).orElseThrow());
        assertEquals(corrected, reopened.draft(id, 2).orElseThrow().body());
        assertTrue(reopened.articleBuildVerified(id, 1));
        assertTrue(reopened.articleBuildVerified(id, 2));
        var reports = result.history().stream().filter(e -> e.step() == 3 && e.report() != null).toList();
        assertEquals(List.of(Action.RETRY, Action.PASS), reports.stream().map(ResearchRun.Event::action).toList());
        var retry = reports.getFirst();
        assertTrue(retry.gaps().stream().anyMatch(g -> g.startsWith(diagnostic)), retry.gaps()::toString);
        assertEquals(channel.originalRevision, retry.report().revision());
        assertTrue(retry.report().receipts().isEmpty());
        var passed = reports.getLast().report();
        assertNotEquals(channel.originalRevision, passed.revision());
        assertEquals(channel.proofRevision, passed.revision());
        assertEquals(Stage.revisionOf(reopened, id), passed.revision());
        assertTrue(passed.receipts().stream().anyMatch(r -> r.check() == Check.TARGET));
    }
}
