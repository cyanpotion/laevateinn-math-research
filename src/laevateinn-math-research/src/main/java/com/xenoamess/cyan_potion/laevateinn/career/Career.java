package com.xenoamess.cyan_potion.laevateinn.career;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** First finishes belong to a profile. Other achievements are projections of current evidence. */
public final class Career {
    private final ShelfLedger ledger;
    private final SubmissionLedger submissions;
    private final Path topics;

    /** A new profile has no awards. Reading a profile never creates example papers or events. */
    public Career(Path profile) {
        ledger = new ShelfLedger(profile);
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
        var observed = new ArrayList<Completion>();
        var unreadable = new HashSet<String>();
        var proofs = new HashSet<String>();
        var completed = new HashSet<String>();
        ledger.read().forEach(entry -> completed.add(entry.paperId()));
        var seen = new HashSet<String>();
        for (Paper paper : notebook.store().list()) {
            String id = paper.id();
            if (!seen.add(id)) continue;
            try {
                var run = notebook.run(id).orElse(null);
                if (run == null) continue;
                if (Evidence.hasLocalProofs(run)) proofs.add(id);
                if (!completed.contains(id) && finished(run)) {
                    var origin = notebook.origin(id).orElseThrow(IOException::new);
                    observed.add(new Completion(id, targetId(origin.id(), run), paper.versions().size(),
                            LocalDate.now().toString(), run.skipped()));
                }
            } catch (IOException unreadablePaper) {
                unreadable.add(id);
            }
        }
        return evidence.summary(ledger.merge(observed), firstGold(notebook.topics().batches()), proofs, unreadable,
                submissions.timelines());
    }

    /** A derived goal starts a new failure-review ledger while preserving the original permanent paper ID. */
    public static String targetId(String originalCardId, ResearchRun run) {
        long generation = run.history().stream().filter(event -> event.action() == Action.DERIVE).count();
        return generation == 0 ? originalCardId : originalCardId + "-derivative-" + generation;
    }

    static boolean finished(ResearchRun run) {
        if (run.status() != ResearchRun.Status.SHELVED || run.step() != 7 || run.history().isEmpty()) return false;
        var last = run.history().getLast();
        if (last.step() != 7) return false;
        if (last.action() == Action.SKIP) return run.used() == run.limit();
        // A late pass may have waited for the player's explicit resume before shelving.
        for (var event : run.history().reversed()) {
            if (event.step() != 7) return false;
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
            var titles = new HashSet<String>();
            try (var reader = Files.newBufferedReader(report)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.startsWith("| T")) continue;
                    String[] columns = line.split(" \\| ", 5);
                    if (columns.length == 5 && "A".equals(columns[3])) titles.add(columns[1]);
                }
            } catch (IOException damagedReport) {
                continue;
            }
            for (var card : cards) {
                String title = card.title().replace("|", "&#124;").replace("\r", "").replace("\n", "<br>");
                if (titles.contains(title)) return card.id();
            }
        }
        return "";
    }
}
