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
    private boolean listening;

    boolean crossing(LocalDateTime now, boolean audible) {
        var previous = last;
        boolean heard = listening;
        last = now;
        listening = audible;
        if (!audible || !heard || previous == null || now.getHour() != 18 || now.getMinute() != 0
                || now.getSecond() > 1) return false;
        var six = now.toLocalDate().atTime(SIX);
        return previous.isBefore(six) && !previous.isBefore(six.minusSeconds(2));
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
