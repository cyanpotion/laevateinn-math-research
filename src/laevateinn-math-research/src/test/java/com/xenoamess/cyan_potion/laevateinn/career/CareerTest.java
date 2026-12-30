package com.xenoamess.cyan_potion.laevateinn.career;

import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.career.Career.Achievement.*;
import static com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;
import static org.junit.jupiter.api.Assertions.*;

class CareerTest {
    private static final String PROVED = "本版全文所有数学结论均已完成形式化证明。";
    @TempDir Path root;

    @Test
    void firstPaperWaitsForShelvingAndKeepsFirstSkipsAcrossFolders() throws Exception {
        var profile = root.resolve("profile");
        var notebook = new Notebook(root, profile);
        var career = new Career(profile);
        assertTrue(career.refresh(notebook).achievements().isEmpty());
        var card = notebook.topics().add("A", "Question?");
        String id = notebook.start(card.id(), "stable", 10).id();
        notebook.saveDraft(id, "Test", "Draft");
        notebook.importPdf(Files.write(root.resolve("reading.pdf"), PaperPdf.draft("Old", "Imported material")));
        var stopped = notebook.run(id).orElseThrow().stop();
        notebook.saveRun(id, stopped);
        var before = career.refresh(notebook);
        assertEquals(0, before.completed());
        assertEquals(Set.of(MANUAL_TOPIC, FIRST_PROJECT, FIRST_DRAFT), before.achievements());
        var reviews = new Evidence(List.of(
                new Evidence.FailureReview(card.id(), "counterexample", "postmortem"),
                new Evidence.FailureReview(card.id(), "same goal", "second review")), Map.of());
        assertEquals(0.25, career.refresh(notebook, reviews).affection());

        var run = stopped.resume();
        for (int step = 1; step <= 7; step++) {
            for (int attempt = 0; attempt < run.limit(); attempt++) {
                run = run.dispatch("v1", "rules");
                run = run.finish(run.pending().id(), StepReport.unverified("v1", "Open"));
            }
            run = LegacySkip.skip(run);
        }
        notebook.saveRun(id, run);
        Path duplicate = Files.createDirectory(notebook.collection().resolve("duplicate"));
        Files.copy(notebook.store().open(id).directory().resolve("paper.json"), duplicate.resolve("paper.json"));
        var ambiguous = career.refresh(notebook, reviews);
        assertEquals(Set.of(id), ambiguous.unreadable());
        assertTrue(ambiguous.completions().isEmpty());
        assertTrue(career.completions().isEmpty());
        Files.move(duplicate, root.resolve("other copy"));
        var summary = career.refresh(notebook, reviews);
        assertEquals(1.0, summary.affection());
        assertEquals(1, summary.completed());
        assertEquals(1, summary.skipped());
        assertEquals(Set.of(MANUAL_TOPIC, FIRST_PROJECT, FIRST_DRAFT, FIRST_PAPER), summary.achievements());
        var entry = summary.completions().getFirst();
        assertEquals(id, entry.paperId());
        assertEquals(1, entry.edition());
        assertEquals(Set.of(1, 2, 3, 4, 5, 6, 7), entry.skipped());
        assertEquals(summary, new Career(profile).refresh(notebook, reviews));
        var switched = new Notebook(root, profile, root.resolve("other shelf"));
        var switchedSummary = new Career(profile).refresh(switched);
        assertEquals(1.0, switchedSummary.affection());
        assertEquals(summary.unlockedAt(), switchedSummary.unlockedAt());
        var other = root.resolve("other player");
        var sharedShelf = new Notebook(root, other);
        assertTrue(Career.finished(sharedShelf.run(id).orElseThrow()));
        var newPlayer = new Career(other).refresh(sharedShelf);
        assertEquals(0.0, newPlayer.affection());
        assertTrue(newPlayer.achievements().isEmpty());
        assertTrue(newPlayer.completions().isEmpty());
        assertTrue(new Career(other).completions().isEmpty());
    }

