package com.xenoamess.cyan_potion.laevateinn.review;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer.Input;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer.Score;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** In-process implementation of the pinned v2 rubric. The policy supplies order, labels and weights. */
final class ReviewMetrics {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES).build();
    private static final Set<String> FOUNDATION = Set.of("correctness", "novelty", "depth", "proof_completeness",
            "lean_quality", "counterexamples", "literature", "efficiency", "reproducibility", "direction");
    private static final Set<String> REQUIRED = Set.of("correctness", "depth", "proof_completeness",
            "lean_quality", "counterexamples", "literature", "reproducibility");
    private static final Map<String, Set<String>> COMPONENTS = Map.of(
            "quality", Set.of("correctness", "depth", "proof_completeness", "lean_quality", "counterexamples"),
            "credibility", Set.of("correctness", "proof_completeness", "lean_quality", "counterexamples",
                    "literature", "reproducibility"),
            "contribution", Set.of("novelty", "depth"));
    private static final String VERIFIED = "verified_contribution";
    private static final BigDecimal HALF = BigDecimal.valueOf(5, 1);
    private static final BigDecimal FIVE = BigDecimal.valueOf(5);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private final Map<String, String> labels = new LinkedHashMap<>();
    private final Map<String, Map<String, BigDecimal>> composites = new LinkedHashMap<>();

    static ReviewMetrics parse(String policy) throws IOException {
        try {
            return new ReviewMetrics(JSON.readTree(policy), policy.length());
        } catch (IOException | RuntimeException invalid) {
            // Parser diagnostics may include a field, value or excerpt from a rejected policy.
            throw new IOException("审稿量表无效，请核对第 5 步量表版本、维度、评分来源和权重。");
        }
    }

    private ReviewMetrics(JsonNode policy, int textLength) {
        require(policy.path("schema_version").isNumber()
                && policy.path("schema_version").decimalValue().compareTo(BigDecimal.TWO) == 0);
        field(policy, "rubric_version");
        var foundation = policy.path("foundation");
        require(foundation.isArray());
        for (var item : foundation) dimension(item, FOUNDATION);
        require(labels.keySet().equals(FOUNDATION));
        var metrics = policy.path("composite");
        require(metrics.isArray());
        for (var item : metrics) {
            String key = dimension(item, COMPONENTS.keySet());
            String source = item.has("score_source") ? field(item, "score_source") : "foundation";
            require(source.equals(key.equals("contribution") ? VERIFIED : "foundation"));
            var weights = item.path("weights");
            require(weights.isObject());
            var values = new LinkedHashMap<String, BigDecimal>();
            var total = BigDecimal.ZERO;
            for (var entry : weights.properties()) {
                require(entry.getValue().isNumber());
                BigDecimal weight = entry.getValue().decimalValue();
                // Positive weights summing to 100 must supply enough digits to carry to the units place.
                require(weight.signum() > 0 && weight.compareTo(HUNDRED) <= 0 && weight.scale() <= textLength);
                values.put(entry.getKey(), weight);
                total = total.add(weight);
            }
            require(values.keySet().equals(COMPONENTS.get(key)) && total.compareTo(HUNDRED) == 0);
            composites.put(key, values);
        }
        require(composites.keySet().equals(COMPONENTS.keySet()));
    }

    private String dimension(JsonNode item, Set<String> keys) {
        String key = field(item, "key");
        String label = field(item, "label_zh");
        field(item, "description_zh");
        require(keys.contains(key) && labels.putIfAbsent(key, label) == null);
        return key;
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException();
    }

    private static String field(JsonNode item, String name) {
        String value = item.path(name).textValue();
        require(nonblank(value));
        return value;
    }

    private static boolean nonblank(String value) {
        return value != null && value.codePoints().anyMatch(c ->
                !Character.isWhitespace(c) && !Character.isSpaceChar(c) && c != 0x85);
    }

    private static boolean printable(int c) {
        return c == ' ' || switch (Character.getType(c)) {
            case Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE,
                    Character.UNASSIGNED, Character.SPACE_SEPARATOR, Character.LINE_SEPARATOR,
                    Character.PARAGRAPH_SEPARATOR -> false;
            default -> true;
        };
    }

    ReviewTool.Output score(Input current, Input previous) throws IOException {
        try {
            var now = rows(current);
            var before = previous == null ? List.<Score>of() : rows(previous);
            boolean same = previous != null && nonblank(previous.evidenceBasis())
                    && previous.evidenceBasis().equals(current.evidenceBasis()) && sameScores(before, now);
            return new ReviewTool.Output(now, before, same);
        } catch (RuntimeException invalid) {
            throw new IOException("评分未通过，请核对适用维度、量表和 0 至 5 的半分原分。");
        }
    }

    private List<Score> rows(Input input) {
        var applicable = input.applicable() == null ? FOUNDATION : input.applicable();
        var verified = composites.get("contribution").keySet();
        require(applicable.containsAll(REQUIRED) && FOUNDATION.containsAll(applicable)
                && applicable.containsAll(input.foundation().keySet())
                && verified.containsAll(input.verifiedContribution().keySet()));
        var rows = new ArrayList<Score>();
        for (String key : labels.keySet()) {
            if (applicable.contains(key)) rows.add(raw("foundation", key, input.foundation().get(key)));
        }
        for (String key : verified) rows.add(raw(VERIFIED, key, input.verifiedContribution().get(key)));
        composites.forEach((key, weights) -> {
            var raw = key.equals("contribution") ? input.verifiedContribution() : input.foundation();
            var exact = aggregate(weights, raw);
            var display = exact == null ? null : exact.setScale(1, RoundingMode.HALF_UP);
            rows.add(new Score("composite", key, label(key), exact, display));
        });
        return List.copyOf(rows);
    }

    private String label(String key) {
        String label = labels.get(key);
        require(label.codePoints().allMatch(ReviewMetrics::printable));
        return label;
    }

    private Score raw(String source, String key, BigDecimal value) {
        if (value != null && value.signum() != 0) {
            require(value.compareTo(HALF) >= 0 && value.compareTo(FIVE) <= 0 && value.remainder(HALF).signum() == 0);
        }
        String label = (source.equals(VERIFIED) ? "已验证贡献 · " : "") + label(key);
        return new Score(source, key, label, value, value);
    }

    private static BigDecimal aggregate(Map<String, BigDecimal> weights, Map<String, BigDecimal> raw) {
        // Match the v2 decimal context, including preferred trailing zeroes on high-scale inputs.
        var context = new MathContext(5 + weights.values().stream().mapToInt(BigDecimal::precision).sum(),
                RoundingMode.HALF_EVEN);
        var sum = BigDecimal.ZERO;
        for (var entry : weights.entrySet()) {
            var score = raw.get(entry.getKey());
            if (score == null) return null;
            sum = sum.add(score.multiply(entry.getValue(), context), context);
        }
        return sum.divide(FIVE, context);
    }

    // Both lists use the same policy order. The keys capture the effective applicability set.
    private static boolean sameScores(List<Score> before, List<Score> now) {
        if (before.size() != now.size()) return false;
        for (int i = 0; i < before.size(); i++) {
            var a = before.get(i);
            var b = now.get(i);
            if (!a.source().equals(b.source()) || !a.key().equals(b.key())
                    || a.exact() == null || b.exact() == null || a.exact().compareTo(b.exact()) != 0) return false;
        }
        return true;
    }
}
