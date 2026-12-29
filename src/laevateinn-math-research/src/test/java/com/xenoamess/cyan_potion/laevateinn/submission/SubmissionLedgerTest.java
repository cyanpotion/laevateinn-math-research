package com.xenoamess.cyan_potion.laevateinn.submission;

import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Article;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Evidence;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Ranking;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.UUID;
import java.util.concurrent.Executors;

import static com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type.*;
import static org.junit.jupiter.api.Assertions.*;

class SubmissionLedgerTest {
    private static final ZonedDateTime DATE = ZonedDateTime.parse("2025-01-01T14:00+08:00[Asia/Shanghai]");
    private static final Evidence LETTER = new Evidence("local-redacted-decision", true);
    @TempDir Path profile;

    private static Registration attempt(String paper, String journal) {
        return new Registration(UUID.randomUUID(), paper, journal, "Article");
    }

    private static Event delivery(Type type, int edition, int day) {
        return new Event(UUID.randomUUID(), type, DATE.plusDays(day), new Delivery(edition, "No. 17", "b".repeat(64)),
                null, LETTER, null);
    }

    private static Event response(Type type, int day) {
        return Event.decision(UUID.randomUUID(), type, DATE.plusDays(day), LETTER);
    }

    private static Event withDeadline(Type type, int day, int due) {
        return new Event(UUID.randomUUID(), type, DATE.plusDays(day), null, DATE.plusDays(due), LETTER, null);
    }