    @Test
    void aManualRevisionAfterReplayRequiresNewProofsEvenWithoutAnotherDispatch() throws Exception {
        var profile = root.resolve("profile");
        var notebook = new Notebook(root, profile);
        String id = notebook.start(notebook.topics().add("Identity", "What is a + 0?").id(), "stable").id();
        notebook.saveDraft(id, 0, "Identity", "For every natural a, a + 0 = a.");
        String revision = LessonBook.revision(notebook.store(), id);
        var run = notebook.run(id).orElseThrow();
        for (int step = 1; step <= 4; step++) {
            run = run.dispatch(revision, "rules");
            var checks = new ArrayList<>(StepReport.required(step));
            if (step == 3) checks.add(StepReport.Check.TARGET);
            var receipts = checks.stream().map(check -> new StepReport.Receipt(check, revision, "session",
                    "sha256:" + "%064x".formatted(check.ordinal()))).toList();
            String conclusion = step == 4 ? PROVED : "Done";
            run = run.finish(run.pending().id(), new StepReport(revision, conclusion, StepReport.Meaning.COMPLETE,
                    conclusion, List.of(), receipts));
        }
        notebook.saveRun(id, run);
        var career = new Career(profile);
        var initial = career.refresh(notebook);
        assertEquals(Set.of(id), initial.localProofs());
        assertTrue(initial.achievements().contains(LOCAL_PROOFS));
        var stale = new Evidence(List.of(), Map.of(id, new Evidence.Replay("other edition", null)));
        assertEquals(Set.of(id), career.refresh(notebook, stale).localProofs());
        var failed = new Evidence(List.of(), Map.of(id, new Evidence.Replay(revision, null)));
        assertTrue(career.refresh(notebook, failed).localProofs().isEmpty());
        var other = root.resolve("other player");
        assertTrue(new Career(other).refresh(new Notebook(root, other)).localProofs().isEmpty());

        notebook.saveDraft(id, 1, "Identity", "For every integer a, a + 0 = a.");
        var revised = new Notebook(root, profile);
        assertTrue(Evidence.hasLocalProofs(revised.run(id).orElseThrow()));
        var summary = career.refresh(revised);
        assertTrue(summary.localProofs().isEmpty());
        assertEquals(initial.unlockedAt(), summary.unlockedAt());
        assertTrue(summary.unreadable().isEmpty());
    }

    @Test
    void suppliedReplayMustBelongToThisProfileAndTheCurrentSavedRevision() throws Exception {
        var profile = root.resolve("profile");
        var notebook = new Notebook(root, profile);
        var career = new Career(profile);
        String id = notebook.start(notebook.topics().add("Identity", "Question?").id(), "stable").id();
        notebook.saveDraft(id, 0, "Identity", "For every natural a, a + 0 = a.");
        String revision = LessonBook.revision(notebook.store(), id);
        var replay = proofReplay(revision);
        var supplied = new Evidence(List.of(), Map.of(id, replay, "absent", replay));
        var initial = career.refresh(notebook, supplied);
        assertEquals(Set.of(id), initial.localProofs());
        assertTrue(initial.achievements().contains(LOCAL_PROOFS));
        var other = root.resolve("other player");
        assertTrue(new Career(other).refresh(new Notebook(root, other), supplied).localProofs().isEmpty());

        notebook.saveDraft(id, 1, "Identity", "For every integer a, a + 0 = a.");
        var edited = career.refresh(notebook, supplied);
        assertTrue(edited.localProofs().isEmpty());
        assertEquals(initial.unlockedAt(), edited.unlockedAt());
        assertTrue(edited.unreadable().isEmpty());
        var current = proofReplay(LessonBook.revision(notebook.store(), id));
        var refreshed = career.refresh(notebook, new Evidence(List.of(), Map.of(id, current)));
        assertEquals(Set.of(id), refreshed.localProofs());
        assertEquals(initial.unlockedAt(), refreshed.unlockedAt());
        assertEquals(0, refreshed.affection());
        Files.writeString(notebook.store().open(id).directory().resolve("manuscript/main.tex"), "changed");
        var dirty = career.refresh(notebook, new Evidence(List.of(), Map.of(id, current)));
        assertEquals(Set.of(id), dirty.unreadable());
        assertTrue(dirty.localProofs().isEmpty());
    }

