package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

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

    @Test void unscoredSupplementStopsThePilotBeforeAnotherPaidPair() throws Exception {
        var digest = RuleLoader.selected(home, profile).scoringSnapshot(5, RuleLoader.Role.COORDINATOR).digest();
        String excerpt = "A singleton has no edges.";
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean continueVerification() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                assertEquals(6, step);
                assertTrue(message.instructions().contains("仅补审"));
                calls.add(independent ? "reader" : "writer");
                assertTrue(calls.size() <= 6, "Unexpected automatic dispatch");
                var data = independent ? AuditJourneyTest.review(book, id, 1, home, profile, excerpt, false)
                        : AuditJourneyTest.respond(excerpt, false);
                if (independent) {
                    var basis = Pattern.compile("(?m)^本版核对码 (RV1-[a-f0-9]{64})$").matcher(message.input());
                    assertTrue(basis.find());
                    data.put("basis", basis.group(1));
                    var row = (ObjectNode) data.required("scores").iterator().next();
                    row.putNull("score").put("gap", "本项缺原始依据。");
                }
                return """
                        {"status":"INCOMPLETE","summary":"本版缺少一项评分。","quote":"缺少一项评分",
                         "gaps":["缺少原始依据。"],"data":%s}
                        """.formatted(data.put("reviewRules", digest));
            }
        };
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(6, new ReferenceStage()), ignored -> {})) {
            var ready = book.saveRun(id, ResearchRun.start(id, 6, 2).instruct("scores", "补审本稿。"));
            var result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(120, TimeUnit.SECONDS);
            assertEquals(List.of("reader", "writer", "reader", "writer", "reader", "writer"), calls, result.gaps()::toString);
            assertTrue(result.awaitingReferenceChoice(), result.gaps()::toString);
            assertTrue(ResearchPilot.awaitingChoice(result));
            assertEquals(result, new Notebook(home, profile).run(id).orElseThrow());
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

    private ResearchRun afterPreviousProof() {
        var pending = ResearchRun.start(id, 4, 2).dispatch(revision, "old-policy");
        var checks = StepReport.required(4).stream()
                .map(check -> new StepReport.Receipt(check, revision, "local", check.name())).toList();
        String text = "本版全文所有数学结论均已完成形式化证明。";
        var ready = pending.finish(pending.pending().id(),
                new StepReport(revision, text, StepReport.Meaning.COMPLETE, text, List.of(), checks));
        assertEquals(5, ready.step());
        return ready;
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void reopenedPaperRechecksItsOwnProofBeforeFreezingReviewMaterials() throws Exception {
        String lock = "leanprover/lean4:v" + System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        id = book.start(book.topics().add("Identities", "An equality.").id(), lock, 2).id();
        String statement = "Theorem 1. One equals one.";
        book.saveArticle(id, 0, "Identities", statement + "\nProof. Reflexivity.");
        revision = Stage.revisionOf(book, id);
        var rows = List.of(new ClaimDesk.Row("C1", List.of(1), statement, "无", "正文第 2 行", "Auto.one"));
        String question = "theorem Auto.one : (1 : Nat) = 1 := by sorry\n";
        assertTrue(ClaimDesk.proposeProofSources(book, id, 1, profile, rows, question, question.replace("sorry", "rfl")));
        var installed = ClaimDesk.activateAutomatic(book, id, 1, profile).orElseThrow();
        var ready = book.saveRun(id, afterPreviousProof());
        var context = new Stage.Context(book, home, profile, ready, 1, 70, revision);
        ProofStageInventory.read(context, installed, "old", true);

        Path other = home.resolve("other");
        var reopened = new Notebook(home, other);
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                throw new AssertionError("Expected the read-only reviewer");
            }
            @Override public ResearchPilot.Response reviewObserved(UUID request, Message message, int step,
                                                                    ReviewMaterials review) throws IOException {
                assertEquals(5, step);
                assertEquals(revision, review.revision());
                assertEquals(Set.of("article.txt", "build.json", "pages.txt", "claims.json", "execution.json",
                        "Challenge.lean", "Solution.lean"), review.documents().keySet());
                calls.add("review");
                throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
            }
        };
        String key = "laevateinn.proof.nativeRoot";
        String prior = System.setProperty(key, System.getProperty("laevateinn.test.nativeLean"));
        try (var pilot = new ResearchPilot(reopened, home, other, 1, Map.of(5, new ReviewStage()), ignored -> { })) {
            var result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(10, TimeUnit.MINUTES);
            assertEquals(List.of("review"), calls, result.gaps()::toString);
            assertEquals(0, result.used());
            assertTrue(ProofStage.current(new Stage.Context(reopened, home, other, result, 1, 70, revision)));
            assertTrue(ClaimDesk.automatic(reopened, id, 1, other).isEmpty());
        } finally {
            if (prior == null) System.clearProperty(key);
            else System.setProperty(key, prior);
        }
    }

    @Test void staleLocalProofStopsBeforeSpendingAnotherReviewWithoutTheLeanDocuments() throws Exception {
        var result = execute(afterPreviousProof(), false);
        assertTrue(calls.isEmpty());
        assertEquals(0, result.used());
        assertEquals(ResearchRun.Status.BLOCKED, result.status());
        assertTrue(result.gaps().stream().anyMatch(gap -> gap.contains("尚未发送审稿请求")), result.gaps().toString());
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
