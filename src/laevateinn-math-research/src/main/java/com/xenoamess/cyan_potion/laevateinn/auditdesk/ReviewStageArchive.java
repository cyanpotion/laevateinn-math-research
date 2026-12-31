package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewHistory.Entry;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Link a desk entry to the paper's own committed scoring sheet. Manual entry alone is never a receipt. */
public final class ReviewStageArchive {
    private static final JsonMapper JSON = new JsonMapper();

    private ReviewStageArchive() {}

    /** The caller must also match the preceding independent request in the workflow journal. */
    public record Round(String location, String previousId, boolean complete, boolean paired, boolean clear,
                        boolean manualPending, int consecutiveBasis) {}

    /** An unresolved automatic comment and the edition on which it was made. */
    public record Issue(int edition, String text) {}

    /** Only outstanding issues from automatic reviews with an identical Git copy. */
    public static Map<String, Issue> outstanding(Notebook notebook, String id, Path profile) throws IOException {
        var history = new ReviewHistory(profile, id).read();
        var result = new LinkedHashMap<String, Issue>();
        var checked = new LinkedHashMap<Integer, List<String>>();
        for (var number : issues(history).pending()) {
            int dot = number.indexOf('.');
            int round = Integer.parseInt(number.substring(0, dot));
            if (!checked.containsKey(round)) {
                var entry = history.get(round - 1);
                var comments = ReviewDesk.Sheet.read(entry.comments()).comments();
                checked.put(round, matches(notebook, id, entry) ? comments.lines().map(String::strip)
                        .filter(s -> s.startsWith("意见=") && !s.substring(3).isBlank())
                        .map(s -> s.substring(3).strip()).toList() : List.of());
            }
            var items = checked.get(round);
            int index = Integer.parseInt(number.substring(dot + 1)) - 1;
            if (index < items.size()) result.put(number, new Issue(history.get(round - 1).edition(), items.get(index)));
        }
        return result;
    }

    /** Called only for the two validated automatic submissions. Manual desk entry rejects this header. */
    public static String withDecision(String form, String reviewer, String coordinator, boolean complete,
                                      String independentDigest, String coordinatorDigest) {
        return new ReviewDecision(reviewer, coordinator, complete, independentDigest, coordinatorDigest).attach(form);
    }

    /** Cross-check the final workflow receipt against the latest desk entry and its committed copy. */
    public static boolean matchesDecision(Notebook notebook, String id, Path profile, String reviewer,
                                          String coordinator, String independentDigest, String coordinatorDigest)
            throws IOException {
        var archive = new ReviewHistory(profile, id);
        var snapshot = archive.snapshot();
        if (snapshot.entries().isEmpty() || !automatic(reviewer)) return false;
        var last = snapshot.entries().getLast();
        if (!reviewer.equals(last.result().input().reviewId())) return false;
        var sheet = ReviewDesk.Sheet.read(last.comments());
        if (!reviewer.equals(sheet.id()) || sheet.unfinished()) return false;
        var decision = sheet.decision();
        if (decision == null) {
            // Legacy receipts have no reply hashes. Never pair a new receipt with a legacy sheet or vice versa.
            if (!"".equals(independentDigest) || !"".equals(coordinatorDigest)) return false;
        } else if (!decision.coordinator().equals(coordinator)
                || !decision.independentDigest().equals(independentDigest)
                || !decision.coordinatorDigest().equals(coordinatorDigest)) return false;
        return matches(notebook, id, last) && archive.snapshot().digest().equals(snapshot.digest());
    }

    /** Use the same template binding, issue tracking and built-in scorer as the desktop. */
    public static Round save(Notebook notebook, String id, int edition, Path home, Path profile,
                             String reviewId, String form) throws IOException {
        require(automatic(reviewId) && reviewId.equals(ReviewDesk.Sheet.read(form).id()));
        ReviewDesk.save(notebook, id, edition, home, profile, form, true);
        var archive = new ReviewHistory(profile, id);
        var snapshot = archive.snapshot();
        var history = snapshot.entries();
        var current = history.getLast();
        var result = current.result();
        require(current.edition() == edition && current.comments().equals(form)
                && reviewId.equals(result.input().reviewId()));
        var scorer = new ReviewScorer(home, profile);
        require(scorer.isCurrent(result, id, ReviewRevision.current(notebook, id, edition)));
        String location = path(reviewId);
        notebook.store().saveEvidence(id, location, Optional.empty(), bytes(current));
        require(matches(notebook, id, current) && archive.snapshot().digest().equals(snapshot.digest()));
        return status(notebook, id, history, scorer);
    }

    /** Recheck a single saved sheet if the subsequent revision failed. This never writes another review. */
    public static boolean stillSaved(Notebook notebook, String id, int edition, Path home, Path profile,
                                     String reviewId, String form) throws IOException {
        var archive = new ReviewHistory(profile, id);
        var snapshot = archive.snapshot();
        if (snapshot.entries().isEmpty()) return false;
        var current = snapshot.entries().getLast();
        return current.edition() == edition && current.comments().equals(form)
                && current.result().input().reviewId().equals(reviewId)
                && new ReviewScorer(home, profile).isCurrent(current.result(), id, ReviewRevision.current(notebook, id, edition))
                && matches(notebook, id, current) && archive.snapshot().digest().equals(snapshot.digest());
    }

