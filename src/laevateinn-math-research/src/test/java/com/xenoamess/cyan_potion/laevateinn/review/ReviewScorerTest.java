package com.xenoamess.cyan_potion.laevateinn.review;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static java.math.BigDecimal.valueOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReviewScorerTest {
    private static final Path PUBLIC = Path.of("math_research_public");
    private final ReviewScorer scorer = new ReviewScorer(PUBLIC);
    private final Map<String, BigDecimal> foundation = new LinkedHashMap<>();
    private final Map<String, BigDecimal> contribution = new LinkedHashMap<>();

    ReviewScorerTest() {
        for (String key : ("correctness novelty depth proof_completeness lean_quality counterexamples "
                + "literature efficiency reproducibility direction").split(" ")) {
            foundation.put(key, valueOf(4));
        }
        foundation.put("correctness", valueOf(5));
        foundation.put("depth", valueOf(3));
        contribution.put("novelty", valueOf(3));
        contribution.put("depth", valueOf(4));
    }

    private ReviewScorer.Input input(String id) {
        return new ReviewScorer.Input("paper", "revision", id, "literature-v1", foundation, contribution, null);
    }

    private ReviewScorer.Score score(ReviewScorer.Result result, String key) {
        return result.scores().stream().filter(s -> s.key().equals(key)).findFirst().orElseThrow();
    }

    private ReviewScorer localCopy(Path root) throws IOException {
        var snapshot = new RuleLoader(PUBLIC).snapshot(5, RuleLoader.Role.INDEPENDENT);
        for (String name : snapshot.paths()) {
            Files.createDirectories(root.resolve(name).getParent());
            Files.copy(PUBLIC.resolve(name), root.resolve(name));
        }
        return new ReviewScorer(root);
    }

    @Test
    void actualPublicScorerSeparatesDisplayRawAndEligibility() throws IOException {
        var first = scorer.evaluate(input("one"), null);
        assertFalse(first.sameScores());
        assertTrue(first.missing().isEmpty());
        assertEquals(15, first.scores().size());
        assertEquals(new BigDecimal("81.0"), score(first, "quality").display());
        assertEquals(new BigDecimal("69.0"), score(first, "contribution").display());
        assertTrue(scorer.isCurrent(first, "paper", "revision"));
        assertFalse(scorer.isCurrent(first, "another", "revision"));
        assertFalse(scorer.isCurrent(first, "paper", "changed"));
        assertFalse(scorer.evaluate(input(" one "), first).sameScores());
        var second = scorer.evaluate(input("two"), first);
        assertTrue(second.sameScores());
        assertTrue(second.summary().contains("两轮原分与精确综合分一致"));
        assertTrue(second.summary().contains("仍需独立核验"));
        assertTrue(second.differences().isEmpty());
        foundation.put("efficiency", valueOf(3.5));
        var third = scorer.evaluate(input("three"), second);
        assertFalse(third.sameScores());
        assertEquals(valueOf(4), second.input().foundation().get("efficiency"));
        assertTrue(third.summary().contains("研究效率  4 → 3.5（差值 -0.5）"));
        assertFalse(third.summary().contains("尚未确认一致"));
        assertFalse(third.summary(false).contains("尚未确认一致"));
    }

    @Test
    void compareRevisionsOfOnePaperOnly() throws IOException {
        var first = scorer.evaluate(input("one"), null);
        var next = new ReviewScorer.Input("paper", "changed", "two", "literature-v1",
                foundation, contribution, null);
        var different = new ReviewScorer.Input("other", "changed", "two", "literature-v1",
                foundation, contribution, null);
        assertTrue(scorer.evaluate(next, first).sameScores());
        var other = scorer.evaluate(different, first);
        assertFalse(other.sameScores());
        assertTrue(other.summary().contains("另一篇论文"));
    }

    @Test
    void missingAndNullAreNeverEqualOrBorrowedFromFoundation() throws IOException {
        contribution.clear();
        foundation.put("depth", null);
        var first = scorer.evaluate(input("one"), null);
        var second = scorer.evaluate(input("two"), first);
        assertFalse(second.sameScores());
        assertTrue(second.missing().contains("已验证贡献 · 研究新颖性"));
        assertTrue(second.missing().contains("学术贡献增量"));
        assertTrue(second.summary().contains("两轮均未评分 · 数学成果质量"));
        assertFalse(second.missing().contains("研究可信度"));
    }

    @Test
    void scopeAndCommonEvidenceAreRequiredForComparison() throws IOException {
        var first = scorer.evaluate(input("one"), null);
        foundation.remove("efficiency");
        var other = new ReviewScorer.Input("paper", "revision", "two", "literature-v2",
                foundation, contribution, foundation.keySet());
        var result = scorer.evaluate(other, first);
        assertFalse(result.sameScores());
        assertTrue(result.summary().contains("证据基准不同"));
        assertTrue(result.summary().contains("本轮不再适用 · 研究效率"));
        var missing = new ReviewScorer.Input("paper", "revision", "three", null,
                foundation, contribution, foundation.keySet());
        assertTrue(scorer.evaluate(missing, result).missing().contains("共同证据基准"));
    }

    @Test
    void preservedDecimalsDistinguishTwoScoresWithTheSameDisplay(@TempDir Path root) throws IOException {
        var local = localCopy(root);
        var policy = root.resolve(ReviewTool.POLICY);
        Files.writeString(policy, Files.readString(policy).replace("\"novelty\": 55", "\"novelty\": 50.1")
                .replace("\"depth\": 45", "\"depth\": 49.9"));
        var first = local.evaluate(input("one"), null);
        contribution.put("novelty", valueOf(4));
        contribution.put("depth", valueOf(3));
        var second = local.evaluate(input("two"), first);
        assertEquals(score(first, "contribution").display(), score(second, "contribution").display());
        assertEquals(new BigDecimal("69.98"), score(first, "contribution").exact());
        assertEquals(new BigDecimal("70.02"), score(second, "contribution").exact());
        assertFalse(second.sameScores());
        assertTrue(second.summary().contains("已验证贡献 · 成果深度  4 → 3"));
        assertTrue(second.summary().contains("70.0（精确值 69.98） → 70.0（精确值 70.02）（差值 +0.04）"));
    }

    @Test
    void noImprovementClaimAgainstAnAbsentOrIncompatibleExternalBaseline() throws IOException {
        var first = scorer.evaluate(input("one"), null);
        foundation.put("depth", valueOf(5));
        var changed = new ReviewScorer.Input("paper", "v2", "two", "different", foundation, contribution, null);
        var result = scorer.evaluate(changed, first);
        assertTrue(result.summary().contains("证据基准不同"));
        assertFalse(result.summary().contains("差值"));
        assertFalse(result.summary().contains(" → "));
        for (String basis : java.util.List.of("待补", "\u200b", "…")) {
            var before = new ReviewScorer.Input("paper", "v1", "one", basis, foundation, contribution, null);
            var after = new ReviewScorer.Input("paper", "v2", "two", basis, foundation, contribution, null);
            var duplicate = scorer.evaluate(after, scorer.evaluate(before, null));
            assertFalse(duplicate.sameScores());
            assertTrue(duplicate.missing().contains("共同证据基准"));
            assertFalse(duplicate.summary().contains("上轮评分记录与复算结果不符"));
        }
    }

    @Test
    void neverComputesAPhantomDeltaFromAnInconsistentArchivedScore() throws IOException {
        var first = scorer.evaluate(input("one"), null);
        var rows = new java.util.ArrayList<>(first.scores());
        var old = rows.getFirst();
        rows.set(0, new ReviewScorer.Score(old.source(), old.key(), old.label(), valueOf(1), valueOf(1)));
        var corrupt = new ReviewScorer.Result(first.input(), first.rulesDigest(), first.policyDigest(),
                first.toolDigest(), rows, first.missing(), first.differences(), false);
        foundation.put("efficiency", valueOf(3));
        var result = scorer.evaluate(input("two"), corrupt);
        assertFalse(result.sameScores());
        assertTrue(result.summary().contains("上轮评分记录"));
        assertFalse(result.summary().contains("1 → "));
    }

    @Test
    void changeOfRulesRequiresExplicitReassessment(@TempDir Path root) throws IOException {
        var local = localCopy(root);
        var first = local.evaluate(input("one"), null);
        var policy = root.resolve(ReviewTool.POLICY);
        Files.writeString(policy, Files.readString(policy).replace("\"correctness\": 30", "\"correctness\": 35")
                .replace("\"depth\": 25", "\"depth\": 20"));
        var second = local.evaluate(input("two"), first);
        assertEquals(new BigDecimal("83.0"), score(second, "quality").display());
        assertFalse(local.isCurrent(first, "paper", "revision"));
        assertFalse(second.sameScores());
        assertTrue(second.summary().contains("复评上一冻结稿"));
    }

    @Test
    void rejectChangedPythonAndInvalidRawScores(@TempDir Path root) throws IOException {
        var local = localCopy(root);
        var marker = root.resolve("unexpected.txt");
        Files.writeString(root.resolve(ReviewTool.SCRIPT), "open(r'" + marker + "', 'w').close()");
        assertThrows(IOException.class, () -> local.evaluate(input("one"), null));
        assertFalse(Files.exists(marker));
        foundation.put("depth", valueOf(4.7));
        assertThrows(IOException.class, () -> scorer.evaluate(input("two"), null));
        foundation.put("depth", valueOf(4));
        contribution.put("wrong_dimension", valueOf(5));
        assertThrows(IOException.class, () -> scorer.evaluate(input("three"), null));
    }
}