    private static Evidence.Replay proofReplay(String revision) {
        var receipts = proofReceipts().stream().map(r ->
                new StepReport.Receipt(r.check(), revision, r.source(), r.location())).toList();
        var known = Set.of("identity");
        return new Evidence.Replay(revision,
                new Formalization.Result(true, known, known, known, known, List.of(), receipts));
    }

    @Test
    void latePassMustActuallyResumeAndSkipMustReachLimit() {
        var run = ResearchRun.start("p", 7).dispatch("v", "rules").pause();
        var receipts = StepReport.required(7).stream().map(check ->
                new StepReport.Receipt(check, "v", "test", check.name())).toList();
        var late = run.finish(run.pending().id(), passed("Done", receipts));
        assertFalse(Career.finished(late));
        assertTrue(Career.finished(late.resume()));
        assertFalse(Career.finished(ResearchRun.start("p", 1).stop()));
        assertFalse(Career.finished(new ResearchRun("p", 10, 7, 1, 0, ResearchRun.Status.SHELVED,
                ResearchRun.Hold.NONE, null, List.of(), List.of())));
    }

    @Test
    void aSkipNeedsTheSettledFinalAttemptFromItsOwnGrant() {
        var run = ResearchRun.start("p", 7, 1).dispatch("v", "rules");
        var first = run.finish(run.pending().id(), StepReport.unverified("v", "Still open"));
        var retry = first.extend().dispatch("v", "rules");
        var skipped = retry.interrupted(retry.pending().id(), "Connection lost").recover().skip();
        assertTrue(Career.finished(skipped));
        assertEquals(Set.of(7), skipped.skipped());
        var history = new ArrayList<>(first.history());
        history.add(skipped.history().getLast());
        assertFalse(Career.finished(new ResearchRun("p", 1, 7, 2, 1, ResearchRun.Status.SHELVED,
                ResearchRun.Hold.NONE, null, skipped.gaps(), history)));
    }

    @Test
    void hundredDistinctIdsAreIndependentOfQuarterPointsAndDuplicates() throws Exception {
        var ledger = new ShelfLedger(root);
        var notebook = new Notebook(root, root);
        var events = new ArrayList<Career.Completion>();
        for (int i = 0; i < 100; i++) {
            events.add(new Career.Completion("p" + i, "t" + i, i, "2025-01-01", Set.of()));
        }
        var reviews = new Evidence(List.of(new Evidence.FailureReview("t2", "a", "b"),
                new Evidence.FailureReview("t3", "c", "d"), new Evidence.FailureReview("t4", "e", "f")), Map.of());
        var early = reviews.summary(ledger.merge(events.subList(0, 2)), "", Set.of(), Set.of(), List.of());
        assertEquals(2.75, early.affection());
        assertEquals(0, early.milestone());
        var almost = Evidence.empty().summary(ledger.merge(events.subList(0, 99)), "", Set.of(), Set.of(), List.of());
        assertEquals(99, almost.completed());
        assertTrue(almost.achievements().isEmpty());
        assertEquals(Set.of(FIRST_PAPER, TEN_PAPERS), new Career(root).refresh(notebook).achievements());
        events.add(new Career.Completion("p0", "t0", 11, "2026-01-01", Set.of(1)));
        var full = reviews.summary(ledger.merge(events), "", Set.of(), Set.of(), List.of());
        assertEquals(100, full.completed());
        assertTrue(full.achievements().isEmpty());
        assertEquals(Set.of(FIRST_PAPER, TEN_PAPERS, HUNDRED_PAPERS),
                new Career(root).refresh(notebook).achievements());
        assertEquals(100, full.affection());
        assertEquals(50, full.milestone());
        assertEquals(0, full.completions().getFirst().edition());
        assertEquals(100, ledger.merge(events).size());
        Path file = root.resolve("career/shelf.json");
        Files.writeString(file, "broken");
        assertThrows(IOException.class, () -> ledger.merge(events));
        assertEquals("broken", Files.readString(file));
    }

