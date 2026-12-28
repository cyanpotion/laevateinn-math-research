package com.xenoamess.cyan_potion.laevateinn.review;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;

/** Step 5 score verification only. Never infers independence, evidence quality or workflow completion. */
public final class ReviewScorer {
    private final Path root;
    private final RuleLoader rules;

    /** Use the bundled public package, never a paper directory or a private script path. */
    public ReviewScorer(Path publicRules) {
        root = publicRules.toAbsolutePath().normalize();
        rules = new RuleLoader(root);
    }

    /** Use the selected review instructions with the bundled scoring policy. */
    public ReviewScorer(Path gameHome, Path profile) {
        root = gameHome.resolve("math_research_public").toAbsolutePath().normalize();
        rules = RuleLoader.selected(gameHome, profile);
    }

    /** Read the independent review instructions and check the selected library's scoring compatibility. */
    public RuleLoader.Snapshot snapshot() throws IOException {
        return rules.scoringSnapshot(5, RuleLoader.Role.INDEPENDENT);
    }

    /** Validate the pinned reference and the complete v2 policy without submitting any scores. */
    public String preflight() throws IOException {
        var snapshot = snapshot();
        ReviewTool.checkAvailable(root, snapshot);
        return snapshot.digest();
    }

    /**
     * Raw scores from a separately recorded review. A missing key or null is unscored.
     * A null applicable set selects all foundation dimensions. The evidence basis identifies
     * the shared external comparison baseline, independently of the manuscript revision.
     */
    public record Input(String paperId, String revision, String reviewId, String evidenceBasis,
                        Map<String, BigDecimal> foundation, Map<String, BigDecimal> verifiedContribution,
                        Set<String> applicable) {
        public Input {
            paperId = paperId.strip();
            revision = revision.strip();
            reviewId = reviewId.strip();
            if (paperId.isBlank() || revision.isBlank() || reviewId.isBlank()) {
                throw new IllegalArgumentException("须指定论文、受审版本和审稿记录编号");
            }
            foundation = Collections.unmodifiableMap(new LinkedHashMap<>(foundation));
            verifiedContribution = Collections.unmodifiableMap(new LinkedHashMap<>(verifiedContribution));
            applicable = applicable == null ? null : Set.copyOf(applicable);
        }
    }

    /** One raw or composite score. Both numbers are null when the tool reports a gap. */
    public record Score(String source, String key, String label, BigDecimal exact, BigDecimal display) {
        private String value() {
            if (exact == null) {
                return "未评分";
            }
            if (display == null) {
                return exact.toString();
            }
            return display.toString() + (exact.compareTo(display) == 0
                    ? "" : "（精确值 " + exact + "）");
        }
    }

    /** Frozen output for the current review, including raw sources and the matching rules snapshot. */
    public record Result(Input input, String rulesDigest, String policyDigest, String toolDigest,
                         List<Score> scores, List<String> missing, List<String> differences, boolean sameScores) {
        public Result {
            scores = List.copyOf(scores);
            missing = List.copyOf(missing);
            differences = List.copyOf(differences);
            sameScores = sameScores && input != null && hasBasis(input.evidenceBasis())
                    && missing.isEmpty() && differences.isEmpty()
                    && rulesDigest != null && !rulesDigest.isBlank()
                    && policyDigest != null && !policyDigest.isBlank() && toolDigest != null && !toolDigest.isBlank()
                    && completeTable(input, scores);
        }

        /** Human-readable score report. It cannot stand in for a StepReport receipt. */
        public String summary() {
            return summary(true);
        }

        /** The local review desk can place the comparison above the full score table. */
        public String summary(boolean includeDifferences) {
            var lines = new StringJoiner("\n");
            scores.forEach(score -> lines.add(score.label + "  " + score.value()));
            missing.forEach(item -> lines.add("待补 · " + item));
            if (includeDifferences) differences.forEach(item -> lines.add("对照 · " + item));
            lines.add(sameScores ? "两轮原分与精确综合分一致" : "尚未确认两轮同口径评分一致");
            return lines.add("仍需独立核验审稿记录、改进意见和改动补验。").toString();
        }
    }

    /**
     * Evaluate the v2 scorecard locally. Supply only the immediately preceding review, or null.
     * A changed rubric requires an explicit reassessment of the earlier frozen manuscript.
     */
    public Result evaluate(Input current, Result previous) throws IOException {
        var snapshot = snapshot();
        var differences = new ArrayList<String>();
        if (previous == null) {
            differences.add("缺少上一轮审稿");
        } else if (!previous.input.paperId.equals(current.paperId)) {
            differences.add("上一轮属于另一篇论文");
        } else if (previous.input.reviewId.equals(current.reviewId)) {
            differences.add("重复的审稿记录不能充当两轮");
        } else if (!matchesRules(previous, snapshot)) {
            differences.add("第 5 步规范、量表或评分工具已变更或缺少摘要，须按新口径复评上一冻结稿");
        }
        Input prior = differences.isEmpty() ? previous.input : null;
        var output = ReviewTool.run(root, snapshot, current, prior);
        var missing = new ArrayList<String>();
        if (!hasBasis(current.evidenceBasis)) {
            missing.add("共同证据基准");
        }
        for (var score : output.scores()) {
            if (score.exact == null) {
                missing.add(score.label);
            }
        }
        if (prior != null) {
            if (!hasBasis(prior.evidenceBasis)) {
                differences.add("上轮未提供证据基准");
            } else if (!prior.evidenceBasis.equals(current.evidenceBasis)) {
                differences.add("证据基准不同");
            }
            // Check the historical rows against their own inputs even when today's assessment differs.
            if (!matchesArchive(previous.scores, output.priorScores())
                    || output.sameScores() && hasBasis(prior.evidenceBasis) && !previous.missing.isEmpty()) {
                differences.add("上轮评分记录与复算结果不符，请核对原表的缺项和精确值");
            }
            compare(output.priorScores(), output.scores(), differences);
        }
        return new Result(current, snapshot.digest(), snapshot.hashes().get(ReviewTool.POLICY),
                snapshot.hashes().get(ReviewTool.SCRIPT), output.scores(), missing, differences, output.sameScores());
    }