    /** Re-read both desk and Git records when another stage wants to reuse a completed audit. */
    public static boolean current(Notebook notebook, String id, int edition, Path home, Path profile,
                                  String reviewId, String previousId, String externalId, String receiptId) throws IOException {
        var history = new ReviewHistory(profile, id).read();
        if (history.size() < 2) return false;
        var last = history.getLast();
        // Check both forms, even if their calculated scores happen to be identical.
        for (var entry : history.subList(history.size() - 2, history.size())) {
            String recorded = entry.result().input().evidenceBasis();
            if (externalId != null) {
                if (!externalId.equals(recorded) || !entry.comments().lines()
                        .anyMatch(("# 本版核对码 " + receiptId)::equals)) return false;
            } else if (recorded != null && recorded.startsWith("EXT1-")) return false;
        }
        if (last.edition() != edition || !last.result().input().reviewId().equals(reviewId)
                || !matches(notebook, id, last)
                || !new ReviewScorer(home, profile).isCurrent(
                        last.result(), id, ReviewRevision.current(notebook, id, edition))) return false;
        var round = status(notebook, id, history, new ReviewScorer(home, profile));
        return round.complete() && round.clear() && round.paired() && round.previousId().equals(previousId);
    }

    private static Round status(Notebook notebook, String id, List<Entry> history, ReviewScorer scorer) throws IOException {
        var current = history.getLast();
        var result = current.result();
        var sheet = ReviewDesk.Sheet.read(current.comments());
        boolean complete = result.missing().isEmpty() && ScoreForm.missingReasons(sheet.scores()) == 0
                && !sheet.unfinished();
        String before = "";
        boolean paired = false;
        var ruling = ReviewAdjudication.read(sheet.comments());
        if (complete && (result.sameScores() || ruling != null) && history.size() > 1) {
            var prior = history.get(history.size() - 2);
            var old = ReviewDesk.Sheet.read(prior.comments());
            before = prior.result().input().reviewId();
            paired = prior.edition() == current.edition() && prior.result().input().revision().equals(result.input().revision())
                    && ScoreForm.missingReasons(old.scores()) == 0 && !old.unfinished()
                    && ReviewDesk.freshReview(prior, current.edition(), old, sheet) && matches(notebook, id, prior);
            if (paired && ruling != null) {
                try {
                    ruling.verifyExcerpt(notebook.draft(id, current.edition()).orElseThrow(IOException::new).body());
                    ReviewPairScorer.verify(scorer, prior.result(), result, ruling);
                    paired = old.decision() != null && sheet.decision() != null;
                } catch (IllegalArgumentException invalid) {
                    paired = false;
                }
            }
        }
        var issues = issues(history);
        boolean manualPending = issues.pending().stream().anyMatch(number -> {
            int index = Integer.parseInt(number.substring(0, number.indexOf('.'))) - 1;
            return !automatic(history.get(index).result().input().reviewId());
        });
        return new Round(path(result.input().reviewId()), before, complete, paired,
                issues.clear() && issues.improvementsExhausted(), manualPending, consecutiveBasis(history));
    }

    // A step-six reservation only pins the citation policy. A different scoring
    // policy or source set can give the same missing row a different meaning.
    private static int consecutiveBasis(List<Entry> history) {
        var latest = history.getLast().result();
        var basis = latest.input().evidenceBasis();
        if (basis == null || basis.isBlank()) return 1;
        int count = 0;
        for (var entry : history.reversed()) {
            var prior = entry.result();
            if (!automatic(prior.input().reviewId()) || entry.edition() != history.getLast().edition()
                    || !latest.input().revision().equals(prior.input().revision())
                    || !basis.equals(prior.input().evidenceBasis())
                    || !latest.rulesDigest().equals(prior.rulesDigest())) break;
            count++;
        }
        return count;
    }

    private static ReviewIssues.Status issues(List<Entry> history) {
        return ReviewIssues.evaluate(history.stream().map(e -> ReviewDesk.Sheet.read(e.comments()).comments()).toList());
    }

    static boolean automatic(String id) {
        return id != null && id.matches("auto-[0-9a-f-]{36}");
    }

    private static String path(String reviewId) {
        return "research/reviews/" + reviewId + ".json";
    }

    static boolean matches(Notebook notebook, String id, Entry entry) throws IOException {
        String reviewId = entry.result().input().reviewId();
        if (!automatic(reviewId)) return false;
        var bytes = bytes(entry);
        var copy = notebook.store().readCommittedEvidence(id, path(reviewId), bytes.length);
        return copy.isPresent() && Arrays.equals(copy.get(), bytes);
    }

    // No profile-dependent binding, comments from the template or set iteration order in the Git copy.
    private record Sheet(int edition, String paperId, String revision, String reviewer, String rules,
                         String policy, String tool, String scores, List<ReviewScorer.Score> computed, String issues) {}

    private static byte[] bytes(Entry entry) throws IOException {
        var result = entry.result();
        var input = result.input();
        var sheet = ReviewDesk.Sheet.read(entry.comments());
        return JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(new Sheet(entry.edition(), input.paperId(),
                input.revision(), input.reviewId(), result.rulesDigest(), result.policyDigest(), result.toolDigest(),
                sheet.scores(), result.scores(), sheet.comments()));
    }

    private static void require(boolean value) throws IOException {
        if (!value) throw new IOException("审稿归档、同版评分或规范无法复核，请检查本篇记录。");
    }
}