    @Test
    void goldComesFromRealReviewedDrawAndMatchingReport() throws Exception {
        var notebook = new Notebook(Path.of("."), root);
        var career = new Career(root);
        notebook.topics().add("A", "Manual");
        assertTrue(career.refresh(notebook).goldCardId().isEmpty());
        var draw = notebook.topics().accept(10, "", List.of(), """
                {"cutoff":"2025-01-01","candidates":[{"title":"Test | fixture","question":"Question?",
                 "field":"Test","source":"https://example.invalid/test","overlap":"clear","confidence":"中",
                 "decision":"优先审议","reason":"Test","condition":"Test","evidence":"Section 1",
                 "points":[5,5,5,5,5,5,5,5]}]}""");
        var report = Path.of(draw.report());
        String checked = Files.readString(report);
        Files.writeString(report, checked.replace("Section 1", "Unrelated source"));
        var unmatched = career.refresh(notebook);
        assertTrue(unmatched.goldCardId().isEmpty());
        assertEquals(Set.of(MANUAL_TOPIC, FIRST_DRAW), unmatched.achievements());

        Files.writeString(report, checked);
        var summary = career.refresh(notebook);
        assertEquals(draw.cards().getFirst().id(), summary.goldCardId());
        assertEquals(Set.of(MANUAL_TOPIC, FIRST_DRAW, GOLD_CARD), summary.achievements());
        assertEquals(0, summary.affection());
        Files.writeString(report, checked.replace("| T1 | 5 |", "| T2 | 5 |"));
        assertTrue(career.refresh(notebook).goldCardId().isEmpty());
        Files.writeString(report, checked + checked);
        assertTrue(career.refresh(notebook).goldCardId().isEmpty());
        Files.writeString(report, "| T1 | Test &#124; fixture | 100 | A |");
        var damaged = new Career(root).refresh(notebook);
        assertTrue(damaged.goldCardId().isEmpty());
        assertEquals(summary.unlockedAt(), damaged.unlockedAt());
    }

    @Test
    void localProofsRequireSameRevisionNonemptyIntersectionAndTrustedPair() {
        var paired = proofReceipts();
        var run = ResearchRun.start("p", 4).dispatch("v", "rules");
        assertTrue(Evidence.hasLocalProofs(run.finish(run.pending().id(), passed(PROVED, paired))));
        var known = Set.of("a", "b");
        var full = new Formalization.Result(true, known, known, known, known, List.of(), paired);
        var empty = new Formalization.Result(true, Set.of(), Set.of(), Set.of(), Set.of(), List.of(), paired);
        var split = new Formalization.Result(true, known, Set.of("a"), Set.of("b"), Set.of(), List.of(), paired);
        var current = new Evidence(List.of(), Map.of(
                "p", new Evidence.Replay("v", split), "empty", new Evidence.Replay("v", empty),
                "old", new Evidence.Replay("v2", full), "pass", new Evidence.Replay("v", full)));
        var stats = current.summary(List.of(), "", Set.of("p"), Set.of(), List.of());
        assertEquals(Set.of("pass"), stats.localProofs());
        assertTrue(stats.achievements().isEmpty());
        assertEquals(0, stats.affection());
    }

    @Test
    void aLaterRevisionOrSupersededPassCannotKeepCurrentProofStatus() {
        var pending = ResearchRun.start("p", 4, 1).dispatch("v", "rules").pause();
        var late = pending.finish(pending.pending().id(), passed(PROVED, proofReceipts()));
        var revisedInstructions = late.instruct("new", "Check the changed statement");
        assertFalse(Evidence.hasLocalProofs(revisedInstructions));
        assertFalse(Evidence.hasLocalProofs(LegacySkip.skip(revisedInstructions.resume())));

        var review = late.resume().dispatch("v", "rules");
        assertTrue(Evidence.hasLocalProofs(review));
        var same = review.finish(review.pending().id(), StepReport.unverified("v", "Review"));
        assertTrue(Evidence.hasLocalProofs(same.skip()));
        var changed = review.finish(review.pending().id(), "v2", StepReport.unverified("v2", "Revision"));
        assertFalse(Evidence.hasLocalProofs(changed.skip()));
        assertFalse(Evidence.hasLocalProofs(late.resume().dispatch("v2", "rules")));
        var stale = review.finish(review.pending().id(), "v2", StepReport.unverified("v", "Old review"));
        assertFalse(Evidence.hasLocalProofs(stale));
    }

