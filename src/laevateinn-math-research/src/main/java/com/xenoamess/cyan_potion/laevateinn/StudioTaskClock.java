package com.xenoamess.cyan_potion.laevateinn;

import java.util.Locale;

/** Monotonic UI time. A quiet provider is not a timeout, permission to retry, or evidence of completion. */
final class StudioTaskClock {
    private long began, updated;
    private boolean active;

    void start(long now) {
        active = true;
        began = updated = now;
    }

    void event(long now) {
        if (!active) start(now);
        updated = now;
    }

    String show(StudioLanguage language, long now) {
        if (!active) return "";
        return language.texts().format("progress.timing", "total", duration(now - began),
                "quiet", duration(now - updated));
    }

    private static String duration(long nanos) {
        long s = Math.max(0, nanos / 1_000_000_000L);
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }
}
