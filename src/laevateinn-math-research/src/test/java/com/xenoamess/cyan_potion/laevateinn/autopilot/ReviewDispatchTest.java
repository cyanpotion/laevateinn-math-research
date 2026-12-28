package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** No network. Exercise both the normal review and the step-six prerequisite through the real scheduler. */
class ReviewDispatchTest {
    @TempDir Path home;
    private Path profile, rules, script;
    private Notebook book;
    private String id, revision;
    private final List<String> calls = new ArrayList<>();

    @BeforeEach void prepare() throws Exception {
        assumeTrue(TexCompiler.available());
        AuditJourneyTest.copyRules(home, 4);
        rules = home.resolve("math_research_public");
        script = rules.resolve("analysis/render_review_zh.py");
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        id = book.start(book.topics().add("Trees", "Which trees are paths?").id(), "stable", 2).id();
        book.saveArticle(id, 0, "Trees", "Every tree is connected [1].\nA singleton has no edges.\n\n"
                + "# References\n[1] A. Example. Trees. 2025. https://example.org/trees");
        revision = Stage.revisionOf(book, id);
    }

    private ResearchRun execute(ResearchRun ready, boolean changeDuringReview) throws Exception {
        var policy = new RuleLoader(rules);
        var audit = policy.snapshot(6, RuleLoader.Role.COORDINATOR).digest();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                calls.add(step + (independent ? ".independent" : ".main"));
                assertEquals(step == 6 || independent, search);
                if (!changeDuringReview || !independent) {
                    throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                }
                assertTrue(message.instructions().contains("本轮仅补审"));
                var scorer = new ReviewScorer(rules);
                String original = scorer.preflight();
                assertTrue(message.instructions().contains(original));
                // Both copies are approved by the scorer, but only one was sent to the independent reader.
                String text = Files.readString(script);
                Files.writeString(script, text.contains("\r\n") ? text.replace("\r\n", "\n") : text.replace("\n", "\r\n"));
                assertNotEquals(original, scorer.preflight());
                assertEquals(audit, policy.snapshot(6, RuleLoader.Role.COORDINATOR).digest());
                return """
                        {"status":"COMPLETE","summary":"审稿已完成。","quote":"已完成","gaps":[],
                         "data":{"reviewRules":"%s"}}
                        """.formatted(original);
            }
        };
        var stages = Map.<Integer, Stage>of(5, new ReviewStage(), 6, new ReferenceStage());
        try (var pilot = new ResearchPilot(book, home, profile, 1, stages, ignored -> { })) {
            var result = pilot.start(book.saveRun(id, ready), 70, revision, channel)
                    .toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(result, new Notebook(home, profile).run(id).orElseThrow());
            return result;
        }
    }

    @Test void changedScorerStopsStepFiveBeforeAnyCharge() throws Exception {
        rejectUntrustedScript(5);
    }

    @Test void changedScorerStopsSupplementaryReviewBeforeAnyCharge() throws Exception {
        rejectUntrustedScript(6);
    }

    private void rejectUntrustedScript(int step) throws Exception {
        Files.writeString(script, "\n# local change\n", StandardOpenOption.APPEND);
        assertThrows(IOException.class, () -> new ReviewScorer(rules).preflight());
        var result = execute(ResearchRun.start(id, step, 2).instruct("boundary", "核对边界"), false);
        assertEquals(List.of(), calls);
        assertEquals(ResearchRun.Status.BLOCKED, result.status());
        assertEquals(ResearchRun.Action.REJECT, result.history().getLast().action());
        assertEquals(0, result.used());
        assertTrue(result.gaps().stream().anyMatch(s -> s.contains("审稿")));
        assertFalse(Files.exists(profile.resolve("reviews")));
    }

    @Test void changingOnlyTheStepFiveVersionDuringSupplementDoesNotLaunchASecondRequest() throws Exception {
        var result = execute(ResearchRun.start(id, 6, 2).instruct("boundary", "核对边界"), true);
        assertEquals(List.of("6.independent"), calls);
        assertEquals(ResearchRun.Status.BLOCKED, result.status());
        assertEquals(ResearchRun.Action.INTERRUPT, result.history().getLast().action());
        assertEquals(1, result.used());
        assertEquals(6, result.step());
        assertTrue(result.gaps().stream().anyMatch(s -> s.contains("审稿")));
        assertFalse(Files.exists(profile.resolve("reviews")));
    }

    @Test void missingProofEvidenceDoesNotHideTheCurrentManuscriptOrExposeProofDocuments() throws Exception {
        var review = ResearchRun.start(id, 5, 2).dispatch(revision, "review", ResearchRun.CallIds.random());
        book.saveRun(id, review);
        var context = new Stage.Context(book, home, profile, review, 1, 70, revision);
        var material = ReviewMaterials.freeze(context);
        assertFalse(material.hasProof());
        assertEquals(java.util.Set.of("article.txt", "pages.txt", "build.json"), material.documents().keySet());
        assertTrue(material.instructions().contains("研究效率参考"));
        assertTrue(material.documents().get("article.txt").contains("Every tree is connected"));
        assertTrue(material.documents().get("pages.txt").contains("[PDF page 1]"));
        assertFalse(material.documents().get("build.json").contains(id));
        assertEquals(material, ReviewMaterials.freeze(context));
        book.saveRun(id, review.pause());
        assertThrows(IOException.class, () -> ReviewMaterials.freeze(context));
    }

    @Test void explicitSkipDoesNotMakeCitationAuditDependOnTheScoringScript() throws Exception {
        var run = ResearchRun.start(id, 5, 2);
        while (run.status() == ResearchRun.Status.READY) {
            var pending = run.dispatch(revision, "earlier");
            run = pending.finish(pending.pending().id(), StepReport.unverified(revision, "无审稿材料"));
        }
        Files.writeString(script, "\n# local change\n", StandardOpenOption.APPEND);
        var stopped = execute(run.skip(), false);
        assertTrue(stopped.skipped().contains(5));
        assertEquals(List.of("6.main"), calls);
        assertEquals(0, stopped.used());
    }
}
