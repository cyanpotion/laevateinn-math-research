package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer.Score;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Read-only explanation for the live desk. It never supplies evidence to the next reviewer. */
public final class StudioReviewScores {
    private StudioReviewScores() { }

    public enum Match { NONE, RAW, ADJUDICATED }

    /** Only describes the score receipt. Outstanding comments and the recheck remain separate. */
    public static Match match(StepReport report) {
        StepReport.Receipt review = null, equal = null;
        for (var receipt : report.receipts()) {
            if (receipt.check() == Check.REVIEW) {
                if (review != null || !report.revision().equals(receipt.revision())) return Match.NONE;
                review = receipt;
            } else if (receipt.check() == Check.EQUAL_REVIEWS) {
                if (equal != null || !report.revision().equals(receipt.revision())) return Match.NONE;
                equal = receipt;
            }
        }
        if (review == null || equal == null || !equal.location().equals(review.location())
                || !review.location().equals("research/reviews/" + review.source() + ".json")) return Match.NONE;
        if ("ReviewScorer".equals(equal.source())) return Match.RAW;
        return StepReport.ADJUDICATION.equals(equal.source()) && ReviewStageArchive.automatic(review.source())
                ? Match.ADJUDICATED : Match.NONE;
    }

    public static String comparison(Notebook book, Path profile, ResearchRun run, int edition) {
        if (run.step() != 5 || edition < 1 || run.status() != ResearchRun.Status.PENDING
                && run.status() != ResearchRun.Status.READY) return "";
        ResearchRun.Event latest = null;
        for (var event : run.history().reversed()) {
            if (event.step() != 5 || latest == null && !event.gaps().equals(run.gaps())) return "";
            switch (event.action()) {
                case DISPATCH, EXTEND, PAUSE, STOP, RESUME -> { continue; }
                case REJECT, RECOVER, UNKNOWN -> {
                    if (latest == null) return "";
                    continue;
                }
                case RETRY -> {
                    // A search retry cannot make the old pair look like the latest result.
                    if (latest != null && ResearchRun.skippedSearch(event, latest.attempt())) continue;
                }
                default -> { return ""; }
            }
            var attempt = event.attempt();
            var report = event.report();
            if (attempt == null || attempt.step() != 5 || attempt.group() != event.group() || report == null
                    || !attempt.revision().equals(report.revision())
                    || report.receipts().stream().filter(r -> r.check() == Check.REVIEW).count() != 1) return "";
            var next = latest == null ? run.pending() : latest.attempt();
            if (next != null && (attempt.instructionCount() != next.instructionCount()
                    || !attempt.revision().equals(next.revision())
                    || !attempt.rulesVersion().equals(next.rulesVersion()))) return "";
            if (latest == null) {
                // A ruling settles the comparison without replacing the two original scorecards.
                if (report.receipts().stream().anyMatch(r -> r.check() == Check.EQUAL_REVIEWS)
                        && match(report) != Match.ADJUDICATED) return "";
                latest = event;
                continue;
            }
            return compareArchive(book, profile, run.id(), edition, event, latest);
        }
        return "";
    }

    private static String compareArchive(Notebook book, Path profile, String id, int edition,
                                         ResearchRun.Event prior, ResearchRun.Event latest) {
        try {
            var history = new ReviewHistory(profile, id).read();
            if (history.size() < 2 || !prior.attempt().revision().equals(Stage.revisionOf(book, id))
                    || !prior.attempt().rulesVersion().equals(
                            book.rules().scoringSnapshot(5, RuleLoader.Role.COORDINATOR).digest())) return "";
            var previous = history.get(history.size() - 2);
            var current = history.getLast();
            var basis = current.result().input().evidenceBasis();
            if (current.result().sameScores() || current.result().differences().isEmpty()
                    || basis == null || basis.isBlank() || !basis.equals(previous.result().input().evidenceBasis())) return "";
            var rules = book.rules().scoringSnapshot(5, RuleLoader.Role.INDEPENDENT);
            String revision = ReviewRevision.current(book, id, edition);
            if (!matches(book, id, edition, revision, rules, prior, previous)
                    || !matches(book, id, edition, revision, rules, latest, current)) return "";
            return differences(previous.result().scores(), current.result().scores());
        } catch (IOException | RuntimeException unavailable) {
            return "";
        }
    }

    private static boolean matches(Notebook book, String id, int edition, String revision, RuleLoader.Snapshot rules,
                                   ResearchRun.Event event, ReviewHistory.Entry entry) throws IOException {
        var result = entry.result();
        String reviewer = result.input().reviewId();
        var calls = event.attempt().calls();
        if (calls != null) {
            var receipt = event.instructionReceipt();
            var resumed = receipt == null ? null : receipt.resumedReview();
            var original = resumed == null ? calls.independent() : resumed;
            if (!reviewer.equals(ResearchRun.automaticReviewer(original.toString()))) return false;
        }
        var sheet = ReviewDesk.Sheet.read(entry.comments());
        return entry.edition() == edition && revision.equals(result.input().revision())
                && rules.digest().equals(result.rulesDigest())
                && result.policyDigest().equals(rules.hashes().get("docs/research/RESEARCH_REVIEW_V2.json"))
                && result.toolDigest().equals(rules.hashes().get("analysis/render_review_zh.py"))
                && result.missing().isEmpty() && ScoreForm.missingReasons(sheet.scores()) == 0
                && !sheet.unfinished() && reviewer.equals(sheet.id())
                && event.report().receipts().stream().anyMatch(r -> r.check() == Check.REVIEW
                && r.revision().equals(event.report().revision()) && r.source().equals(reviewer)
                && r.location().equals("research/reviews/" + reviewer + ".json"))
                && ReviewStageArchive.matches(book, id, entry);
    }

    // Only display fixed names and numeric changes. The stored differences can contain private rubric text.
    private static String differences(List<Score> previous, List<Score> current) {
        if (previous.size() != current.size()) return "";
        int raw = 0;
        var changed = new ArrayList<String>();
        for (int i = 0; i < current.size(); i++) {
            var before = previous.get(i);
            var after = current.get(i);
            if (!before.source().equals(after.source()) || !before.key().equals(after.key())
                    || before.exact() == null || after.exact() == null) return "";
            if (after.source().equals("composite")) continue;
            raw++;
            if (before.exact().compareTo(after.exact()) == 0) continue;
            String label = switch (after.source() + "." + after.key()) {
                case "foundation.correctness" -> "数学正确性";
                case "foundation.novelty" -> "研究新颖性";
                case "foundation.depth" -> "成果深度";
                case "foundation.proof_completeness" -> "证明完整度";
                case "foundation.lean_quality" -> "Lean质量";
                case "foundation.counterexamples" -> "反例与边界";
                case "foundation.literature" -> "文献调查";
                case "foundation.efficiency" -> "研究效率";
                case "foundation.reproducibility" -> "可复现性";
                case "foundation.direction" -> "方向价值";
                case "verified_contribution.novelty" -> "贡献新颖性";
                case "verified_contribution.depth" -> "贡献深度";
                default -> "";
            };
            if (label.isEmpty()) return "";
            changed.add(label + " " + before.exact().stripTrailingZeros() + "→" + after.exact().stripTrailingZeros());
        }
        if (changed.isEmpty()) return "";
        return "近两轮原分 " + raw + " 项中 " + changed.size() + " 项不同 · "
                + (changed.size() > 2 ? "如" : "") + String.join("、", changed.stream().limit(2).toList());
    }
}