    private static List<StepReport.Receipt> proofReceipts() {
        return List.of(new StepReport.Receipt(StepReport.Check.INVENTORY, "v", "session", "sha256:" + "1".repeat(64)),
                new StepReport.Receipt(StepReport.Check.LOCAL_PROOFS, "v", "session", "sha256:" + "2".repeat(64)));
    }

    private static StepReport passed(String conclusion, List<StepReport.Receipt> receipts) {
        return new StepReport("v", conclusion, StepReport.Meaning.COMPLETE, conclusion, List.of(), receipts);
    }

    @Test
    void anUndatedDecisionCannotPrecedeAFutureSubmissionAndCorrectionsRecountDistinctPapers() throws Exception {
        var notebook = new Notebook(root, root);
        var career = new Career(root);
        var ledger = new SubmissionLedger(root);
        var receipt = new SubmissionLedger.Evidence("verified", true);
        var past = ZonedDateTime.parse("2025-03-01T11:00:00Z");
        var future = ZonedDateTime.now().plusYears(1);
        var delivery = new SubmissionLedger.Delivery(1, "", "");
        var attempts = new ArrayList<UUID>();
        var decisions = new ArrayList<UUID>();
        for (String paper : List.of("p", "q", "future")) {
            var id = UUID.randomUUID();
            attempts.add(id);
            var accepted = SubmissionLedger.Event.decision(UUID.randomUUID(), Type.ACCEPTED, null, receipt);
            decisions.add(accepted.id());
            ledger.open(new SubmissionLedger.Registration(id, paper, "J" + attempts.size(), "Article"),
                    new SubmissionLedger.Event(UUID.randomUUID(), Type.SUBMITTED,
                            paper.equals("future") ? future : past, delivery, null, receipt, null));
            ledger.record(id, accepted);
            ledger.record(id, accepted);
        }
        assertEquals(Set.of("p", "q"), career.refresh(notebook).accepted());
        for (int i = 0; i < 2; i++) {
            ledger.correct(attempts.get(i), decisions.get(i), SubmissionLedger.Event.decision(
                    UUID.randomUUID(), Type.WITHDRAWN, past, receipt), "Correct decision");
            var summary = career.refresh(notebook);
            assertEquals(i == 0 ? Set.of("q") : Set.of(), summary.accepted());
            assertTrue(summary.achievements().isEmpty());
            assertEquals(0, summary.affection());
        }
    }

    @Test
    void transferKeepsThePreviousJournalDateUntilItsEffectiveDecisionIsCorrected() throws Exception {
        var notebook = new Notebook(root, root);
        var career = new Career(root);
        var ledger = new SubmissionLedger(root);
        var receipt = new SubmissionLedger.Evidence("verified", true);
        var sent = ZonedDateTime.parse("2025-01-01T09:00:00Z");
        var future = ZonedDateTime.now().plusYears(1);
        var delivery = new SubmissionLedger.Delivery(1, "", "");
        UUID first = UUID.randomUUID(), next = UUID.randomUUID();
        ledger.open(new SubmissionLedger.Registration(first, "p", "First", "Article"),
                new SubmissionLedger.Event(UUID.randomUUID(), Type.SUBMITTED, sent, delivery, null, receipt, null));
        var rejected = SubmissionLedger.Event.decision(UUID.randomUUID(), Type.REJECTED, future, receipt);
        ledger.record(first, rejected);
        ledger.open(new SubmissionLedger.Registration(next, "p", "Next", "Article"),
                new SubmissionLedger.Event(UUID.randomUUID(), Type.SUBMITTED, null, delivery, null, receipt, null));
        ledger.record(next, SubmissionLedger.Event.decision(UUID.randomUUID(), Type.ACCEPTED, null, receipt));
        ledger.record(next, SubmissionLedger.Event.decision(UUID.randomUUID(), Type.PUBLISHED, null, receipt));

        var premature = career.refresh(notebook);
        assertTrue(premature.accepted().isEmpty());
        assertTrue(premature.published().isEmpty());
        var corrected = SubmissionLedger.Event.decision(UUID.randomUUID(), Type.REJECTED, sent.plusDays(1), receipt);
        ledger.correct(first, rejected.id(), corrected, "Correct year");
        var visible = career.refresh(notebook);
        assertEquals(Set.of("p"), visible.accepted());
        assertEquals(Set.of("p"), visible.published());
        assertTrue(visible.achievements().isEmpty());

        ledger.correct(first, corrected.id(), SubmissionLedger.Event.decision(
                UUID.randomUUID(), Type.REJECTED, future, receipt), "Recheck date");
        assertEquals(premature, career.refresh(notebook));
    }

