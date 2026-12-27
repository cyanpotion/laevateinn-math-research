package com.xenoamess.cyan_potion.laevateinn.submission;

import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Evidence;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type.*;
import static org.junit.jupiter.api.Assertions.*;

class SubmissionCapacityTest {
    @TempDir Path profile;

    private static Registration attempt(String journal) {
        return new Registration(UUID.randomUUID(), "paper", journal, "Article");
    }

    private static Event opening(Type type) {
        return new Event(UUID.randomUUID(), type, null, new Delivery(1, "", ""), null, null, null);
    }

    @Test void everyNewPlanOrSubmissionMustHaveAUsableJournalKey() throws Exception {
        var ledger = new SubmissionLedger(profile);
        for (String journal : new String[]{"—", "\u200B\u00A0", "【 】…"}) {
            assertThrows(IllegalArgumentException.class, () -> ledger.open(attempt(journal), opening(PLANNED)));
            assertThrows(IllegalArgumentException.class, () -> ledger.open(attempt(journal), opening(SUBMITTED)));
        }
        assertTrue(ledger.timelines().isEmpty());
        ledger.open(attempt("L’Algèbre\u00A0— 第２辑"), opening(PLANNED));
        assertEquals(1, ledger.slots("L'Alge\u0300bre 第2辑"));
        assertEquals(0, ledger.statistics().pending());
    }

    @Test void invisibleEvidenceCannotReleaseASlotOrSupplyACooldownDate() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var original = attempt("Journal A");
        var next = attempt("Journal B");
        ledger.open(original, opening(SUBMITTED));
        var request = Event.decision(UUID.randomUUID(), WITHDRAWAL_REQUESTED, null, null);
        var waiting = ledger.record(original.id(), request);
        var at = ZonedDateTime.parse("2025-03-08T23:30-05:00[America/New_York]");
        for (String empty : new String[]{"\u00A0", "\u200B", " \u202F\uFEFF "}) {
            var fake = Event.decision(UUID.randomUUID(), WITHDRAWN, at, new Evidence(empty, true));
            assertThrows(IllegalArgumentException.class, () -> ledger.record(original.id(), fake));
            assertThrows(IllegalArgumentException.class, () -> ledger.correct(original.id(), request.id(), fake, "核对回执"));
        }
        assertEquals(waiting, ledger.timelines().getFirst());
        assertEquals(1, ledger.statistics().pending());
        assertEquals(1, ledger.slots("journal a"));
        assertThrows(IllegalArgumentException.class, () -> ledger.open(next, opening(SUBMITTED)));

        var withdrawn = Event.decision(UUID.randomUUID(), WITHDRAWN, at, new Evidence("Letter\u00A017", true));
        ledger.record(original.id(), withdrawn);
        ledger.open(next, opening(SUBMITTED));
        var restored = new SubmissionLedger(profile);
        assertEquals(withdrawn, restored.timelines().getFirst().events().getLast());
        assertEquals(0, restored.slots("journal a"));
        assertEquals(1, restored.slots("journal b"));
        assertEquals(new SubmissionLedger.Statistics(2, 0, 0, 1, 1, 0, 0, 0), restored.statistics());
    }

    @Test void checkedSubmissionAndRankingNeedTheirOwnVisibleReferences() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var journal = attempt("Journal A");
        var empty = new Evidence("\u2060", true);
        var submitted = new Event(UUID.randomUUID(), SUBMITTED, null, new Delivery(1, "", ""), null, empty, null);
        assertThrows(IllegalArgumentException.class, () -> ledger.open(journal, submitted));

        ledger.open(journal, opening(SUBMITTED));
        var letter = new Evidence("letter", true);
        var accepted = ledger.record(journal.id(), Event.decision(UUID.randomUUID(), ACCEPTED, null, letter));
        var rank = new SubmissionLedger.Ranking("System", "Math", 2025, 1, empty);
        var published = new Event(UUID.randomUUID(), PUBLISHED, ZonedDateTime.parse("2025-05-01T01:00Z"),
                null, null, letter, new SubmissionLedger.Article("", "", rank));
        assertThrows(IllegalArgumentException.class, () -> ledger.record(journal.id(), published));
        assertEquals(accepted, ledger.timelines().getFirst());
    }

    @Test void legacyPlaceholderJournalCanStillBeReadAndItsPlanCancelled() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var old = attempt("Placeholder");
        var plan = opening(PLANNED);
        ledger.open(old, plan);
        var path = profile.resolve("submissions/ledger.json");
        Files.writeString(path, Files.readString(path).replace("Placeholder", "—"));
        var restored = new SubmissionLedger(profile);
        var historical = restored.timelines().getFirst();
        assertEquals("—", historical.registration().journal());
        assertEquals(historical, restored.open(historical.registration(), plan));
        restored.record(old.id(), Event.decision(UUID.randomUUID(), CANCELLED, null, null));
        restored.open(attempt("Journal B"), opening(SUBMITTED));
        assertEquals(1, restored.slots("Journal B"));
    }
}
