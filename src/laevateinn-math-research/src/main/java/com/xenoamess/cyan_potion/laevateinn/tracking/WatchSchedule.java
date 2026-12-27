package com.xenoamess.cyan_potion.laevateinn.tracking;

import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/** Timing only. The caller checks subscriptions, permissions and in-flight requests separately. */
final class WatchSchedule {
    private WatchSchedule() { }

    static boolean due(WatchSettings settings, LiteratureWatch.Kind kind, long lastSuccess, long lastAttempt,
                       Instant now, ZoneId zone, boolean manual) {
        if (manual) return true;

        int start = settings.quietStart(), end = settings.quietEnd();
        int hour = now.atZone(zone).getHour();
        if (start <= end ? hour >= start && hour < end : hour >= start || hour < end) return false;

        // A failed catch-up keeps its original search cursor, even across restarts.
        if (lastAttempt > lastSuccess && now.isBefore(Instant.ofEpochMilli(lastAttempt).plus(1, ChronoUnit.HOURS))) {
            return false;
        }
        if (lastSuccess == 0) return true;
        Instant success = Instant.ofEpochMilli(lastSuccess);
        if (kind == LiteratureWatch.Kind.ACTIVE) return !now.isBefore(success.plus(48, ChronoUnit.HOURS));

        // Publication checks follow local calendar dates, including short months and DST changes.
        var local = success.atZone(zone);
        var next = switch (settings.cadence()) {
            case WEEKLY -> local.plusWeeks(1);
            case MONTHLY -> local.plusMonths(1);
            case CUSTOM -> local.plusDays(settings.days());
        };
        return !now.isBefore(next.toInstant());
    }
}
