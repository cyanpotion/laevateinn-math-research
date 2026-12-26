package com.xenoamess.cyan_potion.laevateinn.review;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static java.math.BigDecimal.valueOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReviewContinuityTest {
    private static final Path PUBLIC = Path.of("math_research_public");
    private static final JsonMapper JSON = new JsonMapper();
    private final ReviewScorer scorer = new ReviewScorer(PUBLIC);
    private final Map<String, BigDecimal> foundation = new LinkedHashMap<>();

    ReviewContinuityTest() throws IOException {
        var policy = JSON.readTree(Files.readAllBytes(PUBLIC.resolve(ReviewTool.POLICY)));
        for (var entry : policy.path("foundation")) foundation.put(entry.path("key").asText(), valueOf(4));
    }

    private ReviewScorer.Input input(String id) {
        return new ReviewScorer.Input("paper", "v1", id, "basis", foundation,
                Map.of("novelty", valueOf(3), "depth", valueOf(4)), null);
    }

    @Test
    void opposingRawChangesPreserveAllThreeOfficialTotalsButNeverConverge() throws IOException {
        var first = scorer.evaluate(input("one"), null);
        foundation.put("depth", valueOf(5));
        foundation.put("proof_completeness", valueOf(3));
        foundation.put("literature", valueOf(5));
        var second = scorer.evaluate(input("two"), first);
        assertEquals(composites(first), composites(second));
        assertEquals(3, second.differences().size());
        assertFalse(second.sameScores());
    }

    @Test
    void zeroIsAScoreButAnUnassessedEvidenceBasisCannotMakeTwoRoundsComparable() throws IOException {
        foundation.replaceAll((key, value) -> BigDecimal.ZERO);
        var verified = Map.of("novelty", BigDecimal.ZERO, "depth", BigDecimal.ZERO);
        for (String basis : List.of("未核定", "不适用", "Ｎ／Ａ", "外部对照-0")) {
            var first = scorer.evaluate(new ReviewScorer.Input("paper", "v1", "one", basis,
                    foundation, verified, null), null);
            var second = scorer.evaluate(new ReviewScorer.Input("paper", "v2", "two", basis,
                    foundation, verified, null), first);
            assertTrue(second.scores().stream().allMatch(row -> row.exact().signum() == 0));
            boolean supplied = basis.equals("外部对照-0");
            assertEquals(supplied, second.sameScores(), basis);
            assertEquals(!supplied, second.missing().contains("共同证据基准"), basis);
        }
    }

    @Test
    void restoredSecondRoundCannotClaimStabilityAfterLosingOrDuplicatingARawScore() throws IOException {
        var first = scorer.evaluate(input("one"), null);
        var second = scorer.evaluate(input("two"), first);
        var saved = JSON.readTree(JSON.writeValueAsBytes(second));
        assertTrue(JSON.treeToValue(saved, ReviewScorer.Result.class).sameScores());
        var rows = (ArrayNode) saved.get("scores");
        var removed = rows.remove(0);
        assertFalse(JSON.treeToValue(saved, ReviewScorer.Result.class).sameScores());
        rows.add(rows.get(0));
        assertFalse(JSON.treeToValue(saved, ReviewScorer.Result.class).sameScores());
        ((ObjectNode) removed).put("exact", 0);
        rows.set(rows.size() - 1, removed);
        assertFalse(JSON.treeToValue(saved, ReviewScorer.Result.class).sameScores());
    }

    @Test
    void savedEqualityFlagCannotOverrideAMissingApplicableScore() throws IOException {
        foundation.remove("efficiency");
        var first = scorer.evaluate(input("one"), null);
        var second = scorer.evaluate(input("two"), first);
        assertFalse(second.sameScores());
        assertTrue(second.missing().contains("研究效率"));
        var stale = new ReviewScorer.Result(second.input(), second.rulesDigest(), second.policyDigest(),
                second.toolDigest(), second.scores(), second.missing(), List.of(), true);
        assertFalse(stale.sameScores());
    }

    @Test
    void omittedOrDuplicatedArchivedRowsCannotBeRepairedByAssumingTheInputsAreComplete() throws IOException {
        var first = scorer.evaluate(input("one"), null);
        var tree = JSON.readTree(JSON.writeValueAsBytes(first));
        var rows = (ArrayNode) tree.get("scores");
        var removed = rows.remove(0);
        var missing = JSON.treeToValue(tree, ReviewScorer.Result.class);
        assertFalse(scorer.evaluate(input("two"), missing).sameScores());
        rows.add(removed).add(removed);
        var duplicate = JSON.treeToValue(tree, ReviewScorer.Result.class);
        assertFalse(scorer.evaluate(input("two"), duplicate).sameScores());
    }

    @Test
    void restoredReviewRequiresBothOriginalToolAndPolicyReceiptsEvenWhenTotalsMatch() throws IOException {
        var first = scorer.evaluate(input("one"), null);
        var second = scorer.evaluate(input("two"), first);
        assertTrue(second.sameScores());
        for (String field : List.of("policyDigest", "toolDigest", "rulesDigest")) {
            var saved = (ObjectNode) JSON.readTree(JSON.writeValueAsBytes(second));
            for (boolean missing : List.of(true, false)) {
                if (missing) saved.remove(field);
                else saved.put(field, "mismatched");
                var restored = JSON.treeToValue(saved, ReviewScorer.Result.class);
                if (missing) assertFalse(restored.sameScores(), field);
                assertFalse(scorer.isCurrent(restored, "paper", "v1"), field);
                var retried = scorer.evaluate(input("three"), restored);
                assertFalse(retried.sameScores(), field);
                assertTrue(retried.summary().contains("复评上一冻结稿"));
                assertFalse(retried.summary().contains("mismatched"));
            }
        }
    }

    @Test
    void archivedPrecisionLossCannotBeHiddenByIdenticalDisplayOrRecomputedRawScores(@TempDir Path root)
            throws IOException {
        for (String name : new RuleLoader(PUBLIC).snapshot(5, RuleLoader.Role.INDEPENDENT).paths()) {
            Files.createDirectories(root.resolve(name).getParent());
            Files.copy(PUBLIC.resolve(name), root.resolve(name));
        }
        var policy = root.resolve(ReviewTool.POLICY);
        Files.writeString(policy, Files.readString(policy)
                .replace("\"novelty\": 55", "\"novelty\": 50.0000000000000001")
                .replace("\"depth\": 45", "\"depth\": 49.9999999999999999"));
        var local = new ReviewScorer(root);
        var first = local.evaluate(input("one"), null);
        byte[] bytes = JSON.writeValueAsBytes(first);
        var exact = JSON.readValue(bytes, ReviewScorer.Result.class);
        assertTrue(local.evaluate(input("two"), exact).sameScores());

        // An untyped JSON tree uses binary doubles. The original 69.99999999999999998 becomes 70.
        var lossy = JSON.treeToValue(JSON.readTree(bytes), ReviewScorer.Result.class);
        var original = composites(first).getLast();
        var archived = composites(lossy).getLast();
        assertEquals(0, original.display().compareTo(archived.display()));
        assertTrue(original.exact().compareTo(archived.exact()) < 0);
        var result = local.evaluate(input("two"), lossy);
        assertFalse(result.sameScores());
        assertTrue(result.summary().contains("上轮评分记录"));
    }

    private static List<ReviewScorer.Score> composites(ReviewScorer.Result result) {
        return result.scores().stream().filter(score -> score.source().equals("composite")).toList();
    }
}
