package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioRoomOptions.Season;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StudioCalendarRolloverTest {
    @Test void birthdaySlipIsReadOnlyAndFollowsTheLocalDate(@TempDir Path profile) throws IOException {
        var day = LocalDate.of(2028, 3, 14);
        assertFalse(StudioCalendar.report(profile, day.minusDays(1)).contains("生日"));
        String report = StudioCalendar.report(profile, day);
        assertTrue(report.contains("π") && report.contains("莱雯婷的生日") && report.contains("私人信箱"));
        assertTrue(report.contains("待办 0 项"));
        assertFalse(StudioCalendar.template(profile, day).contains("生日"));
        assertFalse(StudioCalendar.report(profile, day.plusDays(1)).contains("生日"));
        assertEquals(report, StudioCalendar.report(profile, day));
        assertTrue(StudioCalendar.report(profile, day.plusYears(1)).contains("生日"));
        assertFalse(Files.exists(profile.resolve("calendar.txt")));
        assertFalse(Files.exists(profile.resolve("studio/post.json")));
    }

    @Test void rollingBackAcrossLeapDayDoesNotResumeAnExpiredPreview() {
        var leap = LocalDate.of(2028, 2, 29);
        for (var hemisphere : List.of(Season.AUTO, Season.SOUTH)) {
            var room = new StudioRoomOptions(true, true, true, null, null, 28, true, hemisphere, false);
            var before = room.seasonFor(leap);
            var after = room.seasonFor(leap.plusDays(1));
            var tour = new StudioSeasons.Tour();
            tour.advance(before);
            assertEquals(after, tour.view(before));
            assertEquals(after, tour.view(after));
            assertFalse(tour.touring(after));
            assertEquals(before, tour.view(before));
            assertFalse(tour.touring(before));
            tour.advance(before);
            assertEquals(after, tour.view(before));
        }
    }

    @Test void unmutingAndRollingBackCannotReplayAMissedEveningButTomorrowStillRings() {
        var six = LocalDateTime.of(2028, 12, 31, 18, 0);
        var bells = new StudioBells();
        assertFalse(bells.crossing(six.minusSeconds(1), true));
        assertFalse(bells.crossing(six, false));
        assertFalse(bells.crossing(six.plusSeconds(1), true));
        assertFalse(bells.crossing(six.minusSeconds(1), true));
        assertFalse(bells.crossing(six, true));
        var next = six.plusDays(1);
        assertFalse(bells.crossing(next.minusSeconds(1), true));
        assertTrue(bells.crossing(next, true));
    }
}
