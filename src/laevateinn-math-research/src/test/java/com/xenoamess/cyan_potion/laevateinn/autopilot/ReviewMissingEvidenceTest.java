package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewDesk;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewStageArchive;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Both replies have arrived. A broken sheet must not authorize another pair of requests. */
final class ReviewMissingEvidenceTest {
    private static final String SENTENCE = "A singleton tree has no edges.";
    private static final String ISSUE = "请在第一段补充单顶点图没有自环的理由。";
    private static final String SOURCE = "https://example.invalid/trees";
    @TempDir Path profile;

    private Stage.Context start(int step, boolean compiled) throws Exception {
        var home = Path.of(".");
        var book = new Notebook(home, profile, profile.resolve("collection"));
        var id = book.start(book.topics().add("Trees", "Count the edges.").id(), "stable", 2).id();
        if (compiled) {
            assumeTrue(TexCompiler.available());
            book.saveArticle(id, 0, "Trees", "Every tree is connected [1].\n" + SENTENCE
                    + "\n\n# References\n[1] A. Example. Trees. 2025. " + SOURCE);
        } else book.saveDraft(id, "Trees", SENTENCE);
        var rules = RuleLoader.selected(home, profile).snapshot(step, RuleLoader.Role.COORDINATOR).digest();
        var revision = Stage.revisionOf(book, id);
        var pending = book.saveRun(id, ResearchRun.start(id, step, 2).dispatch(revision, rules));
        return new Stage.Context(book, home, profile, pending, 1, 70, revision);
    }

    private static ObjectNode review(Stage.Context c) throws IOException {
        var data = JsonNodeFactory.instance.objectNode().put("basis", "R1").put("excerpt", SENTENCE)
                .put("review", "核对了第一段单顶点图的边数。").put("noAdvice", false).put("exhausted", false);
        data.putArray("issues").add(ISSUE);
        var scores = data.putObject("scores");
        for (String line : ReviewDesk.template(c.notebook(), c.id(), 1, c.home(), c.profile()).lines().toList()) {
            if (line.startsWith("基础·") || line.startsWith("已验证贡献·")) {
                scores.putObject(line.substring(0, line.length() - 1)).put("score", 1.5).put("at", "第一段")
                        .put("reason", "单顶点情形缺少自环说明").put("gap", "需要解释无自环").put("confidence", "高");
            }
        }
        assertFalse(scores.isEmpty());
        return data;
    }

    private static ObjectNode coordination() {
        var data = JsonNodeFactory.instance.objectNode().put("clear", false).put("excerpt", SENTENCE)
                .put("impact", "第一段应说明简单图的限制").putNull("replacement");
        data.putArray("resolutions");
        return data;
    }

    private static Stage.Answer answer(ObjectNode data, boolean blind) {
        var time = Instant.EPOCH.plusSeconds(blind ? 0 : 2);
        return new Stage.Answer(data, blind ? "reader" : "main", true, time, time.plusSeconds(1),
                blind, StepReport.Meaning.COMPLETE, List.of(SOURCE));
    }

    private static ResearchRun finish(Stage.Context c, Stage.Evidence evidence) throws IOException {
        var meaning = evidence.requiresPlayer() ? StepReport.Meaning.BLOCKED : StepReport.Meaning.COMPLETE;
        var report = new StepReport(evidence.revision(), "本轮审阅结束。", meaning, "审阅结束",
                evidence.gaps(), evidence.receipts(), evidence.gaps().size());
        return c.run().finish(c.run().pending().id(), c.currentRevision(), report);
    }

    private static void assertStopped(Stage.Context c, Stage.Evidence evidence) throws IOException {
        assertTrue(evidence.requiresPlayer());
        assertTrue(evidence.receipts().isEmpty());
        assertFalse(evidence.gaps().isEmpty());
        var stopped = finish(c, evidence);
        assertEquals(ResearchRun.Status.BLOCKED, stopped.status());
        assertEquals(ResearchRun.Action.BLOCK, stopped.history().getLast().action());
        assertEquals(1, stopped.used());
        assertTrue(stopped.used() < stopped.limit());
        assertThrows(IllegalStateException.class, () -> stopped.dispatch(c.revision(), c.run().pending().rulesVersion()));
        assertFalse(Files.exists(c.profile().resolve("reviews")));
    }

