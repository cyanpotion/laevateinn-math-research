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
import java.util.EnumMap;
import java.util.Map;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** First finishes and first unlocks belong to the player. Corrections change only current statistics. */
public final class Career {
    private final ShelfLedger ledger;
    private final AchievementLedger awards;
    private final FailureReviews failureReviews;
    private final SubmissionLedger submissions;
    private final Path topics;

    /** A new profile has no awards. Reading a profile never creates example papers or events. */
    public Career(Path profile) {
        ledger = new ShelfLedger(profile);
        awards = new AchievementLedger(profile);
        failureReviews = new FailureReviews(profile);
        submissions = new SubmissionLedger(profile);
        topics = profile.toAbsolutePath().normalize().resolve("topics");
    }

    /** Stable IDs are stored in the player's profile. Journal declarations never grant a badge. */
    public enum Achievement {
        MANUAL_TOPIC("我的问题", "手动指定一个论文方向"),
        FIRST_DRAW("初见灵感", "抽卡收录首个选题"),
        GOLD_CARD("金色的念头", "抽到经本机审核的 A 级卡"),
        FIRST_PROJECT("落笔之前", "从思维池开题一次"),
        FIRST_DRAFT("白纸有字", "为自己的论文保存首稿"),
        THIRD_EDITION("三易其稿", "同一篇论文保存到第 3 版"),

        OPENING("有据可循", "通过第 1 步开题与初稿检查"),
        JOURNAL_PLAN("投往何处", "通过第 2 步选刊检查"),
        REVISION("精雕细琢", "通过第 3 步稿件修订检查"),
        LOCAL_PROOFS("逐项验毕", "全篇通过 Lean 与本机核验"),
        PEER_REVIEW("同行评阅", "通过第 5 步独立审稿"),
        CITATIONS("引文有据", "通过第 6 步引用核验"),

        STEERING("我有个想法", "让莱雯婷在研究中接收插话"),
        LESSON("留给下一篇", "通过第 7 步经验归档"),
        FIRST_PAPER("第一册", "首次上架一篇自己的论文"),
        NO_SKIPS("一步不落", "同篇七步全通过并上架"),
        TEN_PAPERS("十篇成集", "累计上架 10 篇论文"),
        HUNDRED_PAPERS("百篇成卷", "累计上架 100 篇论文");

        private final String label;
        private final String condition;

        Achievement(String label, String condition) {
            this.label = label;
            this.condition = condition;
        }

