package com.xenoamess.cyan_potion.laevateinn.career;

import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Timeline;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.InstantSource;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** First finishes belong to a profile. Other achievements are projections of current evidence. */
public final class Career {
    private final ShelfLedger ledger;
    private final FailureReviews failureReviews;
    private final SubmissionLedger submissions;
    private final Path topics;

    /** A new profile has no awards. Reading a profile never creates example papers or events. */
    public Career(Path profile) {
        ledger = new ShelfLedger(profile);
        failureReviews = new FailureReviews(profile);
        submissions = new SubmissionLedger(profile);
        topics = profile.toAbsolutePath().normalize().resolve("topics");
    }

    /** The six evidence-backed achievements. */
    public enum Achievement {
        FIRST_PAPER("第一册"), GOLD_CARD("金色的念头"), LOCAL_PROOFS("逐项验毕"),
        ACCEPTED("来信了"), ZONE_ONE("一区之作"), HUNDRED_PAPERS("百篇成卷");

        private final String label;

        Achievement(String label) {
            this.label = label;
        }

        /** Name shown in the studio. */
        public String label() {
            return label;
        }
    }

    /** Edition zero represents a project without a manuscript. Date is first observation on this profile. */
    public record Completion(String paperId, String targetId, int edition, String observedOn, Set<Integer> skipped) {
        public Completion {
            skipped = Set.copyOf(skipped);
            LocalDate.parse(observedOn);
            if (paperId.isBlank() || targetId.isBlank() || edition < 0 || skipped.stream().anyMatch(i -> i < 1 || i > 7)) {
                throw new IllegalArgumentException("上架记录不完整");
            }
        }
    }

    /** Local statistics with stable source IDs, free of correspondence, paths and manuscript text. */
    public record Summary(List<Completion> completions, Set<String> reviewedTargets, String goldCardId,
                          Set<String> localProofs, Set<String> accepted, Set<String> published,
                          Set<String> zoneOne, Set<String> unreadable) {
        public Summary {
            completions = List.copyOf(completions);
            reviewedTargets = Set.copyOf(reviewedTargets);
            localProofs = Set.copyOf(localProofs);
            accepted = Set.copyOf(accepted);
            published = Set.copyOf(published);
            zoneOne = Set.copyOf(zoneOne);
            unreadable = Set.copyOf(unreadable);
        }

        /** Distinct first completions across all collections. */
        public int completed() {
            return completions.size();
        }

        /** Number of completed papers with one or more explicit skips. */
        public long skipped() {
            return completions.stream().filter(c -> !c.skipped().isEmpty()).count();
        }

        /** A completed target subsumes any earlier quarter point for its joint failure review. */
        public double affection() {
            var open = new HashSet<>(reviewedTargets);
            completions.forEach(c -> open.remove(c.targetId()));
            return completed() + 0.25 * open.size();
        }

        /** Highest reached threshold. Fractional credit is never rounded up. */
        public int milestone() {
            double points = affection();
            for (int threshold : List.of(50, 30, 10, 3)) {
                if (points >= threshold) return threshold;
            }
            return 0;
        }

        /** Corrections can remove an evidence-dependent achievement without changing first completions. */
        public Set<Achievement> achievements() {
            var result = EnumSet.noneOf(Achievement.class);
            if (completed() > 0) result.add(Achievement.FIRST_PAPER);
            if (!goldCardId.isEmpty()) result.add(Achievement.GOLD_CARD);
            if (!localProofs.isEmpty()) result.add(Achievement.LOCAL_PROOFS);
            if (!accepted.isEmpty()) result.add(Achievement.ACCEPTED);
            if (!zoneOne.isEmpty()) result.add(Achievement.ZONE_ONE);
            if (completed() >= 100) result.add(Achievement.HUNDRED_PAPERS);
            return Collections.unmodifiableSet(result);
        }
    }

    /** Recover recorded completions without accessing a paper collection. */
    public List<Completion> completions() throws IOException {
        return ledger.read();
    }

    /** Rescan the notebook and effective journal decisions for this profile. */
    public Summary refresh(Notebook notebook) throws IOException {
        return refresh(notebook, Evidence.empty());
    }

    /** Use the latest verified evidence. Rescanning, changing folders or restoring old versions never adds credit. */
    public Summary refresh(Notebook notebook, Evidence evidence) throws IOException {
        return snapshot(notebook, evidence, InstantSource.system()).summary();
    }

    /** The studio derives its redacted display from one read of the private journal archive. */
    public record Snapshot(Summary summary, List<Timeline> submitted, List<FailureReviews.Pending> pendingReviews) {
        public Snapshot(Summary summary, List<Timeline> submitted) {
            this(summary, submitted, List.of());
        }

