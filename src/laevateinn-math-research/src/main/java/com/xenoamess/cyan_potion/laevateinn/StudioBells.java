package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

import static java.nio.charset.StandardCharsets.US_ASCII;

/** The six evening strikes belong to the live window scene. There is no catch-up playback. */
final class StudioBells {
    private static final LocalTime SIX = LocalTime.of(18, 0);
    private LocalDateTime last;
    private LocalDate lastEvening;
    private boolean listening;

    boolean crossing(LocalDateTime now, boolean audible) {
        var previous = last;
        boolean heard = listening;
        last = now;
        listening = audible;
        if (now.toLocalTime().isBefore(SIX)) return false;
        var day = now.toLocalDate();
        if (lastEvening != null && !day.isAfter(lastEvening)) return false;
        // Even a silent crossing is final in this window if the local clock moves back.
        lastEvening = day;
        if (!audible || !heard || previous == null) return false;
        var six = day.atTime(SIX);
        return now.isBefore(six.plusSeconds(2)) && previous.isBefore(six) && !previous.isBefore(six.minusSeconds(2));
    }

    /** Claim the local date in the player's profile before the first strike, even across game processes. */
    static boolean claim(Path profile, LocalDate today) {
        try {
            ProfileFiles.update(profile, "studio", "last-bells.txt", existing -> {
                if (existing.isPresent() && (existing.get().length != 10
                        || !LocalDate.parse(new String(existing.get(), US_ASCII)).isBefore(today))) {
                    throw new IOException("报时已经处理");
                }
                return today.toString().getBytes(US_ASCII);
            });
            return true;
        } catch (IOException | RuntimeException invalid) {
            return false;
        }
    }
}