    @Test void aFutureDecisionCannotGiveCreditToAnUndatedTransferUntilCorrected() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var first = attempt("transferred", "Journal A");
        var second = attempt("transferred", "Journal B");
        ledger.open(first, delivery(SUBMITTED, 1, 0));
        var late = Event.decision(UUID.randomUUID(), REJECTED, ZonedDateTime.now().plusYears(1), LETTER);
        ledger.record(first.id(), late);
        ledger.open(second, new Event(UUID.randomUUID(), SUBMITTED, null, new Delivery(2, "", ""), null, LETTER, null));
        ledger.record(second.id(), Event.decision(UUID.randomUUID(), ACCEPTED, null, LETTER));
        ledger.record(second.id(), Event.decision(UUID.randomUUID(), PUBLISHED, null, LETTER));
        var other = attempt("independent", "Journal C");
        ledger.open(other, new Event(UUID.randomUUID(), SUBMITTED, null, new Delivery(1, "", ""), null, LETTER, null));
        ledger.record(other.id(), Event.decision(UUID.randomUUID(), ACCEPTED, null, LETTER));
        assertEquals(new SubmissionLedger.Statistics(2, 1, 0, 0, 1, 0, 1, 0), ledger.statistics());
        ledger.correct(first.id(), late.id(), response(REJECTED, 3), "更正拒稿年份");
        var restored = new SubmissionLedger(profile);
        assertEquals(new SubmissionLedger.Statistics(3, 2, 1, 0, 0, 0, 2, 1), restored.statistics());
        assertEquals(late, restored.timelines().getFirst().history().get(1).event());
    }

    @Test void withdrawalConfirmedInTheFutureDoesNotMoveCapacityToAnUndatedTransfer() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var original = attempt("moving", "Journal A");
        var transfer = attempt("moving", "JOURNAL－Ｂ");
        ledger.open(original, delivery(SUBMITTED, 1, 0));
        ledger.record(original.id(), response(WITHDRAWAL_REQUESTED, 1));
        var future = Event.decision(UUID.randomUUID(), WITHDRAWN, ZonedDateTime.now().plusDays(2), LETTER);
        ledger.record(original.id(), future);
        ledger.open(transfer, new Event(UUID.randomUUID(), SUBMITTED, null, new Delivery(2, "", ""), null, LETTER, null));

        assertEquals(1, ledger.slots("journal a"));
        assertEquals(0, ledger.slots("JOURNAL－Ｂ"));
        assertEquals(1, ledger.statistics().submissions());
        ledger.correct(original.id(), future.id(), response(WITHDRAWN, 2), "核对撤回日期");
        assertEquals(0, ledger.slots("journal a"));
        assertEquals(1, ledger.slots("Journal B"));
        assertEquals(2, ledger.statistics().submissions());
    }

    @Test void submissionAcceptanceAndPublicationDatesEachGateTheirOwnStatistics() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var future = ZonedDateTime.now().plusYears(1);
        var planned = attempt("upcoming", "Journal A");
        ledger.open(planned, new Event(UUID.randomUUID(), SUBMITTED, future, new Delivery(1, "", ""), null, LETTER, null));
        var awaiting = attempt("awaiting", "Journal B");
        ledger.open(awaiting, delivery(SUBMITTED, 1, 1));
        ledger.record(awaiting.id(), Event.decision(UUID.randomUUID(), ACCEPTED, future, LETTER));
        var accepted = attempt("accepted", "Journal C");
        ledger.open(accepted, delivery(SUBMITTED, 1, 2));
        ledger.record(accepted.id(), response(ACCEPTED, 4));
        ledger.record(accepted.id(), Event.decision(UUID.randomUUID(), PUBLISHED, future, LETTER));
        var original = ledger.timelines();
        assertEquals(1, ledger.slots("Journal A"));
        assertEquals(1, ledger.slots("Journal B"));
        assertEquals(0, ledger.slots("Journal C"));
        assertEquals(new SubmissionLedger.Statistics(2, 1, 0, 0, 1, 0, 1, 0), ledger.statistics());
        assertEquals(original, ledger.timelines());
    }

    @Test void rejectionThenTransferTwoRevisionsAndPublicationCountsOnce() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var a = attempt("paper", "Journal A");
        var b = attempt("paper", "Journal B");
        ledger.open(a, delivery(SUBMITTED, 1, 0));
        ledger.record(a.id(), response(REJECTED, 1));
        assertEquals(0, ledger.slots("Journal A"));
        ledger.open(b, delivery(PLANNED, 1, 2));
        assertEquals(1, ledger.slots("journal b"));
        ledger.record(b.id(), delivery(SUBMITTED, 2, 3));
        ledger.record(b.id(), response(EDITORIAL, 4));
        ledger.record(b.id(), response(PEER_REVIEW, 5));
        ledger.record(b.id(), withDeadline(MAJOR_REVISION, 6, 19));
        var extension = ledger.record(b.id(), withDeadline(EXTENSION, 7, 25));
        assertEquals(DATE.plusDays(25), extension.deadline());
        assertEquals(MAJOR_REVISION, extension.status());
        assertEquals(2, extension.delivery().edition());
        assertThrows(IllegalArgumentException.class, () -> ledger.record(b.id(), withDeadline(EXTENSION, 8, 17)));
        assertNull(ledger.record(b.id(), delivery(RESUBMITTED, 3, 17)).deadline());
        ledger.record(b.id(), response(PEER_REVIEW, 18));
        ledger.record(b.id(), withDeadline(MINOR_REVISION, 19, 28));
        ledger.record(b.id(), delivery(RESUBMITTED, 4, 22));
        assertEquals(1, ledger.slots("Journal B"));
        ledger.record(b.id(), response(ACCEPTED, 23));
        assertEquals(0, ledger.statistics().publishedPapers());
        var article = new Article("https://journal.example/article", "10.1234/Test",
                new Ranking("Test", "Math", 2025, 1, LETTER));
        var published = new Event(UUID.randomUUID(), PUBLISHED, DATE.plusDays(30), null, null,
                new Evidence("article-page", true), article);
        var history = ledger.record(b.id(), published);
        assertEquals(2, history.resubmissions());
        assertEquals(4, history.delivery().edition());
        assertEquals(1, history.events().getFirst().delivery().edition());
        ledger.open(attempt("other", "Journal B"), delivery(SUBMITTED, 1, 25));
        var restored = new SubmissionLedger(profile);
        assertEquals(history, restored.timelines().get(1));
        assertEquals(1, restored.slots("Journal B"));
        var stats = restored.statistics();
        assertEquals(new SubmissionLedger.Statistics(3, 1, 1, 0, 1, 0, 1, 1), stats);
        assertEquals(0.5, stats.acceptanceRate().orElseThrow());
    }

    @Test void withdrawalRetainsSlotUntilConfirmedAndPlansCanBeCancelled() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var a = attempt("paper", "A");
        var b = attempt("paper", "B");
        ledger.open(a, delivery(SUBMITTED, 1, 0));
        assertTrue(ledger.record(a.id(), response(WITHDRAWAL_REQUESTED, 1)).withdrawalRequested());
        assertThrows(IllegalArgumentException.class, () -> ledger.open(b, delivery(PLANNED, 1, 2)));
        assertThrows(IllegalArgumentException.class, () -> ledger.record(a.id(),
                Event.decision(UUID.randomUUID(), WITHDRAWN, null, null)));
        assertEquals(1, ledger.slots("A"));
        assertFalse(ledger.record(a.id(), response(WITHDRAWAL_DENIED, 2)).withdrawalRequested());
        ledger.record(a.id(), response(WITHDRAWN, 3));
        assertThrows(IllegalArgumentException.class, () -> ledger.open(b, delivery(SUBMITTED, 1, 2)));
        ledger.open(b, delivery(PLANNED, 1, 4));
        ledger.record(b.id(), response(CANCELLED, 5));
        assertEquals(0, ledger.slots("B"));
        assertEquals(1, ledger.statistics().withdrawn());
        assertEquals(1, ledger.statistics().submissions());
        assertTrue(ledger.statistics().acceptanceRate().isEmpty());
    }

    @Test void correctionPreservesPreviousEvidenceAndRecalculatesCounts() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var a = attempt("paper", "A");
        var opening = delivery(SUBMITTED, 1, 0);
        ledger.open(a, opening);
        var uncertain = Event.decision(UUID.randomUUID(), ACCEPTED, null, new Evidence("unread", false));
        ledger.record(a.id(), uncertain);
        assertTrue(ledger.statistics().acceptanceRate().isEmpty());
        assertEquals(1, ledger.statistics().unconfirmed());
        var known = response(ACCEPTED, 2);
        var corrected = ledger.correct(a.id(), uncertain.id(), known, "checked the date and letter");
        assertEquals(3, corrected.history().size());
        assertEquals(2, corrected.events().size());
        assertEquals(uncertain, corrected.history().get(1).event());
        assertEquals(1, ledger.statistics().accepted());
        assertEquals(corrected, ledger.open(a, opening));
        assertEquals(corrected, ledger.record(a.id(), uncertain));
        assertEquals(corrected, ledger.correct(a.id(), uncertain.id(), known, "checked the date and letter"));
        assertThrows(IllegalArgumentException.class,
                () -> ledger.correct(a.id(), uncertain.id(), response(REJECTED, 2), "stale edit"));
        ledger.correct(a.id(), known.id(), response(REJECTED, 2), "wrong decision");
        assertEquals(1, ledger.statistics().rejected());
        assertEquals(0, ledger.statistics().acceptedPapers());
        ledger.open(attempt("paper", "B"), delivery(SUBMITTED, 1, 3));
        assertThrows(IllegalArgumentException.class, () -> ledger.correct(a.id(),
                ledger.timelines().getFirst().events().getLast().id(), response(PEER_REVIEW, 3), "would overlap"));
        assertEquals(1, ledger.statistics().rejected());
    }

    @Test void invalidTransitionsAndDuplicateIdsLeaveHistoryIntact() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var a = attempt("paper", "A");
        var opening = delivery(SUBMITTED, 1, 0);
        var initial = ledger.open(a, opening);
        for (var invalid : new Event[]{delivery(RESUBMITTED, 2, 5), response(PUBLISHED, 1),
                response(PEER_REVIEW, -1), withDeadline(EXTENSION, 1, 4),
                Event.decision(opening.id(), REJECTED, null, LETTER)}) {
            assertThrows(IllegalArgumentException.class, () -> ledger.record(a.id(), invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> ledger.open(attempt("other", "B"), opening));
        assertEquals(initial, ledger.timelines().getFirst());
        assertThrows(IllegalArgumentException.class, () -> new Delivery(0, "", ""));
        assertThrows(IllegalArgumentException.class, () -> new Article("", "10.5281/zenodo.1234", null));
        assertThrows(IllegalArgumentException.class, () -> new Article("https://zenodo.org/records/1", "", null));
        ledger.record(a.id(), response(REJECTED, 1));
        assertThrows(IllegalArgumentException.class, () -> ledger.record(a.id(), response(ACCEPTED, 2)));
    }

    @Test void preprintAliasesCannotBecomeVerifiedPublicationsEvenInAnOldLedger() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var registration = attempt("paper", "Journal A");
        var id = registration.id();
        ledger.open(registration, delivery(SUBMITTED, 1, 0));
        ledger.record(id, response(ACCEPTED, 1));
        String page = "https://journal.example/article";
        var published = new Event(UUID.randomUUID(), PUBLISHED, DATE.plusDays(2), null, null, LETTER,
                new Article(page, "", new Ranking("Test", "Math", 2025, 1, LETTER)));
        Path archive = profile.resolve("submissions/ledger.json");
        String before = Files.readString(archive);
        for (String preprint : new String[]{"https://doi.org/10.5281/zenodo.123",
                "https://DX.DOI.ORG./10.5281%2FZenodo.123", "https://zenodo.org./records/123",
                "https://arxiv.org/abs/2301.12345", "https://doi.org/10.48550/arXiv.2301.12345"}) {
            assertThrows(IllegalArgumentException.class, () -> ledger.record(id, new Event(
                    UUID.randomUUID(), PUBLISHED, DATE.plusDays(2), null, null, LETTER,
                    new Article(preprint, "", null))));
        }
        assertThrows(IllegalArgumentException.class, () -> ledger.record(id, new Event(
                UUID.randomUUID(), PUBLISHED, DATE.plusDays(2), null, null, LETTER,
                new Article("", "10.48550/arXiv.2301.12345", null))));
        assertEquals(before, Files.readString(archive));
        ledger.record(id, published);
        String old = Files.readString(archive).replace(page, "https://doi.org/10.5281/zenodo.123");
        Files.writeString(archive, old);
        var restored = new SubmissionLedger(profile);
        var timeline = restored.timelines().getFirst();
        assertTrue(timeline.confirmed(ACCEPTED));
        assertFalse(timeline.confirmed(PUBLISHED));
        assertEquals(0, restored.statistics().publishedPapers());
        assertEquals(old, Files.readString(archive));
        var corrected = new Event(UUID.randomUUID(), PUBLISHED, published.at(), null, null, LETTER, published.article());
        var fixed = restored.correct(id, published.id(), corrected, "Actual journal page");
        assertEquals(4, fixed.history().size());
        assertEquals(1, new SubmissionLedger(profile).statistics().publishedPapers());
    }

    @Test void mismatchedDoiAndResolverNeedCorrectionBeforeCountingThePublication() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var attempt = attempt("paper", "Journal A");
        ledger.open(attempt, delivery(SUBMITTED, 1, 0));
        ledger.record(attempt.id(), response(ACCEPTED, 1));
        var ranking = new Ranking("Test", "Math", 2025, 1, LETTER);
        String page = "https://DX.DOI.ORG./10.1234%2FPairs?ref=journal";
        var match = new Article(page, "10.1234/pairs", ranking);
        var mismatch = new Article(page, "10.1234/graphs", ranking);
        var published = new Event(UUID.randomUUID(), PUBLISHED, DATE.plusDays(2), null, null, LETTER, match);
        var other = new Event(UUID.randomUUID(), PUBLISHED, published.at(), null, null, LETTER, mismatch);
        assertThrows(IllegalArgumentException.class, () -> ledger.record(attempt.id(), other));
        ledger.record(attempt.id(), published);
        assertEquals(1, ledger.statistics().publishedPapers());

        Path archive = profile.resolve("submissions/ledger.json");
        String legacy = Files.readString(archive).replace(match.journalDoi(), mismatch.journalDoi());
        Files.writeString(archive, legacy);
        var restored = new SubmissionLedger(profile);
        var timeline = restored.timelines().getFirst();
        assertTrue(timeline.confirmed(ACCEPTED));
        assertFalse(timeline.confirmed(PUBLISHED));
        assertEquals(0, restored.statistics().publishedPapers());
        assertEquals(legacy, Files.readString(archive));

        var correction = new Event(UUID.randomUUID(), PUBLISHED, published.at(), null, null, LETTER, match);
        var fixed = restored.correct(attempt.id(), published.id(), correction, "Checked journal DOI");
        assertEquals(mismatch, fixed.history().get(2).event().article());
        assertEquals(1, new SubmissionLedger(profile).statistics().publishedPapers());
    }

    @Test void completeArticleLinkSurvivesTheArchiveAndJsonStringBoundaries() throws IOException {
        var ledger = new SubmissionLedger(profile);
        var registration = attempt("book", "Journal");
        ledger.open(registration, delivery(SUBMITTED, 1, 0));
        ledger.record(registration.id(), response(ACCEPTED, 1));
        String page = "https://journal.example/article?section=" + "a".repeat(20_000_001) + "&end=4";
        ledger.record(registration.id(), new Event(UUID.randomUUID(), PUBLISHED, DATE.plusDays(2),
                null, null, LETTER, new Article(page, "", null)));
        var restored = new SubmissionLedger(profile).timelines().getFirst().events().getLast();
        assertTrue(page.equals(restored.article().articlePage()));
        Path archive = profile.resolve("submissions/ledger.json");
        Files.writeString(archive, "\n{}", java.nio.file.StandardOpenOption.APPEND);
        assertThrows(IOException.class, ledger::timelines);
    }

    @Test void correctedExtensionAndResubmissionDoNotOverwriteALaterRoundOrConfirmItsDecision() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var a = attempt("p", "A");
        ledger.open(a, delivery(SUBMITTED, 1, 0));
        ledger.record(a.id(), withDeadline(MAJOR_REVISION, 1, 10));
        var extension = withDeadline(EXTENSION, 2, 12);
        ledger.record(a.id(), extension);
        var corrected = withDeadline(EXTENSION, 2, 14);
        assertEquals(corrected.deadline(), ledger.correct(a.id(), extension.id(), corrected, "letter").deadline());
        var timezone = java.time.ZoneId.of("America/New_York");
        var sameInstant = new Event(UUID.randomUUID(), EXTENSION, DATE.plusDays(3), null,
                corrected.deadline().withZoneSameInstant(timezone), LETTER, null);
        assertThrows(IllegalArgumentException.class, () -> ledger.record(a.id(), sameInstant));
        var returned = delivery(RESUBMITTED, 2, 13);
        assertNull(ledger.record(a.id(), returned).deadline());
        var next = withDeadline(MINOR_REVISION, 15, 30);
        ledger.record(a.id(), next);
        var extended = withDeadline(EXTENSION, 16, 33);
        var current = ledger.record(a.id(), extended);
        assertThrows(IllegalArgumentException.class,
                () -> ledger.correct(a.id(), returned.id(), delivery(RESUBMITTED, 3, 17), "out of order"));
        assertEquals(current, ledger.timelines().getFirst());
        var repaired = ledger.correct(a.id(), returned.id(), delivery(RESUBMITTED, 3, 13), "correct edition");
        assertEquals(extended.deadline(), repaired.deadline());
        assertEquals(1, repaired.resubmissions());
        assertEquals(3, repaired.delivery().edition());
        assertTrue(repaired.history().stream().anyMatch(change -> returned.equals(change.event())));
        var finalReturn = ledger.record(a.id(), delivery(RESUBMITTED, 4, 32));
        assertNull(finalReturn.deadline());
        assertEquals(2, finalReturn.resubmissions());
        var acceptance = response(ACCEPTED, 33);
        ledger.record(a.id(), acceptance);
        var unverified = new Evidence("unread", false);
        ledger.correct(a.id(), acceptance.id(), Event.decision(UUID.randomUUID(), ACCEPTED,
                DATE.plusDays(33), unverified), "incorrect letter");
        ledger.record(a.id(), Event.decision(UUID.randomUUID(), PUBLISHED, DATE.plusDays(34), unverified));
        var stats = new SubmissionLedger(profile).statistics();
        assertEquals(0, stats.acceptedPapers());
        assertEquals(0, stats.publishedPapers());
        assertTrue(stats.acceptanceRate().isEmpty());
    }

    @Test void unknownDecisionDateCannotPrecedeTheLastKnownEventThroughItsDeadline() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var a = attempt("p", "A");
        var initial = ledger.open(a, delivery(SUBMITTED, 1, 10));
        assertThrows(IllegalArgumentException.class, () -> ledger.record(a.id(),
                new Event(UUID.randomUUID(), MAJOR_REVISION, null, null, DATE.plusDays(9), LETTER, null)));
        assertEquals(initial, ledger.timelines().getFirst());
    }

    @Test void undatedTransferKeepsTheWithdrawalTimeAsALowerBoundEvenAfterCorrections() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var a = attempt("paper", "A");
        var b = attempt("paper", "B");
        ledger.open(a, delivery(SUBMITTED, 1, 0));
        ledger.record(a.id(), withDeadline(MAJOR_REVISION, 1, 30));
        assertEquals(DATE.plusDays(30), ledger.record(a.id(), response(WITHDRAWAL_REQUESTED, 2)).deadline());
        var withdrawn = response(WITHDRAWN, 4);
        assertNull(ledger.record(a.id(), withdrawn).deadline());
        ledger.open(b, new Event(UUID.randomUUID(), SUBMITTED, null, new Delivery(2, "", ""), null, LETTER, null));
        var earliest = withdrawn.at().withZoneSameInstant(java.time.ZoneOffset.UTC);
        assertThrows(IllegalArgumentException.class, () -> ledger.record(b.id(), new Event(
                UUID.randomUUID(), MINOR_REVISION, null, null, earliest.minusSeconds(1), LETTER, null)));
        var due = new Event(UUID.randomUUID(), MINOR_REVISION, null, null, earliest, LETTER, null);
        assertEquals(earliest, ledger.record(b.id(), due).deadline());
        var before = ledger.timelines();
        assertThrows(IllegalArgumentException.class,
                () -> ledger.correct(a.id(), withdrawn.id(), response(WITHDRAWN, 5), "would move past due date"));
        assertEquals(before, ledger.timelines());
        var accepted = response(ACCEPTED, 7);
        assertNull(ledger.record(b.id(), accepted).deadline());
        var correction = Event.decision(UUID.randomUUID(), REPLY, DATE.plusDays(7), LETTER);
        var reopened = ledger.correct(b.id(), accepted.id(), correction, "journal only acknowledged receipt");
        assertEquals(earliest, reopened.deadline());
        assertFalse(reopened.confirmed(ACCEPTED));
        assertEquals(0, ledger.statistics().acceptedPapers());
        assertEquals(1, ledger.slots("B"));
        assertEquals(reopened, new SubmissionLedger(profile).timelines().getLast());
    }

    @Test void impossibleLegacyDeadlineStaysInHistoryButCannotDriveTheNextReminder() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var a = attempt("paper", "A");
        var b = attempt("paper", "B");
        ledger.open(a, delivery(SUBMITTED, 1, 0));
        ledger.record(a.id(), response(REJECTED, 8));
        ledger.open(b, new Event(UUID.randomUUID(), SUBMITTED, null, new Delivery(2, "", ""), null, LETTER, null));
        ledger.record(b.id(), Event.decision(UUID.randomUUID(), MAJOR_REVISION, null, LETTER));
        var extension = new Event(UUID.randomUUID(), EXTENSION, null, null, DATE.plusDays(10), LETTER, null);
        ledger.record(b.id(), extension);
        var archive = profile.resolve("submissions/ledger.json");
        var legacy = Files.readString(archive).replace("2025-01-11", "2025-01-04");
        Files.writeString(archive, legacy);
        var read = new SubmissionLedger(profile).timelines().getLast();
        assertNull(read.deadline());
        assertEquals(DATE.plusDays(3), read.events().getLast().deadline());
        assertEquals(legacy, Files.readString(archive));
        assertEquals(read, ledger.record(b.id(), read.events().getLast()));
        ledger.open(attempt("different", "A"), delivery(SUBMITTED, 1, 1));
        var corrected = withDeadline(EXTENSION, 9, 12);
        assertEquals(corrected.deadline(), ledger.correct(b.id(), extension.id(), corrected, "checked letter").deadline());
        assertEquals(corrected.deadline(), new SubmissionLedger(profile).timelines().get(1).deadline());
    }

    @Test void evidenceConfirmationMustBeAnActualBoolean() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var a = attempt("p", "A");
        ledger.open(a, delivery(SUBMITTED, 1, 0));
        ledger.record(a.id(), Event.decision(UUID.randomUUID(), ACCEPTED, null, new Evidence("unread", false)));
        Path archive = profile.resolve("submissions/ledger.json");
        String original = Files.readString(archive);
        for (String invalid : new String[]{"1", "\"true\""}) {
            Files.writeString(archive, original.replace("\"confirmedByPlayer\":false", "\"confirmedByPlayer\":" + invalid));
            assertThrows(IOException.class, ledger::statistics);
        }
    }

    @Test void twoControllersCannotLoseAManualUpdate() throws Exception {
        var a = attempt("paper", "A");
        var ledger = new SubmissionLedger(profile);
        ledger.open(a, delivery(SUBMITTED, 1, 0));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> ledger.record(a.id(), response(REPLY, 1)));
            var second = pool.submit(() -> new SubmissionLedger(profile).record(a.id(), response(REPLY, 1)));
            first.get();
            second.get();
        }
        assertEquals(3, ledger.timelines().getFirst().events().size());
        assertEquals(SUBMITTED, ledger.timelines().getFirst().status());
    }

    @Test void damagedOrUnknownSchemaIsNeverSilentlyOverwritten() throws Exception {
        var ledger = new SubmissionLedger(profile);
        assertTrue(ledger.timelines().isEmpty());
        Path path = Files.createDirectories(profile.resolve("submissions")).resolve("ledger.json");
        for (String text : new String[]{"{\"schema\":2,\"logs\":[]}", "private test text",
                "{\"schema\":1,\"logs\":[],\"logs\":[]}"}) {
            Files.writeString(path, text);
            var error = assertThrows(IOException.class, () -> ledger.open(attempt("paper", "A"), delivery(SUBMITTED, 1, 0)));
            assertFalse(error.getMessage().contains("private test text"));
            assertEquals(text, Files.readString(path));
        }
    }
}
