package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewAdjudication.Finding;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer.Input;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer.Result;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer.Score;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewPairScorer.consistent;
import static org.junit.jupiter.api.Assertions.*;

class ReviewPairScorerTest {
    private static final Path PUBLIC = Path.of("math_research_public");
    private static final String FIRST = "auto-" + UUID.randomUUID();
    private static final String SECOND = "auto-" + UUID.randomUUID();
    private static final String BASE = "基础·成果深度";
    private static final String VERIFIED = "已验证贡献·成果深度";
    private static final String NOVELTY = "已验证贡献·研究新颖性";
    private static final Finding AGREED = finding("3.5", "3.5");
    private static final ReviewAdjudication RULING = new ReviewAdjudication(FIRST,
            Map.of(BASE, AGREED, VERIFIED, finding("2.5", "2.5"), NOVELTY, finding("3", "3.0")));
    private final ReviewScorer scorer = new ReviewScorer(PUBLIC);
    private final Result first;
    private final Result second;

    ReviewPairScorerTest() throws IOException {
        var form = ScoreForm.template(PUBLIC).replace("证据基准=", "证据基准=literature-A")
                .replace("基础·研究新颖性=", "基础·研究新颖性=不适用")
                .replaceAll("(?m)^((?:基础|已验证贡献)·[^=\\n]+)=$", "$1=4");
        first = scorer.evaluate(ScoreForm.parse(PUBLIC, "paper", "v2", FIRST, form), null);
        var next = form.replace(BASE + "=4", BASE + "=2").replace(VERIFIED + "=4", VERIFIED + "=5")
                .replace(NOVELTY + "=4", NOVELTY + "=1.5").replace("基础·研究效率=4", "基础·研究效率=4.0");
        second = scorer.evaluate(ScoreForm.parse(PUBLIC, "paper", "v2", SECOND, next), first);
    }

    private static Finding finding(String previous, String current) {
        return new Finding(new BigDecimal(previous), new BigDecimal(current), "定理一", "核对边界情形及引理的假设。");
    }

    @Test void replaysBothSheetsAndPreservesBothOriginalsIncludingTheOptionalFoundationGap() throws IOException {
        assertFalse(second.sameScores());
        assertFalse(first.input().applicable().contains("novelty"));
        assertTrue(consistent(scorer, first, second, RULING));
        assertEquals(new BigDecimal("4"), first.input().verifiedContribution().get("depth"));
        assertEquals(new BigDecimal("2"), second.input().foundation().get("depth"));
        assertEquals(first, scorer.evaluate(first.input(), null));
        assertEquals(second, scorer.evaluate(second.input(), first));

        var differences = new LinkedHashMap<>(RULING.differences());
        differences.put(VERIFIED, finding("2.5", "3"));
        assertFalse(consistent(scorer, first, second, new ReviewAdjudication(FIRST, differences)));
    }

    @Test void aRealDifferenceInAnUnweightedRowSurvivesEvenWithIdenticalComposites() throws IOException {
        var a = first.input();
        var base = new LinkedHashMap<>(a.foundation());
        base.put("efficiency", BigDecimal.ONE);
        var b = scorer.evaluate(new Input(a.paperId(), a.revision(), SECOND, a.evidenceBasis(),
                base, a.verifiedContribution(), a.applicable()), first);
        assertFalse(consistent(scorer, first, b,
                new ReviewAdjudication(FIRST, Map.of("基础·研究效率", finding("3", "3.5")))));
    }

    @Test void requiresAllAndOnlyChangedRawDimensionsUsingFullModelKeys() {
        var missing = new LinkedHashMap<>(RULING.differences());
        missing.remove(NOVELTY);
        invalid(first, second, new ReviewAdjudication(FIRST, missing));
        for (String extra : List.of("基础·研究新颖性", "基础·研究效率", "基础·数学成果质量", "基础·其他")) {
            var rows = new LinkedHashMap<>(RULING.differences());
            rows.put(extra, AGREED);
            invalid(first, second, new ReviewAdjudication(FIRST, rows));
        }
        invalid(first, second, new ReviewAdjudication(SECOND, RULING.differences()));
        invalid(first, second, null);
    }