        public Snapshot {
            submitted = List.copyOf(submitted);
            pendingReviews = List.copyOf(pendingReviews);
        }
    }

    /** Read local review confirmations along with the current career records. */
    public Snapshot snapshot(Notebook notebook, InstantSource journalClock) throws IOException {
        return snapshot(notebook, Evidence.empty(), journalClock);
    }

    /** Called only after the player has seen the comparison and confirmed the joint review. */
    public void confirmReview(Notebook notebook, FailureReviews.Pending selected) throws IOException {
        failureReviews.confirm(notebook, selected);
    }

    /** Return only the statement, its conditions and four counterexample fields for the local review. */
    public List<String> inspectRefutation(Notebook notebook, FailureReviews.Refutation selected) throws IOException {
        return failureReviews.inspect(notebook, selected);
    }

    /** Only actual submissions effective at this instant count towards awards or decision statistics. */
    public static List<Timeline> submittedAsOf(List<Timeline> journals, Instant now) {
        return SubmissionLedger.asOf(journals, now).stream().map(SubmissionLedger.Attempt::current)
                .filter(t -> t.events().stream().anyMatch(e -> e.type() == SubmissionLedger.Type.SUBMITTED))
                .toList();
    }

    /** Keep awards, pending evidence and acceptance rates on the same side of any correction or date boundary. */
    public Snapshot snapshot(Notebook notebook, Evidence evidence, InstantSource journalClock) throws IOException {
        var observed = new ArrayList<Completion>();
        var unreadable = new HashSet<String>();
        var proofs = new HashSet<String>();
        var currentRechecks = new HashMap<String, Evidence.Replay>();
        var reviews = new ArrayList<>(failureReviews.read());
        reviews.addAll(evidence.reviews());
        var reviewed = new HashSet<String>();
        reviews.forEach(entry -> reviewed.add(entry.targetId()));
        var pending = new ArrayList<FailureReviews.Pending>();
        var held = new HashMap<String, FailureReviews.Held>();
        var completed = new HashSet<String>();
        ledger.read().forEach(entry -> completed.add(entry.paperId()));
        // A collection can be shared. Only a paper linked to this player's original card earns credit.
        var links = new HashMap<String, String>();
        for (var card : notebook.topics().cards()) {
            if (card.started()) links.put(card.id(), card.paperId());
        }
        // Do not keep full research histories or publish completions until the shelf has been rechecked.
        record Observation(String id, Completion completion, FailureReviews.Held held, FailureReviews.Pending pending,
                           boolean proved, Evidence.Replay recheck, boolean unreadable) {}
        var batch = notebook.<Optional<Observation>>readShelf((entry, kind, progress, origin) -> {
            String id = entry.paper().id();
            if (progress.isEmpty() || origin.isEmpty()) return Optional.empty();
            String card = origin.get().id();
            if (!id.equals(links.get(card))) return Optional.empty();
            var run = progress.get();
            int edition = entry.paper().versions().size();
            var proof = Evidence.provedRevision(run);
            var recheck = evidence.rechecks().get(id);
            boolean firstFinish = !completed.contains(id) && finished(run);
            boolean failed = run.status() == ResearchRun.Status.FAILED && !completed.contains(id);
            boolean checkIdeas = !completed.contains(id) && edition > 0 && FailureReviews.canReview(run);
            boolean verify = edition > 0 && (proof.isPresent() || recheck != null);
            if (!firstFinish && !failed && !checkIdeas && !verify) return Optional.empty();
            // A damaged manuscript invalidates its proof, independently of the first completion.
            boolean proved = false;
            Evidence.Replay current = null;
            boolean unavailable = false;
            if (verify) {
                try {
                    String revision = LessonBook.revision(entry);
                    proved = proof.filter(revision::equals).isPresent();
                    if (recheck != null && revision.equals(recheck.revision())) current = recheck;
                } catch (IOException unreadablePaper) {
                    unavailable = true;
                }
            }
            String target = targetId(card, run);
            return Optional.of(new Observation(id,
                    firstFinish ? new Completion(id, target, edition, LocalDate.now().toString(), run.skipped()) : null,
                    checkIdeas && !reviewed.contains(target) ? new FailureReviews.Held(target, edition) : null,
                    failed ? FailureReviews.pending(run, card) : null, proved, current, unavailable));
        });
        unreadable.addAll(batch.unavailable());
        for (var item : batch.readable()) {
            if (item.isEmpty()) continue;
            var observation = item.get();
            String id = observation.id();
            if (observation.held() != null) held.put(id, observation.held());
            var candidate = observation.pending();
            if (candidate != null && !reviewed.contains(candidate.targetId())) pending.add(candidate);
            if (observation.completion() != null) observed.add(observation.completion());
            if (observation.proved()) proofs.add(id);
            if (observation.recheck() != null) currentRechecks.put(id, observation.recheck());
            if (observation.unreadable()) unreadable.add(id);
        }
        try {
            pending.addAll(failureReviews.refutations(notebook, held));
        } catch (IOException unavailable) {
            // A damaged conjecture book must not suppress completion, collision or publication evidence.
            unreadable.addAll(held.keySet());
        }
        var current = new Evidence(reviews, currentRechecks);
        var completions = ledger.merge(observed);
        var gold = firstGold(notebook.topics().batches());
        var submitted = submittedAsOf(submissions.timelines(), journalClock.instant());
        return new Snapshot(current.summary(completions, gold, proofs, unreadable, submitted), submitted, pending);
    }

