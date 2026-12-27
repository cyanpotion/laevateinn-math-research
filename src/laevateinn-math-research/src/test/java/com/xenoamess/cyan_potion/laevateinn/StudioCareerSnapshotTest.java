package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.career.Career;
import com.xenoamess.cyan_potion.laevateinn.career.Evidence;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.InstantSource;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.career.Career.Achievement.ACCEPTED;
import static com.xenoamess.cyan_potion.laevateinn.career.Career.Achievement.ZONE_ONE;
import static org.junit.jupiter.api.Assertions.*;

final class StudioCareerSnapshotTest {
    @TempDir Path profile;
    private final UUID attempt = UUID.randomUUID();
    private final SubmissionLedger.Evidence checked = new SubmissionLedger.Evidence("private receipt", true);
    private final ZonedDateTime publication = ZonedDateTime.parse("2025-01-01T00:30+14:00[Pacific/Kiritimati]");
    private final InstantSource now = InstantSource.fixed(publication.toInstant());
    private final Event accepted = Event.decision(UUID.randomUUID(), Type.ACCEPTED,
            ZonedDateTime.parse("2024-12-31T00:30-10:00[Pacific/Honolulu]"), checked);

    private Event article(int year) {
        var rank = new SubmissionLedger.Ranking("Index", "Math", year, 1, checked);
        return new Event(UUID.randomUUID(), Type.PUBLISHED, publication, null, null, checked,
                new SubmissionLedger.Article("https://example.invalid/paper", "", rank));
    }

    private SubmissionLedger register(Event published) throws IOException {
        var ledger = new SubmissionLedger(profile);
        ledger.open(new SubmissionLedger.Registration(attempt, "p", "Journal", "Article"),
                new Event(UUID.randomUUID(), Type.SUBMITTED, accepted.at().minusDays(1),
                        new SubmissionLedger.Delivery(1, "", ""), null, null, null));
        ledger.record(attempt, accepted);
        ledger.record(attempt, published);
        return ledger;
    }

    @Test void correctionDuringRefreshCannotSplitBadgesAndDecisionStatistics() throws IOException {
        var writer = register(article(2025));
        var notebook = new Notebook(profile, profile);
        var page = new StudioCareer(profile);
        page.refresh(notebook, now);
        int[] verified = render(page);

        // The clock is sampled after the archive read. Interleave another window's correction there.
        var pending = Event.decision(UUID.randomUUID(), Type.ACCEPTED, accepted.at(), null);
        page.refresh(notebook, () -> {
            assertDoesNotThrow(() -> writer.correct(attempt, accepted.id(), pending, "Recheck decision"));
            return now.instant();
        });
        assertArrayEquals(verified, render(page));
        page.refresh(notebook, now);
        var revised = render(page);
        assertNotEquals(verified[470 * 900 + 511], revised[470 * 900 + 511]);
        assertEquals(verified[577 * 900 + 106], revised[577 * 900 + 106]);
        assertFalse(Arrays.equals(verified, 665 * 900, 686 * 900, revised, 665 * 900, 686 * 900));
        assertEquals(0, page.affection());
    }

    @Test void reopeningAtTheSameInstantUsesPublicationYearAndCountsOnlyTheEffectiveCorrection() throws IOException {
        var published = article(2025);
        var writer = register(published);
        var notebook = new Notebook(profile, profile);
        var career = new Career(profile);
        var before = career.snapshot(notebook, Evidence.empty(), InstantSource.fixed(now.instant().minusNanos(1)));
        assertTrue(before.summary().achievements().isEmpty());
        assertEquals(Type.SUBMITTED, before.submitted().getFirst().status());
        var original = career.snapshot(notebook, Evidence.empty(), now);
        assertEquals(Set.of(ACCEPTED, ZONE_ONE), original.summary().achievements());
        assertEquals(Set.of("p"), original.summary().zoneOne());
        assertFalse(original.toString().contains(checked.reference()));

        var wrongYear = article(2024);
        writer.correct(attempt, published.id(), wrongYear, "Used the UTC year");
        var revised = new Career(profile).snapshot(notebook, Evidence.empty(), now).summary();
        assertEquals(Set.of(ACCEPTED), revised.achievements());
        assertEquals(Set.of("p"), revised.published());
        var corrected = article(2025);
        for (int i = 0; i < 2; i++) {
            writer.correct(attempt, wrongYear.id(), corrected, "Use the journal year");
            var restored = new Career(profile).snapshot(new Notebook(profile, profile), Evidence.empty(), now);
            assertEquals(original.summary(), restored.summary());
            assertEquals(1, restored.submitted().size());
            assertEquals(3, restored.submitted().getFirst().events().size());
            assertEquals(5, restored.submitted().getFirst().history().size());
            assertEquals(0, restored.summary().affection());
        }
    }

    private static int[] render(StudioCareer page) throws IOException {
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            page.paint(canvas);
            return canvas.frame.getRGB(0, 0, 900, 720, null, 0, 900);
        } finally {
            canvas.g.dispose();
        }
    }
}
