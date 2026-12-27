package com.xenoamess.cyan_potion.laevateinn.tracking;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Kind.ACTIVE;
import static com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Kind.PUBLISHED;
import static com.xenoamess.cyan_potion.laevateinn.tracking.WatchSchedule.due;
import static com.xenoamess.cyan_potion.laevateinn.tracking.WatchSettings.Cadence.*;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class WatchScheduleTest {
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final WatchSettings WEEK = settings(WEEKLY, 7, 0, 0);

    private static WatchSettings settings(WatchSettings.Cadence cadence, int days, int start, int end) {
        return new WatchSettings(WatchSettings.Scope.ALL, Set.of(), Set.of(), Map.of(), cadence, days,
                Set.of("crossref"), 10, start, end);
    }

    private static void boundary(WatchSettings settings, LiteratureWatch.Kind kind, String start, String next) {
        long success = Instant.parse(start).toEpochMilli();
        Instant at = Instant.parse(next);
        assertFalse(due(settings, kind, success, success, at.minusMillis(1), NEW_YORK, false));
        assertTrue(due(settings, kind, success, success, at, NEW_YORK, false));
    }

    @Test
    void activeResearchAlwaysWaitsFortyEightElapsedHoursAcrossClockChanges() {
        boundary(settings(CUSTOM, 1, 0, 0), ACTIVE, "2024-03-09T15:00:00Z", "2024-03-11T15:00:00Z");
        boundary(WEEK, ACTIVE, "2024-11-02T14:00:00Z", "2024-11-04T14:00:00Z");
    }

    @Test
    void publicationChecksUseTheLocalCalendarIncludingLeapDaysAndClockChanges() {
        boundary(settings(MONTHLY, 30, 0, 0), PUBLISHED, "2024-01-31T13:00:00Z", "2024-02-29T13:00:00Z");
        boundary(WEEK, PUBLISHED, "2024-03-03T14:00:00Z", "2024-03-10T13:00:00Z");
        boundary(settings(CUSTOM, 2, 0, 0), PUBLISHED, "2024-11-02T14:00:00Z", "2024-11-04T15:00:00Z");
    }

    @Test
    void firstCheckAndOverdueChecksRetryOnlyAfterOneHourAndCoalesceMissedPeriods() {
        Instant restart = Instant.parse("2024-03-10T06:30:00Z");
        long attempted = restart.toEpochMilli();
        for (long success : new long[]{0, Instant.parse("2023-12-01T12:00:00Z").toEpochMilli()}) {
            assertTrue(due(WEEK, PUBLISHED, success, success, restart, NEW_YORK, false));
            assertFalse(due(WEEK, PUBLISHED, success, attempted, restart.plusSeconds(3599), NEW_YORK, false));
            assertTrue(due(WEEK, PUBLISHED, success, attempted, restart.plusSeconds(3600), NEW_YORK, false));
            assertFalse(due(WEEK, PUBLISHED, attempted, attempted, restart.plusSeconds(3600), NEW_YORK, false));
        }
    }

    @Test
    void earlyFailedManualCheckDoesNotShortenAnExistingSubscriptionInterval() {
        Instant success = Instant.parse("2024-05-01T12:00:00Z");
        Instant attempted = success.plusSeconds(60);
        assertFalse(due(WEEK, PUBLISHED, success.toEpochMilli(), attempted.toEpochMilli(),
                attempted.plusSeconds(3600), NEW_YORK, false));
    }

    @Test
    void overnightQuietHoursIncludeStartAndExcludeEndAndManualChecksCanRetry() {
        var quiet = settings(WEEKLY, 7, 22, 6);
        Instant start = Instant.parse("2024-12-03T03:00:00Z");
        assertTrue(due(quiet, PUBLISHED, 0, 0, start.minusMillis(1), NEW_YORK, false));
        assertFalse(due(quiet, PUBLISHED, 0, 0, start, NEW_YORK, false));
        assertFalse(due(quiet, ACTIVE, 0, 0, start.plusSeconds(28799), NEW_YORK, false));
        assertTrue(due(quiet, ACTIVE, 0, 0, start.plusSeconds(28800), NEW_YORK, false));
        assertTrue(due(quiet, PUBLISHED, 0, start.toEpochMilli(), start.plusSeconds(1), NEW_YORK, true));
        assertTrue(due(quiet, ACTIVE, start.toEpochMilli(), start.toEpochMilli(), start, NEW_YORK, true));
    }

    @Test
    void bothOccurrencesOfTheRepeatedHourAreQuietAndTheSkippedHourDoesNotDelayChecking() {
        var quiet = settings(WEEKLY, 7, 1, 2);
        Instant first = Instant.parse("2024-11-03T05:30:00Z");
        assertFalse(due(quiet, PUBLISHED, 0, 0, first, NEW_YORK, false));
        assertFalse(due(quiet, PUBLISHED, 0, 0, first.plusSeconds(3600), NEW_YORK, false));
        assertTrue(due(quiet, PUBLISHED, 0, 0, first.plusSeconds(5400), NEW_YORK, false));
        assertTrue(due(quiet, PUBLISHED, 0, 0, Instant.parse("2024-03-10T07:00:00Z"), NEW_YORK, false));
        assertTrue(due(settings(WEEKLY, 7, 1, 1), PUBLISHED, 0, 0, first, NEW_YORK, false));
    }
}