    /** Verify the caller's current frozen manuscript identity and re-read all step 5 dependencies. */
    public boolean isCurrent(Result report, String paperId, String revision) throws IOException {
        return report.input.paperId.equals(paperId) && report.input.revision.equals(revision)
                && matchesRules(report, snapshot());
    }

    // Restored records may have an aggregate digest but lack the individual scoring receipts.
    private static boolean matchesRules(Result report, RuleLoader.Snapshot snapshot) {
        return snapshot.digest().equals(report.rulesDigest)
                && report.policyDigest != null && report.policyDigest.equals(snapshot.hashes().get(ReviewTool.POLICY))
                && report.toolDigest != null && report.toolDigest.equals(snapshot.hashes().get(ReviewTool.SCRIPT));
    }

    private static boolean hasBasis(String value) {
        if (value == null) return false;
        String id = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC)
                .replaceAll("[\\p{Z}\\p{Cf}\\s]", "").toLowerCase(java.util.Locale.ROOT);
        return switch (id) {
            case "无", "同上", "待补", "待查", "未核对", "未核实", "未核定", "未评分",
                    "不适用", "证据不足", "未提供", "n/a", "unknown", "none", "null" -> false;
            default -> id.codePoints().anyMatch(Character::isLetterOrDigit);
        };
    }

    // Reports can be opened offline. A stored equality flag cannot replace missing rows, or
    // override raw inputs. Only the public scorer computes the three v2 composite values.
    private static boolean completeTable(Input input, List<Score> scores) {
        var foundation = new LinkedHashMap<>(input.foundation);
        var verified = new LinkedHashMap<>(input.verifiedContribution);
        var composites = new HashSet<>(Set.of("quality", "credibility", "contribution"));
        if (input.applicable != null && !input.applicable.equals(foundation.keySet())) return false;
        for (var row : scores) {
            if (row.exact == null || row.display == null || row.source == null || row.key == null) return false;
            if (row.source.equals("composite")) {
                if (!composites.remove(row.key)) return false;
                continue;
            }
            BigDecimal raw = switch (row.source) {
                case "foundation" -> foundation.remove(row.key);
                case "verified_contribution" -> verified.remove(row.key);
                default -> null;
            };
            if (!equalScore(row.exact, raw) || !equalScore(row.display, raw)) return false;
        }
        return foundation.isEmpty() && verified.isEmpty() && composites.isEmpty();
    }

    private static boolean equalScore(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    private static boolean matchesArchive(List<Score> archived, List<Score> recalculated) {
        if (archived.size() != recalculated.size()) return false;
        var rows = new LinkedHashMap<String, Score>();
        for (var score : recalculated) rows.put(score.source + "." + score.key, score);
        for (var saved : archived) {
            var row = rows.remove(saved.source + "." + saved.key);
            if (row == null || !row.label.equals(saved.label) || !equalScore(row.exact, saved.exact)
                    || !equalScore(row.display, saved.display)) return false;
        }
        return true;
    }

    private static void compare(List<Score> previous, List<Score> current, List<String> differences) {
        Map<String, Score> remaining = new LinkedHashMap<>();
        for (var old : previous) remaining.put(old.source + "." + old.key, old);
        boolean comparable = differences.isEmpty() && remaining.size() == current.size()
                && current.stream().allMatch(s -> remaining.containsKey(s.source + "." + s.key));
        for (var now : current) {
            var old = remaining.remove(now.source + "." + now.key);
            if (old == null) {
                differences.add("本轮新增适用维度 · " + now.label);
            } else if (old.exact == null && now.exact == null) {
                differences.add("两轮均未评分 · " + now.label);
            } else if (old.exact == null || now.exact == null) {
                differences.add(now.label + (old.exact == null ? " · 上轮未评分" : " · 本轮未评分"));
            } else if (comparable && old.exact.compareTo(now.exact) != 0) {
                var delta = now.exact.subtract(old.exact).stripTrailingZeros();
                differences.add(now.label + "  " + old.value() + " → " + now.value()
                        + "（差值 " + (delta.signum() > 0 ? "+" : "") + delta.toPlainString() + "）");
            }
        }
        remaining.values().forEach(s -> differences.add("本轮不再适用 · " + s.label));
    }
}
