package com.xenoamess.cyan_potion.laevateinn.career;

import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Timeline;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Current evidence supplied by local verifiers. Omit withdrawn or superseded records.
 * These inputs are independent of model replies, preprint receipts and predicted acceptance rates.
 */
public record Evidence(List<FailureReview> reviews, Map<String, Replay> rechecks) {
    public Evidence {
        reviews = List.copyOf(reviews);
        rechecks = Map.copyOf(rechecks);
    }

    /** No implied external evidence. */
    public static Evidence empty() {
        return new Evidence(List.of(), Map.of());
    }

    /** A joint retrospective on a failed target with mathematical evidence and a distinct review record. */
    public record FailureReview(String targetId, String studyEvidenceId, String reviewId) {}

    /** A fresh check of the selected revision supersedes the earlier workflow receipt, even on failure. */
    public record Replay(String revision, Formalization.Result result) {
        private boolean passes() {
            return result != null && result.passed() && result.known().equals(result.lean())
                    && result.known().equals(result.comparator())
                    && paired(revision, result.receipts());
        }
    }

    Career.Summary summary(List<Career.Completion> completions, String gold, Set<String> receipts,
                           Set<String> unreadable, List<Timeline> journals) {
        Set<String> verified = new HashSet<>(receipts);
        rechecks.forEach((id, replay) -> {
            if (!id.isBlank() && replay.passes()) verified.add(id);
            else verified.remove(id);
        });
        var targets = new HashSet<String>();
        for (var review : reviews) {
            if (present(review.targetId, review.studyEvidenceId, review.reviewId)
                    && !review.studyEvidenceId.equals(review.reviewId)) {
                targets.add(review.targetId);
            }
        }
        var accepted = new HashSet<String>();
        var published = new HashSet<String>();
        var first = new HashSet<String>();
        Instant now = Instant.now();
        var futurePapers = new HashSet<String>();
        for (Timeline timeline : journals) {
            String id = timeline.registration().paperId();
            if (futurePapers.contains(id)) continue;
            for (var event : timeline.events()) {
                // The ledger orders effective events across transfers, even when later dates are unknown.
                if (event.at() != null && event.at().toInstant().isAfter(now)) {
                    futurePapers.add(id);
                    break;
                }
                if (!event.confirmed()) continue;
                if (event.type() == Type.ACCEPTED) accepted.add(id);
                if (event.type() != Type.PUBLISHED) continue;
                published.add(id);
                var rank = event.article() == null ? null : event.article().ranking();
                if (rank != null && rank.quartile() == 1 && rank.source().confirmedByPlayer()
                        && event.at() != null && rank.year() == event.at().getYear()) {
                    first.add(id);
                }
            }
        }
        return new Career.Summary(completions, targets, gold, verified, accepted, published, first, unreadable);
    }

    private static boolean present(String... fields) {
        for (String field : fields) {
            if (field == null || field.isBlank()) return false;
        }
        return true;
    }

    static boolean hasLocalProofs(ResearchRun run) {
        return provedRevision(run).isPresent();
    }

    static Optional<String> provedRevision(ResearchRun run) {
        String current = null;
        for (var event : run.history().reversed()) {
            if (event.action() == ResearchRun.Action.DERIVE) break;
            if (event.step() != 4) {
                // A later review or citation repair can change the manuscript after step four.
                // The settled report identifies the output revision, the reservation only its input.
                if (current == null) {
                    if (event.action() == ResearchRun.Action.QUARANTINE) return Optional.empty();
                    if (event.report() != null) current = event.report().revision();
                    else if (event.attempt() != null) current = event.attempt().revision();
                }
                continue;
            }
            // Only a hold can legitimately stand between the final pass and advancement.
            // A new instruction invalidates a late pass while the player is paused.
            if (event.action() == ResearchRun.Action.RESUME || event.action() == ResearchRun.Action.STOP
                    || event.action() == ResearchRun.Action.PAUSE) continue;
            var report = event.report();
            return event.action() == ResearchRun.Action.PASS && report != null
                    && (current == null || current.equals(report.revision()))
                    && report.gaps(4).isEmpty() && paired(report.revision(), report.receipts())
                    ? Optional.of(report.revision()) : Optional.empty();
        }
        return Optional.empty();
    }

    // Formalization.verify issues the second digest only for a nonempty, complete local intersection.
    private static boolean paired(String revision, List<StepReport.Receipt> receipts) {
        StepReport.Receipt inventory = null;
        StepReport.Receipt replay = null;
        for (var receipt : receipts) {
            if (receipt.check() == StepReport.Check.INVENTORY) {
                if (inventory != null) return false;
                inventory = receipt;
            } else if (receipt.check() == StepReport.Check.LOCAL_PROOFS) {
                if (replay != null) return false;
                replay = receipt;
            }
        }
        return inventory != null && replay != null && inventory.revision().equals(revision)
                && replay.revision().equals(revision) && inventory.source().equals(replay.source())
                && !inventory.location().equals(replay.location()) && inventory.location().matches("sha256:[0-9a-f]{64}")
                && replay.location().matches("sha256:[0-9a-f]{64}");
    }
}
