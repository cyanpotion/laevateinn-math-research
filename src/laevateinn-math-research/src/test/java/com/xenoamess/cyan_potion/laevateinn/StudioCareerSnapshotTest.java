package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.career.Career;
import com.xenoamess.cyan_potion.laevateinn.career.Career.Achievement;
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
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;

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

    @Test void reopeningPreservesTheFirstRecordedMinuteAndOnlyMarksRecoveredAwards() throws IOException {
        var notebook = new Notebook(profile, profile);
        var card = notebook.topics().add("First question", "Is the path unique?");
        new Career(profile).snapshot(notebook, Evidence.empty(), now, false);
        notebook.start(card.id(), "", 10);
        var later = now.instant().plusSeconds(7200);
        var page = new StudioCareer(profile);
        page.refresh(notebook, InstantSource.fixed(later));
        var badges = page.visibleBadges();
        var local = ZoneId.systemDefault();
        assertTrue(badges.contains(new StudioCareer.Badge(Achievement.MANUAL_TOPIC, true,
                StudioCareer.firstRecord(now.instant(), false, local))));
        assertTrue(badges.contains(new StudioCareer.Badge(Achievement.FIRST_PROJECT, true,
                StudioCareer.firstRecord(later, true, local))));

        var reopened = new StudioCareer(profile);
        reopened.refresh(new Notebook(profile, profile), InstantSource.fixed(later.plusSeconds(3600)));
        assertEquals(badges, reopened.visibleBadges());
        assertArrayEquals(render(page), render(reopened));
    }

    @Test void correctionDuringRefreshCannotSplitPlayerStatisticsOrUnlockBadges() throws IOException {
        var writer = register(article(2025));
        var notebook = new Notebook(profile, profile);
        var page = new StudioCareer(profile);
        page.refresh(notebook, now);
        var journal = page.journal();
        assertEquals(1, journal.accepted());
        assertEquals(1, journal.zoneOne());
        assertTrue(journal.decisions().rate().contains("1/1（100%）"));
        int[] verified = render(page);

        // The clock is sampled after the archive read. Interleave another window's correction there.
        var pending = Event.decision(UUID.randomUUID(), Type.ACCEPTED, accepted.at(), null);
        page.refresh(notebook, () -> {
            assertDoesNotThrow(() -> writer.correct(attempt, accepted.id(), pending, "Recheck decision"));
            return now.instant();
        });
        assertArrayEquals(verified, render(page));
        assertEquals(journal, page.journal());
        page.refresh(notebook, now);
        assertFalse(Arrays.equals(verified, render(page)));
        assertEquals(0, page.journal().accepted());
        assertEquals(1, page.journal().zoneOne());
        assertTrue(page.journal().decisions().rate().contains("待核 1"));
        for (String id : new String[]{"career_basics", "career_research", "career_results"}) {
            page.selectTab(id);
            assertEquals("0 / 6", StudioCareer.count(page.visibleBadges()));
        }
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
        assertTrue(original.summary().achievements().isEmpty());
        assertTrue(original.summary().unlockedAt().isEmpty());
        assertEquals(Set.of("p"), original.summary().accepted());
        assertEquals(Set.of("p"), original.summary().published());
        assertEquals(Set.of("p"), original.summary().zoneOne());
        assertFalse(original.toString().contains(checked.reference()));

        var wrongYear = article(2024);
        writer.correct(attempt, published.id(), wrongYear, "Used the UTC year");
        var revised = new Career(profile).snapshot(notebook, Evidence.empty(), now).summary();
        assertTrue(revised.achievements().isEmpty());
        assertTrue(revised.unlockedAt().isEmpty());
        assertEquals(Set.of("p"), revised.accepted());
        assertTrue(revised.zoneOne().isEmpty());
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