    @Test
    void acceptanceAndPublicationRequireSeparateConfirmedEvidenceAndCanBeCorrected() throws Exception {
        var notebook = new Notebook(root, root);
        var career = new Career(root);
        var ledger = new SubmissionLedger(root);
        var date = ZonedDateTime.parse("2025-03-01T11:00:00Z");
        var receipt = new SubmissionLedger.Evidence("private evidence", true);
        var pending = new SubmissionLedger.Evidence("unchecked", false);
        UUID id = UUID.randomUUID();
        var delivery = new SubmissionLedger.Delivery(1, "", "");
        var registered = new SubmissionLedger.Registration(id, "p", "J", "Article");
        ledger.open(registered, new SubmissionLedger.Event(UUID.randomUUID(), Type.SUBMITTED, date,
                delivery, null, receipt, null));
        assertTrue(career.refresh(notebook).achievements().isEmpty());
        var accepted = SubmissionLedger.Event.decision(UUID.randomUUID(), Type.ACCEPTED, date, receipt);
        ledger.record(id, accepted);
        ledger.record(id, accepted);
        var decision = career.refresh(notebook);
        assertEquals(Set.of("p"), decision.accepted());
        assertTrue(decision.published().isEmpty());
        assertTrue(decision.zoneOne().isEmpty());
        assertTrue(decision.achievements().isEmpty());
        var ranking = new SubmissionLedger.Ranking("system", "math", 2025, 1, receipt);
        var article = new SubmissionLedger.Article("https://example.invalid/article", "", ranking);
        var publication = new SubmissionLedger.Event(UUID.randomUUID(), Type.PUBLISHED, date, null, null,
                receipt, article);
        ledger.record(id, publication);
        var published = career.refresh(notebook);
        assertEquals(Set.of("p"), published.accepted());
        assertEquals(Set.of("p"), published.published());
        assertEquals(Set.of("p"), published.zoneOne());
        assertTrue(published.achievements().isEmpty());
        ledger.correct(id, accepted.id(), SubmissionLedger.Event.decision(UUID.randomUUID(), Type.ACCEPTED,
                date, pending), "Check decision");
        var corrected = career.refresh(notebook);
        assertEquals(Set.of("p"), corrected.published());
        assertTrue(corrected.accepted().isEmpty());
        assertEquals(Set.of("p"), corrected.zoneOne());
        assertTrue(corrected.achievements().isEmpty());
        assertFalse(corrected.toString().contains(receipt.reference()));
        ledger.correct(id, publication.id(), new SubmissionLedger.Event(UUID.randomUUID(), Type.PUBLISHED,
                date, null, null, pending, article), "Check publication");
        var withdrawn = UUID.randomUUID();
        ledger.open(new SubmissionLedger.Registration(withdrawn, "q", "J", "Letter"),
                new SubmissionLedger.Event(UUID.randomUUID(), Type.SUBMITTED, date, delivery, null, receipt, null));
        ledger.record(withdrawn, SubmissionLedger.Event.decision(UUID.randomUUID(), Type.WITHDRAWN, date, receipt));
        var unchecked = career.refresh(notebook);
        assertTrue(unchecked.accepted().isEmpty());
        assertTrue(unchecked.published().isEmpty());
        assertTrue(unchecked.zoneOne().isEmpty());
        assertTrue(unchecked.achievements().isEmpty());
        assertEquals(0, unchecked.affection());
    }
}
