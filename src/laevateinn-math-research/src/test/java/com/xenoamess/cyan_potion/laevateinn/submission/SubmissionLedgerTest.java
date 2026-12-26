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
