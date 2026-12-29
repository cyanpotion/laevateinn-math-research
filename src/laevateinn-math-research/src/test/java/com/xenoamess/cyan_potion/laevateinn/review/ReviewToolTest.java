package com.xenoamess.cyan_potion.laevateinn.review;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ReviewToolTest {
    private static final Path PUBLIC = Path.of("math_research_public");
    private static final ReviewScorer.Input INPUT =
            new ReviewScorer.Input("paper", "r", "one", "baseline", Map.of(), Map.of(), null);

    private RuleLoader.Snapshot snapshot() throws IOException {
        return new RuleLoader(PUBLIC).snapshot(5, RuleLoader.Role.INDEPENDENT);
    }

    @Test
    void removedAfterSnapshotReportsOnlyThePublicRelativeName(@TempDir Path temp) throws IOException {
        var snapshot = snapshot();
        var failure = assertThrows(IOException.class, () -> ReviewTool.run(temp, snapshot, INPUT, null));
        assertTrue(failure.getMessage().contains(ReviewTool.SCRIPT));
        assertFalse(failure.getMessage().contains(temp.toString()));
    }

    private void copyPublicRules(Path temp) throws IOException {
        for (var file : snapshot().paths()) {
            Files.createDirectories(temp.resolve(file).getParent());
            Files.copy(PUBLIC.resolve(file), temp.resolve(file));
        }
    }

    @Test
    void normalizedReferenceStillRequiresTheOriginalSnapshotBytesAtScoringTime(@TempDir Path temp) throws IOException {
        copyPublicRules(temp);
        var reference = temp.resolve(ReviewTool.SCRIPT);
        String script = Files.readString(reference).replace("\r\n", "\n");
        Files.writeString(reference, script.replace("\n", "\r\n"));
        var local = new ReviewScorer(temp);
        var approved = local.snapshot();
        assertEquals(approved.digest(), local.preflight());
        assertEquals(15, ReviewTool.run(temp, approved, INPUT, null).scores().size());
        Files.writeString(reference, script);
        assertThrows(IOException.class, () -> ReviewTool.run(temp, approved, INPUT, null));
    }

    @Test
    void policyChangeAfterApprovalInvalidatesScoringAndPreflight(@TempDir Path temp) throws IOException {
        copyPublicRules(temp);
        var approved = new ReviewScorer(temp).snapshot();
        ReviewTool.checkAvailable(temp, approved);
        var policy = temp.resolve(ReviewTool.POLICY);
        Files.writeString(policy, Files.readString(policy).replace("数学正确性", "数学正确度"));
        assertThrows(IOException.class, () -> ReviewTool.run(temp, approved, INPUT, null));
        assertThrows(IOException.class, () -> ReviewTool.checkAvailable(temp, approved));
    }

    @Test
    void largeEscapedLabelsSurviveBothReviewsWithTheirExactScores(@TempDir Path temp) throws IOException {
        copyPublicRules(temp);
        var policy = temp.resolve(ReviewTool.POLICY);
        String label = "测".repeat(24_000) + "末";
        Files.writeString(policy, Files.readString(policy).replaceFirst("数学正确性", label));
        var approved = new ReviewScorer(temp).snapshot();
        var current = withScore(new BigDecimal("4.5"));
        var previous = withScore(new BigDecimal("4.0"));
        var both = ReviewTool.run(temp, approved, current, previous);
        assertEquals(15, both.scores().size());
        assertEquals(15, both.priorScores().size());
        assertEquals(label, both.scores().getFirst().label());
        assertEquals(label, both.priorScores().getFirst().label());
        assertEquals(new BigDecimal("4.5"), both.scores().getFirst().exact());
        assertEquals(new BigDecimal("4.0"), both.priorScores().getFirst().exact());
        assertFalse(both.sameScores());
    }

    @Test
    void reportLimitsDecimalTextLengthAndAcceptsCompactZeroes() throws IOException {
        var snapshot = snapshot();
        for (var value : new BigDecimal[]{BigDecimal.ZERO.setScale(1500), BigDecimal.valueOf(4).setScale(998)}) {
            var input = withScore(value);
            var report = ReviewTool.run(PUBLIC, snapshot, input, input);
            assertEquals(value, report.scores().getFirst().exact());
            assertEquals(value, report.priorScores().getFirst().display());
        }
        var tooLong = withScore(BigDecimal.valueOf(4).setScale(999));
        assertThrows(IOException.class, () -> ReviewTool.run(PUBLIC, snapshot, tooLong, null));
        assertThrows(IOException.class, () -> ReviewTool.run(PUBLIC, snapshot, INPUT, tooLong));
    }

    private ReviewScorer.Input withScore(BigDecimal value) {
        return new ReviewScorer.Input("paper", "r", "one", "baseline", Map.of("correctness", value), Map.of(), null);
    }

    @Test
    void snapshotAndScoringAcceptLongExactWeightSumsButRejectSparseExponents(@TempDir Path temp) throws IOException {
        copyPublicRules(temp);
        var policy = temp.resolve(ReviewTool.POLICY);
        // Together the first three terms carry to 98 at scale 1080. Each token is short enough to decode.
        var text = Files.readString(policy)
                .replace("\"correctness\": 30", "\"correctness\": 97." + "9".repeat(920))
                .replace("\"depth\": 25", "\"depth\": 9." + "9".repeat(159) + "e-921")
                .replace("\"proof_completeness\": 25", "\"proof_completeness\": 1e-1080")
                .replace("\"lean_quality\": 15", "\"lean_quality\": 1")
                .replace("\"counterexamples\": 5", "\"counterexamples\": 1");
        Files.writeString(policy, text);
        var scorer = new ReviewScorer(temp);
        var approved = scorer.snapshot();
        assertEquals(approved.digest(), scorer.preflight());
        assertEquals(15, ReviewTool.run(temp, approved, INPUT, null).scores().size());
        var sparse = text.replace("1e-1080", "1e-200000");
        Files.writeString(policy, sparse);
        assertThrows(IOException.class, scorer::snapshot);
        assertThrows(IOException.class, () -> ReviewMetrics.parse(sparse));
    }

    @Test
    void cancelledScoringPreservesTheInterrupt() throws IOException {
        var snapshot = snapshot();
        try {
            Thread.currentThread().interrupt();
            var error = assertThrows(IOException.class, () -> ReviewTool.run(PUBLIC, snapshot, INPUT, null));
            assertTrue(Thread.currentThread().isInterrupted());
            assertTrue(error.getMessage().contains("已中断"));
        } finally {
            Thread.interrupted();
        }
    }

    private static ReviewScorer.Input complete(String id, String basis) {
        var foundation = Map.of("correctness", BigDecimal.ONE, "depth", BigDecimal.ONE,
                "proof_completeness", BigDecimal.ONE, "lean_quality", BigDecimal.ONE,
                "counterexamples", BigDecimal.ONE, "literature", BigDecimal.ONE, "reproducibility", BigDecimal.ONE);
        var verified = Map.of("depth", BigDecimal.ONE, "novelty", BigDecimal.ONE);
        return new ReviewScorer.Input("p", "r", id, basis, foundation, verified, foundation.keySet());
    }

    @Test
    void longBibliographicBasisDoesNotDisplaceRawScoresAndStillHasToMatch() throws IOException {
        var approved = snapshot();
        String basis = "R1-".repeat(100_000);
        var earlier = complete("a", basis);
        var same = complete("b", basis);
        var other = complete("c", basis + "R2");
        assertTrue(ReviewTool.run(PUBLIC, approved, same, earlier).sameScores());
        assertFalse(ReviewTool.run(PUBLIC, approved, other, earlier).sameScores());
    }

    @Test
    void longReviewIdentifiersStillDistinguishRoundsWithoutAppearingInReportsOrErrors() throws IOException {
        var scorer = new ReviewScorer(PUBLIC);
        String prefix = "private".repeat(40_000);
        var prior = complete(prefix + "A", "base");
        var first = scorer.evaluate(prior, null);
        assertFalse(scorer.evaluate(prior, first).sameScores());
        var second = scorer.evaluate(complete(prefix + "B", "base"), first);
        assertTrue(second.sameScores());
        assertFalse(second.summary().contains("private"));
        var invalid = new ReviewScorer.Input("p", "r", prefix + "C", "base",
                Map.of("correctness", new BigDecimal("4.1")), Map.of(), null);
        var approved = snapshot();
        var error = assertThrows(IOException.class, () -> ReviewTool.run(PUBLIC, approved, INPUT, invalid));
        assertTrue(error.getMessage().contains("半分"));
        assertFalse(error.getMessage().contains("private"));
    }
}