        public String label() { return label; }
        public String condition() { return condition; }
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
                          Set<String> zoneOne, Set<String> unreadable, Map<Achievement, Instant> unlockedAt,
                          Set<Achievement> backfilled) {
        public Summary(List<Completion> completions, Set<String> reviewedTargets, String goldCardId,
                       Set<String> localProofs, Set<String> accepted, Set<String> published,
                       Set<String> zoneOne, Set<String> unreadable) {
            this(completions, reviewedTargets, goldCardId, localProofs, accepted, published,
                    zoneOne, unreadable, Map.of(), Set.of());
        }

        public Summary {
            unlockedAt = Map.copyOf(unlockedAt);
            backfilled = Set.copyOf(backfilled);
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

        /** Only persisted first unlocks count. Live statistics can change independently. */
        public Set<Achievement> achievements() {
            return unlockedAt.keySet();
        }

        Summary withAwards(Map<String, AchievementLedger.Unlock> saved) {
            var times = new EnumMap<Achievement, Instant>(Achievement.class);
            var historical = EnumSet.noneOf(Achievement.class);
            for (var award : Achievement.values()) {
                var unlock = saved.get(award.name());
                if (unlock == null) continue;
                times.put(award, unlock.unlockedAt());
                if (unlock.backfilled()) historical.add(award);
            }
            return new Summary(completions, reviewedTargets, goldCardId, localProofs, accepted, published,
                    zoneOne, unreadable, times, historical);
        }
    }

    /** Observe only successful saves from the active game. Old files are handled separately by snapshot. */
    public void observe(Notebook notebook) {
        notebook.topics().onSaved(
                () -> record(_ -> Set.of(Achievement.MANUAL_TOPIC)),
                batch -> record(_ -> {
                    var earned = EnumSet.noneOf(Achievement.class);
                    drawMilestones(earned, List.of(batch));
                    return earned;
                }));
        notebook.onResearchSaved(id -> record(now -> {
            var linked = new HashSet<String>();
            for (var card : notebook.topics().cards())
                if (id.equals(card.paperId())) linked.add(card.id());
            if (linked.isEmpty()) return Set.of();
            record Result(Set<Achievement> earned, Completion finish) {}
            var result = notebook.readPaper(id, (entry, kind, progress, origin) -> {
                if (progress.isEmpty() || origin.isEmpty() || !linked.contains(origin.get().id()))
                    return new Result(Set.of(), null);
                var run = progress.get();
                var earned = EnumSet.noneOf(Achievement.class);
                int edition = entry.paper().versions().size();
                researchMilestones(earned, run, edition);
                var proof = Evidence.provedRevision(run);
                if (edition > 0 && proof.isPresent()) {
                    try {
                        if (proof.get().equals(LessonBook.revision(entry))) earned.add(Achievement.LOCAL_PROOFS);
                    } catch (IOException unavailable) {
                        // Other milestones need no evidence from this edition's source.
                    }
                }
                if (!earned.contains(Achievement.LOCAL_PROOFS)) earned.remove(Achievement.NO_SKIPS);
                var finish = finished(run) ? new Completion(id, targetId(origin.get().id(), run), edition,
                        now.atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString(), run.skipped()) : null;
                return new Result(earned, finish);
            });
            if (result.finish() != null) shelfMilestones(result.earned(), ledger.merge(List.of(result.finish())).size());
            return result.earned();
        }));
    }

    @FunctionalInterface
    private interface SavedMilestones {
        Set<Achievement> read(Instant now) throws IOException;
    }

    private void record(SavedMilestones change) {
        var now = Instant.now();
        try {
            var earned = change.read(now);
            if (!earned.isEmpty()) unlock(earned, now, false);
        } catch (IOException unavailable) {
            // The save is already committed. A later refresh can recover it as a backfill.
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

    /** Only actual submissions effective at this instant count towards decision statistics. */
    public static List<Timeline> submittedAsOf(List<Timeline> journals, Instant now) {
        return SubmissionLedger.asOf(journals, now).stream().map(SubmissionLedger.Attempt::current)
                .filter(t -> t.events().stream().anyMatch(e -> e.type() == SubmissionLedger.Type.SUBMITTED))
                .toList();
    }

    /** Recover missing local milestones on loading a profile. Already earned achievements keep their timestamp. */
    public Snapshot snapshot(Notebook notebook, Evidence evidence, InstantSource journalClock) throws IOException {
        return snapshot(notebook, evidence, journalClock, true);
    }

    public Snapshot snapshot(Notebook notebook, Evidence evidence, InstantSource journalClock, boolean backfill)
            throws IOException {
        var earned = EnumSet.noneOf(Achievement.class);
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
        var inventory = notebook.topics().inventory();
        for (var card : inventory.cards()) {
            if (card.manual()) earned.add(Achievement.MANUAL_TOPIC);
            if (card.started()) links.put(card.id(), card.paperId());
        }
        // Do not keep full research histories or publish completions until the shelf has been rechecked.
        record Observation(String id, Completion completion, FailureReviews.Held held, FailureReviews.Pending pending,
                           boolean proved, Evidence.Replay recheck, boolean unreadable, Set<Achievement> earned) {}
        var completeJourneys = new HashSet<String>();
        var batch = notebook.<Optional<Observation>>readShelf((entry, kind, progress, origin) -> {
            String id = entry.paper().id();
            if (progress.isEmpty() || origin.isEmpty()) return Optional.empty();
            String card = origin.get().id();
            if (!id.equals(links.get(card))) return Optional.empty();
            var run = progress.get();
            int edition = entry.paper().versions().size();
            var milestones = EnumSet.noneOf(Achievement.class);
            researchMilestones(milestones, run, edition);
            var proof = Evidence.provedRevision(run);
            var recheck = evidence.rechecks().get(id);
            boolean firstFinish = !completed.contains(id) && finished(run);
            boolean failed = run.status() == ResearchRun.Status.FAILED && !completed.contains(id);
            boolean checkIdeas = !completed.contains(id) && edition > 0 && FailureReviews.canReview(run);
            boolean verify = edition > 0 && (proof.isPresent() || recheck != null);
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
                    failed ? FailureReviews.pending(run, card) : null, proved, current, unavailable, milestones));
        });
        unreadable.addAll(batch.unavailable());
        for (var item : batch.readable()) {
            if (item.isEmpty()) continue;
            var observation = item.get();
            String id = observation.id();
            if (observation.earned().remove(Achievement.NO_SKIPS)) completeJourneys.add(id);
            earned.addAll(observation.earned());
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
        var gold = drawMilestones(earned, inventory.batches());
        var journals = submissions.timelines();
        var now = journalClock.instant();
        var submitted = submittedAsOf(journals, now);
        var summary = current.summary(completions, gold, proofs, unreadable, submitted);
        if (!summary.localProofs().isEmpty()) earned.add(Achievement.LOCAL_PROOFS);
        if (completeJourneys.stream().anyMatch(summary.localProofs()::contains)) earned.add(Achievement.NO_SKIPS);
        shelfMilestones(earned, completions.size());
        return new Snapshot(summary.withAwards(unlock(earned, now, backfill)), submitted, pending);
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

    private Map<String, AchievementLedger.Unlock> unlock(Set<Achievement> earned, Instant time, boolean backfill)
            throws IOException {
        var ids = new HashSet<String>();
        for (var award : earned) ids.add(award.name());
        return awards.unlock(ids, time, backfill);
    }

    static void shelfMilestones(Set<Achievement> earned, int count) {
        if (count >= 1) earned.add(Achievement.FIRST_PAPER);
        if (count >= 10) earned.add(Achievement.TEN_PAPERS);
        if (count >= 100) earned.add(Achievement.HUNDRED_PAPERS);
    }

    private static void researchMilestones(Set<Achievement> earned, ResearchRun run, int edition) {
        earned.add(Achievement.FIRST_PROJECT);
        if (edition > 0) earned.add(Achievement.FIRST_DRAFT);
        if (edition >= 3) earned.add(Achievement.THIRD_EDITION);
        var passed = new HashSet<Integer>();
        for (var event : run.history()) {
            if (event.action() == Action.DERIVE) passed.clear();
            var attempt = event.attempt();
            if (attempt == null || attempt.step() != event.step() || attempt.group() != event.group()) continue;
            var receipt = event.instructionReceipt();
            if (receipt != null && receipt.answered()
                    && (attempt.calls() == null || receipt.coordinator().equals(attempt.calls().coordinator()))
                    && (attempt.instructionCount() > 0 || !receipt.sameTurn().isEmpty())
                    && event.action() != Action.QUARANTINE) earned.add(Achievement.STEERING);
            if (event.action() != Action.PASS || event.report() == null || !event.report().gaps(event.step()).isEmpty())
                continue;
            passed.add(event.step());
            switch (event.step()) {
                case 1 -> earned.add(Achievement.OPENING);
                case 2 -> earned.add(Achievement.JOURNAL_PLAN);
                case 3 -> earned.add(Achievement.REVISION);
                // Step four requires the independent local proof check against the saved revision.
                case 5 -> earned.add(Achievement.PEER_REVIEW);
                case 6 -> earned.add(Achievement.CITATIONS);
            }
        }
        // A stale citation audit leaves the rejected lesson PASS in history. Award only
        // after the notebook accepts the final pass, including one held for resume.
        if (!finished(run) || run.history().getLast().action() == Action.SKIP || !passed.contains(7)) return;
        earned.add(Achievement.LESSON);
        if (run.skipped().isEmpty() && passed.containsAll(List.of(1, 2, 3, 4, 5, 6))
                && Evidence.provedRevision(run).isPresent()) earned.add(Achievement.NO_SKIPS);
    }

    private String drawMilestones(Set<Achievement> earned, Collection<Batch> batches) throws IOException {
        if (batches.stream().anyMatch(b -> b.cards().stream().anyMatch(card ->
                !card.manual() && b.id().equals(card.batchId()) && !card.pendingReview() && !"F".equals(card.badge()))))
            earned.add(Achievement.FIRST_DRAW);
        String gold = firstGold(batches);
        if (!gold.isEmpty()) earned.add(Achievement.GOLD_CARD);
        return gold;
    }

    private String firstGold(Collection<Batch> batches) throws IOException {
        for (var batch : batches) {
            if (batch.report().isBlank() || !batch.id().matches("[a-zA-Z0-9_-]+")) continue;
            var cards = batch.cards().stream().filter(c -> !c.manual() && "A".equals(c.badge()) && batch.id().equals(c.batchId())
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