    @Test void requiresDistinctAutomaticReviewsOfTheSamePaperRevisionEvidenceAndScope() throws IOException {
        var b = second.input();
        var base = b.foundation();
        var verified = b.verifiedContribution();
        var reduced = new LinkedHashMap<>(base);
        reduced.remove("efficiency");
        for (var changed : List.of(
                new Input("other", "v2", SECOND, b.evidenceBasis(), base, verified, b.applicable()),
                new Input("paper", "v3", SECOND, b.evidenceBasis(), base, verified, b.applicable()),
                new Input("paper", "v2", FIRST, b.evidenceBasis(), base, verified, b.applicable()),
                new Input("paper", "v2", "manual", b.evidenceBasis(), base, verified, b.applicable()),
                new Input("paper", "v2", SECOND, "literature-B", base, verified, b.applicable()),
                new Input("paper", "v2", SECOND, b.evidenceBasis(), reduced, verified, reduced.keySet()),
                new Input("paper", "v2", SECOND, b.evidenceBasis(), reduced, verified, b.applicable()))) {
            invalid(first, scorer.evaluate(changed, first), RULING);
        }
    }

    @Test void rejectsStaleToolsAndIncompleteOrAlteredHistoryOnEitherSide() {
        invalid(stale(first), stale(second), RULING);
        for (var original : List.of(first, second)) {
            var rows = new ArrayList<>(original.scores());
            var composite = rows.removeLast();
            invalidCopy(original, rows);
            rows.add(rows.getFirst());
            invalidCopy(original, rows);
            rows.removeLast();
            rows.add(new Score(composite.source(), composite.key(), composite.label(),
                    composite.exact().add(new BigDecimal("0.01")), composite.display()));
            invalidCopy(original, rows);
            rows.set(rows.size() - 1, new Score(composite.source(), composite.key(), composite.label(),
                    composite.exact(), composite.display().add(BigDecimal.ONE)));
            invalidCopy(original, rows);
        }
    }

    @Test void aChangedRubricRequiresTwoFreshResultsAndItsOwnDimensionNames(@TempDir Path root) throws IOException {
        for (var name : scorer.snapshot().paths()) {
            Files.createDirectories(root.resolve(name).getParent());
            Files.copy(PUBLIC.resolve(name), root.resolve(name));
        }
        var policy = root.resolve("docs/research/RESEARCH_REVIEW_V2.json");
        Files.writeString(policy, Files.readString(policy).replace("成果深度", "证明深度"));
        var local = new ReviewScorer(root);
        assertThrows(IllegalArgumentException.class, () -> consistent(local, first, second, RULING));
        var prior = local.evaluate(first.input(), null);
        var latest = local.evaluate(second.input(), prior);
        assertThrows(IllegalArgumentException.class, () -> consistent(local, prior, latest, RULING));
        var renamed = new LinkedHashMap<String, Finding>();
        RULING.differences().forEach((field, finding) -> renamed.put(field.replace("成果深度", "证明深度"), finding));
        assertTrue(consistent(local, prior, latest, new ReviewAdjudication(FIRST, renamed)));
    }

    private static Result stale(Result saved) {
        return new Result(saved.input(), saved.rulesDigest(), saved.policyDigest(), "old-tool",
                saved.scores(), saved.missing(), saved.differences(), saved.sameScores());
    }

    private void invalidCopy(Result original, List<Score> rows) {
        var altered = new Result(original.input(), original.rulesDigest(), original.policyDigest(), original.toolDigest(),
                rows, original.missing(), original.differences(), original.sameScores());
        if (original == first) invalid(altered, second, RULING);
        else invalid(first, altered, RULING);
    }

    private void invalid(Result a, Result b, ReviewAdjudication ruling) {
        assertThrows(IllegalArgumentException.class, () -> consistent(scorer, a, b, ruling));
    }
}
