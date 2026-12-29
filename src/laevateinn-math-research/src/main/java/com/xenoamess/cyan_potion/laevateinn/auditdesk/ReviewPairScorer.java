package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer.Input;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer.Result;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer.Score;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Reproduce both archived scorecards before applying a ruling to disposable copies. */
final class ReviewPairScorer {
    private static final String CONTRIBUTION = "已验证贡献 · ";

    private ReviewPairScorer() {}

    static boolean consistent(ReviewScorer scorer, Result previous, Result current, ReviewAdjudication ruling)
            throws IOException {
        require(scorer != null && previous != null && current != null && ruling != null);
        var a = previous.input();
        var b = current.input();
        require(a != null && b != null && a.paperId().equals(b.paperId()) && a.revision().equals(b.revision())
                && ReviewStageArchive.automatic(a.reviewId()) && ReviewStageArchive.automatic(b.reviewId())
                && a.reviewId().equals(ruling.previous()) && !a.reviewId().equals(b.reviewId())
                && a.evidenceBasis() != null && a.evidenceBasis().equals(b.evidenceBasis())
                && a.foundation().keySet().equals(b.foundation().keySet())
                && a.verifiedContribution().keySet().equals(b.verifiedContribution().keySet()));
        var first = replay(scorer, previous);
        var second = replay(scorer, current);
        require(sameRules(first, second));

        var oldBase = new LinkedHashMap<>(a.foundation());
        var newBase = new LinkedHashMap<>(b.foundation());
        var oldContribution = new LinkedHashMap<>(a.verifiedContribution());
        var newContribution = new LinkedHashMap<>(b.verifiedContribution());
        var remaining = new LinkedHashMap<>(ruling.differences());
        var dimensions = new HashSet<String>();
        for (var row : first.scores()) {
            if (row.source().equals("composite")) continue;
            boolean verified = row.source().equals("verified_contribution");
            require(verified ? row.label().startsWith(CONTRIBUTION) : row.source().equals("foundation"));
            String field = verified ? "已验证贡献·" + row.label().substring(CONTRIBUTION.length()).strip()
                    : "基础·" + row.label().strip();
            require(dimensions.add(field));
            var left = verified ? oldContribution : oldBase;
            var right = verified ? newContribution : newBase;
            if (left.get(row.key()).compareTo(right.get(row.key())) == 0) continue;
            var finding = remaining.remove(field);
            require(finding != null);
            left.put(row.key(), finding.previous());
            right.put(row.key(), finding.current());
        }
        require(remaining.isEmpty());

        var adjusted = scorer.evaluate(copy(a, oldBase, oldContribution), null);
        var compared = scorer.evaluate(copy(b, newBase, newContribution), adjusted);
        require(sameRules(first, adjusted) && sameRules(first, compared)
                && adjusted.missing().isEmpty() && compared.missing().isEmpty());
        return compared.sameScores();
    }

    private static Input copy(Input original, Map<String, BigDecimal> foundation, Map<String, BigDecimal> verified) {
        return new Input(original.paperId(), original.revision(), original.reviewId(), original.evidenceBasis(),
                foundation, verified, original.applicable());
    }

    private static Result replay(ReviewScorer scorer, Result saved) throws IOException {
        var input = saved.input();
        require(saved.missing().isEmpty()
                && (input.applicable() == null || input.applicable().equals(input.foundation().keySet()))
                && input.foundation().values().stream().allMatch(ReviewPairScorer::valid)
                && input.verifiedContribution().values().stream().allMatch(ReviewPairScorer::valid));
        var replay = scorer.evaluate(input, null);
        require(replay.missing().isEmpty() && sameRules(replay, saved) && rows(replay).equals(rows(saved)));
        return replay;
    }

    private static boolean sameRules(Result calculated, Result other) {
        return calculated.rulesDigest().equals(other.rulesDigest())
                && calculated.policyDigest().equals(other.policyDigest())
                && calculated.toolDigest().equals(other.toolDigest());
    }

    // Keep exact and displayed values distinct. Decimal scale alone does not change a score.
    private static Set<Score> rows(Result result) {
        var rows = new HashSet<Score>();
        for (var row : result.scores()) {
            require(row.exact() != null && row.display() != null);
            require(rows.add(new Score(row.source(), row.key(), row.label(),
                    row.exact().stripTrailingZeros(), row.display().stripTrailingZeros())));
        }
        return rows;
    }

    private static boolean valid(BigDecimal score) {
        return score != null && score.signum() >= 0 && score.compareTo(BigDecimal.valueOf(5)) <= 0
                && score.multiply(BigDecimal.TWO).stripTrailingZeros().scale() <= 0;
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("两轮审稿原表、复算结果或裁定差异项不符。");
    }
}
