package com.xenoamess.cyan_potion.laevateinn.review;

import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer.Input;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ReviewMetricsTest {
    private static final Set<String> REQUIRED = Set.of("correctness", "depth", "proof_completeness",
            "lean_quality", "counterexamples", "literature", "reproducibility");

    private String policy() throws IOException {
        return Files.readString(Path.of("math_research_public", ReviewTool.POLICY));
    }

    private Input input(Map<String, BigDecimal> raw, Map<String, BigDecimal> verified) {
        return new Input("paper", "edition", "one", "basis", raw, verified, REQUIRED);
    }

    @Test
    void weightedHalfPointUsesVerifiedRowsAndRoundsOnlyTheDisplay() throws IOException {
        var tool = ReviewMetrics.parse(policy().replace("\"novelty\": 55", "\"novelty\": 50.50")
                .replace("\"depth\": 45", "\"depth\": 49.50"));
        var primary = new LinkedHashMap<String, BigDecimal>();
        REQUIRED.forEach(key -> primary.put(key, BigDecimal.ZERO));
        var previous = input(primary, Map.of("novelty", new BigDecimal("0.5"), "depth", BigDecimal.ZERO));
        var current = input(primary, Map.of("depth", new BigDecimal("0.0"), "novelty", new BigDecimal("0.5")));
        var result = tool.score(current, previous);
        assertTrue(result.sameScores());
        var rows = result.scores();
        assertEquals(List.of("correctness", "depth", "proof_completeness", "lean_quality", "counterexamples",
                "literature", "reproducibility", "novelty", "depth", "quality", "credibility", "contribution"),
                rows.stream().map(ReviewScorer.Score::key).toList());
        assertEquals("已验证贡献 · 研究新颖性", rows.get(7).label());
        assertEquals(new BigDecimal("5.050"), rows.getLast().exact());
        assertEquals(new BigDecimal("5.1"), rows.getLast().display());
    }

    @Test
    void exactWeightsKeepDigitsBeyondBinaryPrecision() throws IOException {
        var tool = ReviewMetrics.parse(policy().replace("\"novelty\": 55", "\"novelty\": 50.00000000000000000001")
                .replace("\"depth\": 45", "\"depth\": 49.99999999999999999999"));
        var input = input(Map.of(), Map.of("novelty", BigDecimal.valueOf(5), "depth", BigDecimal.ZERO));
        var output = tool.score(input, input);
        assertEquals(new BigDecimal("50.00000000000000000001"), output.scores().getLast().exact());
        assertFalse(output.sameScores());
        assertNull(output.scores().getFirst().exact());
    }

    @Test
    void rejectsChangedSchemaFieldsScoreSourcesAndWeightsBeforeScoring() throws IOException {
        var policy = policy();
        for (var invalid : List.of(policy + "{}", policy.replace("schema_version", "other_version"),
                policy.replace("\"2.0\"", "\"\u00a0\""), policy.replace("description_zh", "notes"),
                policy.replace("\"key\": \"efficiency\"", "\"key\": \"unknown\""),
                policy.replace("\"key\": \"direction\"", "\"key\": \"novelty\""),
                policy.replace("\"key\": \"contribution\"", "\"key\": \"quality\""),
                policy.replace("verified_contribution", "foundation"),
                policy.replace("\"score_source\"", "\"other_source\""),
                policy.replace("\"weights\":", "\"score_source\":\"verified_contribution\", \"weights\":"),
                policy.replace("\"novelty\": 55", "\"novelty\": 55, \"novelty\": 55"),
                policy.replace("\"novelty\": 55", "\"direction\": 55"),
                policy.replace("\"novelty\": 55", "\"novelty\": \"55\""),
                policy.replace("\"novelty\": 55", "\"novelty\": true"),
                policy.replace("\"novelty\": 55", "\"novelty\": 55.00000000000000000000000000001"),
                policy.replace("\"novelty\": 55", "\"novelty\": 0").replace("\"depth\": 45", "\"depth\": 100"))) {
            assertThrows(IOException.class, () -> ReviewMetrics.parse(invalid));
        }
    }

    @Test
    void rejectsInvalidScoresScopeAndInvisibleLabelsWithoutDisplayingRejectedValues() throws IOException {
        var tool = ReviewMetrics.parse(policy());
        for (var invalid : List.of(input(Map.of("efficiency", BigDecimal.ONE), Map.of()),
                input(Map.of(), Map.of("correctness", BigDecimal.ONE)),
                input(Map.of("correctness", new BigDecimal("4.50000000000000000001")), Map.of()),
                input(Map.of("correctness", new BigDecimal("-0.5")), Map.of()),
                input(Map.of(), Map.of("depth", new BigDecimal("5.5"))),
                new Input("p", "v", "r", "base", Map.of(), Map.of(), Set.of("correctness")))) {
            assertThrows(IOException.class, () -> tool.score(invalid, null));
            assertThrows(IOException.class, () -> tool.score(input(Map.of(), Map.of()), invalid));
        }
        for (String mark : List.of("\u00a0", "\u200d", "\ue000", "\\n")) {
            var bad = policy().replace("数学正确性", "private" + mark + "label");
            var error = assertThrows(IOException.class,
                    () -> ReviewMetrics.parse(bad).score(input(Map.of(), Map.of()), null));
            assertFalse(error.getMessage().contains("private"));
        }
    }
}
