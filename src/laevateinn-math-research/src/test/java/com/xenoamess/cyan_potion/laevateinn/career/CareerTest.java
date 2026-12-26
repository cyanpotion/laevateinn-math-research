package com.xenoamess.cyan_potion.laevateinn.career;

import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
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
    @TempDir Path root;

    @Test
    void deskAwardsOnlyAfterShelvingAndKeepsFirstSkipsAcrossFolders() throws Exception {
        var profile = root.resolve("profile");
        var notebook = new Notebook(root, profile);
        var career = new Career(profile);
        assertTrue(career.refresh(notebook).achievements().isEmpty());
        var card = notebook.topics().add("A", "Question?");
        String id = notebook.start(card.id(), "stable").id();
        notebook.saveDraft(id, "Test", "Draft");
        notebook.importPdf(Files.write(root.resolve("reading.pdf"), PaperPdf.draft("Old", "Imported material")));
        var stopped = notebook.run(id).orElseThrow().stop();
        notebook.saveRun(id, stopped);
        assertEquals(0, career.refresh(notebook).completed());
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
            run = run.skip();
        }
        notebook.saveRun(id, run);
        var summary = career.refresh(notebook, reviews);
        assertEquals(1.0, summary.affection());
        assertEquals(1, summary.completed());
        assertEquals(1, summary.skipped());
        assertEquals(Set.of(FIRST_PAPER), summary.achievements());
        var entry = summary.completions().getFirst();
        assertEquals(id, entry.paperId());
        assertEquals(1, entry.edition());
        assertEquals(Set.of(1, 2, 3, 4, 5, 6, 7), entry.skipped());
        assertEquals(summary, new Career(profile).refresh(notebook, reviews));
        var switched = new Notebook(root, profile, root.resolve("other shelf"));
        assertEquals(1.0, new Career(profile).refresh(switched).affection());
        assertTrue(new Career(root.resolve("other player")).completions().isEmpty());
    }

    @Test
    void latePassMustActuallyResumeAndSkipMustReachLimit() {
        var run = ResearchRun.start("p", 7).dispatch("v", "rules").pause();
        var receipts = StepReport.required(7).stream().map(check ->
                new StepReport.Receipt(check, "v", "test", check.name())).toList();
        var late = run.finish(run.pending().id(), passed(receipts));
        assertFalse(Career.finished(late));
        assertTrue(Career.finished(late.resume()));
        assertFalse(Career.finished(ResearchRun.start("p", 1).stop()));
        assertFalse(Career.finished(new ResearchRun("p", 10, 7, 1, 0, ResearchRun.Status.SHELVED,
                ResearchRun.Hold.NONE, null, List.of(), List.of())));
    }

    @Test
    void hundredDistinctIdsAreIndependentOfQuarterPointsAndDuplicates() throws Exception {
        var ledger = new ShelfLedger(root);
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
        assertFalse(almost.achievements().contains(HUNDRED_PAPERS));
        events.add(new Career.Completion("p0", "t0", 11, "2026-01-01", Set.of(1)));
        var full = reviews.summary(ledger.merge(events), "", Set.of(), Set.of(), List.of());
        assertEquals(Set.of(FIRST_PAPER, HUNDRED_PAPERS), full.achievements());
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
        var summary = career.refresh(notebook);
        assertEquals(draw.cards().getFirst().id(), summary.goldCardId());
        assertEquals(Set.of(GOLD_CARD), summary.achievements());
        assertEquals(0, summary.affection());
        Files.writeString(Path.of(draw.report()), "| T1 | Another title | 100 | A |");
        assertTrue(career.refresh(notebook).achievements().isEmpty());
    }

    @Test
    void localProofsRequireSameRevisionNonemptyIntersectionAndTrustedPair() {
        var paired = List.of(new StepReport.Receipt(StepReport.Check.INVENTORY, "v", "session", "sha256:" + "1".repeat(64)),
                new StepReport.Receipt(StepReport.Check.LOCAL_PROOFS, "v", "session", "sha256:" + "2".repeat(64)));
        var run = ResearchRun.start("p", 4).dispatch("v", "rules");
        assertTrue(Evidence.hasLocalProofs(run.finish(run.pending().id(), passed(paired))));
        var known = Set.of("a", "b");
        var full = new Formalization.Result(true, known, known, known, known, List.of(), paired);
        var empty = new Formalization.Result(true, Set.of(), Set.of(), Set.of(), Set.of(), List.of(), paired);
        var split = new Formalization.Result(true, known, Set.of("a"), Set.of("b"), Set.of(), List.of(), paired);
        var current = new Evidence(List.of(), Map.of(
                "p", new Evidence.Replay("v", split), "empty", new Evidence.Replay("v", empty),
                "old", new Evidence.Replay("v2", full), "pass", new Evidence.Replay("v", full)));
        var stats = current.summary(List.of(), "", Set.of("p"), Set.of(), List.of());
        assertEquals(Set.of("pass"), stats.localProofs());
        assertEquals(Set.of(LOCAL_PROOFS), stats.achievements());
        assertEquals(0, stats.affection());
    }

    private static StepReport passed(List<StepReport.Receipt> receipts) {
        return new StepReport("v", "Done", StepReport.Meaning.COMPLETE, "Done", List.of(), receipts);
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
        assertEquals(Set.of(ACCEPTED), career.refresh(notebook).achievements());
        var ranking = new SubmissionLedger.Ranking("system", "math", 2025, 1, receipt);
        var article = new SubmissionLedger.Article("https://example.invalid/article", "", ranking);
        var publication = new SubmissionLedger.Event(UUID.randomUUID(), Type.PUBLISHED, date, null, null,
                receipt, article);
        ledger.record(id, publication);
        assertEquals(Set.of(ACCEPTED, ZONE_ONE), career.refresh(notebook).achievements());
        ledger.correct(id, accepted.id(), SubmissionLedger.Event.decision(UUID.randomUUID(), Type.ACCEPTED,
                date, pending), "Check decision");
        var corrected = career.refresh(notebook);
        assertEquals(Set.of("p"), corrected.published());
        assertTrue(corrected.accepted().isEmpty());
        assertEquals(Set.of(ZONE_ONE), corrected.achievements());
        assertFalse(corrected.toString().contains(receipt.reference()));
        ledger.correct(id, publication.id(), new SubmissionLedger.Event(UUID.randomUUID(), Type.PUBLISHED,
                date, null, null, pending, article), "Check publication");
        var withdrawn = UUID.randomUUID();
        ledger.open(new SubmissionLedger.Registration(withdrawn, "q", "J", "Letter"),
                new SubmissionLedger.Event(UUID.randomUUID(), Type.SUBMITTED, date, delivery, null, receipt, null));
        ledger.record(withdrawn, SubmissionLedger.Event.decision(UUID.randomUUID(), Type.WITHDRAWN, date, receipt));
        assertTrue(career.refresh(notebook).achievements().isEmpty());
        assertEquals(0, career.refresh(notebook).affection());
    }
}
