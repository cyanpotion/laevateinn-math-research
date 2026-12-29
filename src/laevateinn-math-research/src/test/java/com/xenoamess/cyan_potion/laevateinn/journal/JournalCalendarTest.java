package com.xenoamess.cyan_potion.laevateinn.journal;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Evidence;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.*;
import static org.junit.jupiter.api.Assertions.*;

class JournalCalendarTest {
    @TempDir Path profile;
    private static final Target JOURNAL = new Target(new Journal("Synthetic", Set.of(), Set.of()), "article");
    private static final Source VALID = policy("2022-01-01", "2029-12-31");

    private static Source policy(String checked, String through) {
        return new Source(URI.create("https://example.invalid"), "合成记录", LocalDate.parse(checked), LocalDate.parse(through));
    }

    private Assessment assess(String now, ZoneId zone, LocalDate date, int days, Source source) throws Exception {
        var planner = new JournalPlanner(profile, new RuleLoader(Path.of("math_research_public")),
                Clock.fixed(Instant.parse(now), zone));
        var limits = new Limits(2, VALID, days, "拒稿日", Applicability.APPLIES, date, source);
        var policies = new EnumMap<Use, Clause>(Use.class);
        for (var use : Use.values()) policies.put(use, new Clause(Rule.PERMITTED, VALID));
        var option = new Candidate(JOURNAL, Tier.MAIN, new Ranking("体系", "数学", "年份", "三区", VALID),
                VALID, "合成路线", true, policies, limits, new Price(false, BigDecimal.ZERO, "USD", VALID), null);
        return planner.compare(new Request("paper", "rev", List.of(option), Set.of(), Budget.standard()))
                .comparison().getFirst();
    }

    private void rejection(ZonedDateTime at) throws Exception {
        var ledger = new SubmissionLedger(profile);
        var id = UUID.randomUUID();
        var source = new Evidence("synthetic", true);
        ledger.open(new Registration(id, id.toString(), JOURNAL.journal().name(), "article"),
                new Event(UUID.randomUUID(), Type.SUBMITTED, at.minusDays(2), new Delivery(1, "", ""), null, source, null));
        ledger.record(id, Event.decision(UUID.randomUUID(), Type.REJECTED, at, source));
    }

    @Test void localClockAlreadyTomorrowCannotShortenJournalDayAcrossDst() throws Exception {
        var at = ZonedDateTime.parse("2026-03-07T22:30:00-05:00[America/New_York]");
        rejection(at);
        var ahead = ZoneId.of("Asia/Shanghai");
        var before = assess("2026-03-09T03:59:59Z", ahead, at.toLocalDate(), 2, VALID);
        assertEquals(LocalDate.of(2026, 3, 9), before.eligibleFrom().orElseThrow());
        assertFalse(before.feasible());
        assertTrue(assess("2026-03-09T04:00:00Z", ahead, at.toLocalDate(), 2, VALID).feasible());
    }

    @Test void alreadyMidnightAtJournalEvenWhenPlayerHasNotCrossedMonthBoundary() throws Exception {
        var at = ZonedDateTime.parse("2024-02-29T09:15:00+09:00[Asia/Tokyo]");
        rejection(at);
        var result = assess("2024-02-29T15:00:00Z", ZoneOffset.UTC, at.toLocalDate().minusDays(2), 1, VALID);
        assertEquals(LocalDate.of(2024, 3, 1), result.eligibleFrom().orElseThrow());
        assertTrue(result.feasible());
        assertTrue(assess("2024-02-29T15:00:00Z", ZoneOffset.UTC, at.toLocalDate(), 1, VALID).feasible());
    }

    @Test void everyMatchingCooldownMustExpireEvenWhenTheLastEventEndsItsWaitFirst() throws Exception {
        // The second decision comes later but its local midnight occurs eight hours earlier.
        rejection(ZonedDateTime.parse("2026-01-01T00:01:00Z"));
        rejection(ZonedDateTime.parse("2026-01-01T11:00:00+08:00"));
        var result = assess("2026-01-01T23:59:59Z", ZoneOffset.UTC, null, 1, VALID);
        assertFalse(result.feasible());
        assertEquals(LocalDate.of(2026, 1, 2), result.eligibleFrom().orElseThrow());
        assertTrue(assess("2026-01-02T00:00:00Z", ZoneOffset.UTC, null, 1, VALID).feasible());
    }

    @Test void validityIsInclusiveButExpiryAndFutureChecksCannotPublishADate() throws Exception {
        var source = policy("2025-12-31", "2026-01-01");
        var start = LocalDate.of(2025, 12, 31);
        var zone = ZoneOffset.ofHours(8);
        assertTrue(assess("2026-01-01T15:59:59Z", zone, start, 1, source).feasible());
        for (String when : List.of("2026-01-01T16:00:00Z", "2025-12-30T15:59:59Z")) {
            var stale = assess(when, zone, start, 1, source);
            assertFalse(stale.feasible());
            assertTrue(stale.eligibleFrom().isEmpty());
        }
    }

    @Test void unpublishedExpiryCoversOnlyTheLocalDayOfTheCheck() throws Exception {
        var checked = LocalDate.of(2026, 1, 1);
        var source = new Source(VALID.link(), VALID.finding(), checked, null);
        var zone = ZoneOffset.ofHours(8);
        var trigger = checked.minusDays(1);
        for (String when : List.of("2025-12-31T16:00:00Z", "2026-01-01T15:59:59Z")) {
            var current = assess(when, zone, trigger, 1, source);
            assertTrue(current.feasible());
            assertEquals(checked, current.eligibleFrom().orElseThrow());
        }
        for (String when : List.of("2025-12-31T15:59:59Z", "2026-01-01T16:00:00Z")) {
            var stale = assess(when, zone, trigger, 1, source);
            assertFalse(stale.feasible());
            assertTrue(stale.eligibleFrom().isEmpty());
            assertTrue(stale.conflicts().contains("名额或冷却期来源需复核"));
        }
        assertNull(source.validThrough());
    }

    @Test void invalidFutureStartCannotCrashOrClaimAnExpiry() throws Exception {
        var result = assess("2026-01-01T00:00:00Z", ZoneOffset.UTC, LocalDate.MAX, 1, VALID);
        assertFalse(result.feasible());
        assertTrue(result.eligibleFrom().isEmpty());
    }
}