    @Test void missingScoreFieldsStopEvenWhenThereIsAnActionableComment() throws Exception {
        var c = start(5, false);
        var full = review(c);
        for (String field : List.of("score", "at", "reason", "gap", "confidence")) {
            var data = full.deepCopy();
            ((ObjectNode) data.get("scores").iterator().next()).remove(field);
            var blind = answer(data, true);
            assertThrows(IllegalArgumentException.class, () -> ReviewStage.checkIndependent(c, blind), field);
            assertStopped(c, new ReviewStage().apply(c, answer(coordination(), false), blind));
        }
    }

    @Test void aSourceSetIdCannotSubstituteForTheEditionCode() throws Exception {
        var c = start(5, true);
        var basis = ReviewBasis.read(c).orElseThrow();
        var data = review(c);
        data.remove("basis");
        for (var sheet : List.of(data, data.deepCopy().put("basis", basis.externalId()))) {
            var blind = answer(sheet, true);
            assertThrows(IllegalArgumentException.class, () -> ReviewStage.checkIndependent(c, blind));
            var evidence = new ReviewStage().apply(c, answer(coordination(), false), blind);
            assertTrue(evidence.gaps().stream().anyMatch(g -> g.contains("核对码")));
            assertStopped(c, evidence);
        }
    }

    @Test void supplementaryReviewNeedsBothRuleBindings() throws Exception {
        var c = start(6, false);
        var policy = RuleLoader.selected(c.home(), profile).scoringSnapshot(5, RuleLoader.Role.COORDINATOR).digest();
        for (boolean independent : new boolean[]{true, false}) {
            var prompt = new ReferenceStage().format(c, independent);
            assertTrue(prompt.contains("外层 data 另加 reviewRules 字符串，与 excerpt 同级"));
        }
        var blind = answer(review(c), true);
        assertThrows(IllegalArgumentException.class, () -> ReviewStage.checkIndependent(c, blind));
        assertStopped(c, ReviewStage.recheck(c, answer(coordination().put("reviewRules", policy), false), blind));
        var bound = answer(review(c).put("reviewRules", policy), true);
        ReviewStage.checkIndependent(c, bound);
        assertStopped(c, ReviewStage.recheck(c, answer(coordination(), false), bound));
    }

    @Test void missingCoordinatorBindingForcesAnotherPassAtStepSixWithoutCertification() throws Exception {
        var c = start(6, true);
        var policy = RuleLoader.selected(c.home(), profile).scoringSnapshot(5, RuleLoader.Role.INDEPENDENT).digest();
        var data = review(c).put("reviewRules", policy).put("basis", ReviewBasis.read(c).orElseThrow().receiptId());
        var blind = answer(data, true);
        ReviewStage.checkIndependent(c, blind);
        var evidence = new ReferenceStage().apply(c, answer(coordination(), false), blind);
        assertFalse(evidence.requiresPlayer());
        assertTrue(evidence.receipts().isEmpty());
        assertTrue(evidence.gaps().stream().anyMatch(g -> g.contains("补审")));
        var retry = finish(c, evidence);
        assertEquals(ResearchRun.Status.READY, retry.status());
        assertEquals(6, retry.step());
        assertEquals(ResearchRun.Action.RETRY, retry.history().getLast().action());
        assertEquals(1, retry.used());
        assertFalse(Files.exists(c.profile().resolve("reviews")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void lowScoresAndExplicitlyUnscoredItemsKeepConcreteAdviceActionable(boolean unscored) throws Exception {
        var c = start(5, false);
        var data = review(c);
        if (unscored) ((ObjectNode) data.get("scores").iterator().next()).putNull("score");
        var blind = answer(data, true);
        ReviewStage.checkIndependent(c, blind);
        var evidence = new ReviewStage().apply(c, answer(coordination(), false), blind);
        assertFalse(evidence.requiresPlayer());
        assertTrue(ReviewStageArchive.outstanding(c.notebook(), c.id(), profile).values().stream()
                .anyMatch(issue -> issue.text().equals(ISSUE)));
        if (!unscored) assertTrue(evidence.receipts().stream().anyMatch(r -> r.check() == StepReport.Check.REVIEW));
        var retry = finish(c, evidence);
        assertEquals(ResearchRun.Action.RETRY, retry.history().getLast().action());
        assertEquals(ResearchRun.Status.READY, retry.status());
        assertEquals(2, retry.dispatch(c.revision(), c.run().pending().rulesVersion()).pending().number());
    }
}