    /** A derived goal starts a new failure-review ledger while preserving the original permanent paper ID. */
    public static String targetId(String originalCardId, ResearchRun run) {
        long generation = run.history().stream().filter(event -> event.action() == Action.DERIVE).count();
        return generation == 0 ? originalCardId : originalCardId + "-derivative-" + generation;
    }

    static boolean finished(ResearchRun run) {
        if (run.status() != ResearchRun.Status.SHELVED || run.step() != 7 || run.history().isEmpty()) return false;
        var last = run.history().getLast();
        if (last.step() != 7 || last.group() != run.group()) return false;
        if (last.action() == Action.SKIP) {
            if (run.used() != run.groupLimit()) return false;
            // A saved counter alone is insufficient. The last slot in this grant must have settled.
            for (var event : run.history().reversed()) {
                if (event.step() != 7 || event.group() != run.group()) return false;
                if (event.report() == null && event.action() != Action.INTERRUPT) continue;
                var attempt = event.attempt();
                return attempt != null && attempt.step() == 7 && attempt.group() == run.group()
                        && attempt.number() == run.used();
            }
            return false;
        }
        // A late pass may have waited for the player's explicit resume before shelving.
        for (var event : run.history().reversed()) {
            if (event.step() != 7 || event.group() != run.group()) return false;
            if (event.action() == Action.RESUME || event.action() == Action.STOP || event.action() == Action.PAUSE) {
                continue;
            }
            return event.action() == Action.PASS && event.report() != null && event.report().gaps(7).isEmpty();
        }
        return false;
    }

    private String firstGold(Collection<Batch> batches) throws IOException {
        for (var batch : batches) {
            if (batch.report().isBlank() || !batch.id().matches("[a-zA-Z0-9_-]+")) continue;
            var cards = batch.cards().stream().filter(c -> "A".equals(c.badge()) && batch.id().equals(c.batchId())
                    && !c.evidence().isBlank() && !c.reason().isBlank()).toList();
            if (cards.isEmpty()) continue;
            // Use the profile location, never a path supplied by a saved batch.
            Path report = topics.resolve(batch.id()).resolve("topic-review.md");
            if (!Files.isRegularFile(report, NOFOLLOW_LINKS) || !report.toRealPath().equals(report)) continue;
            // review_topics.py emits a decision and a scored source row for each candidate.
            // A title can recur in the batch. Join the two by candidate number before matching a card.
            var decisions = new HashMap<String, String[]>();
            var sources = new HashMap<String, String[]>();
            var ambiguous = new HashSet<String>();
            try (var reader = Files.newBufferedReader(report)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.startsWith("| T") || !line.endsWith(" |")) continue;
                    String[] cells = line.substring(2, line.length() - 2).split(" \\| ", -1);
                    if (!cells[0].matches("T[1-9][0-9]*")) continue;
                    if (cells.length != 7 && cells.length != 14) continue;
                    var rows = cells.length == 7 ? decisions : sources;
                    if (rows.putIfAbsent(cells[0], cells) != null) ambiguous.add(cells[0]);
                }
            } catch (IOException damagedReport) {
                continue;
            }
            for (var card : cards) {
                for (var decision : decisions.values()) {
                    if (!"A".equals(decision[3]) || ambiguous.contains(decision[0])) continue;
                    var source = sources.get(decision[0]);
                    if (source != null && decision[1].equals(cell(card.title()))
                            && decision[6].equals(cell(card.condition()))
                            && source[12].equals(cell(card.source()))
                            && source[13].equals(cell(card.evidence()))) return card.id();
                }
            }
        }
        return "";
    }

    private static String cell(String field) {
        return field.replace("|", "&#124;").replace("\r", "").replace("\n", "<br>");
    }
}
