package com.xenoamess.cyan_potion.laevateinn;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;

import static com.xenoamess.cyan_potion.laevateinn.StudioHour.greeting;
import static org.junit.jupiter.api.Assertions.*;

final class StudioHourTest {
    @Test void birthdayIsHerLocalCalendarDayEvenWithoutAPaper() {
        for (int year : List.of(2028, 2029)) {
            var start = LocalDateTime.of(year, 3, 14, 0, 0);
            assertTrue(greeting(start, 0).contains("我的生日"));
            assertTrue(greeting(start, 0).contains("圆周率日"));
            assertTrue(greeting(start.plusDays(1).minusNanos(1), 50).contains("草莓"));
            assertFalse(greeting(start.minusNanos(1), 0).contains("生日"));
            assertFalse(greeting(start.plusDays(1), 50).contains("生日"));
        }
    }

    @Test void changesOnlyAtLocalDaypartAndSeasonBoundaries() {
        var now = LocalDateTime.of(2028, 2, 29, 0, 0);
        for (int hour = 0; hour < 24; hour++) {
            String line = greeting(now.withHour(hour), 0);
            assertTrue(line.startsWith(switch (hour) {
                case 5, 6, 7, 8, 9, 10 -> "早上好";
                case 11, 12 -> "午安";
                case 13, 14, 15, 16 -> "下午好";
                case 17, 18, 19, 20, 21 -> "晚上好";
                default -> "夜深了";
            }));
            assertEquals(line, greeting(now.withHour(hour).withMinute(59), 0));
        }
        for (int month = 1; month <= 12; month++) {
            String line = greeting(now.withMonth(month), 0);
            assertTrue(line.contains(switch (month) {
                case 3, 4, 5 -> "新芽";
                case 6, 7, 8 -> "薄荷";
                case 9, 10, 11 -> "金叶";
                default -> "杯子";
            }));
        }
    }

    @Test void fractionalProgressNeverRoundsUpAndAllLocalLinesStayShort() {
        var first = LocalDateTime.of(2028, 1, 1, 9, 0);
        for (int season = 0; season < 4; season++) {
            var day = first.plusMonths(3L * season);
            var lines = new HashSet<String>();
            for (int level : List.of(0, 3, 10, 30, 50)) {
                String line = greeting(day, level);
                assertTrue(line.length() <= 26 && !line.contains("\n"));
                assertTrue(lines.add(line));
                if (level > 0) assertEquals(greeting(day, level - 1), greeting(day, level - 0.25));
            }
            assertEquals(greeting(day, 0), greeting(day, Double.NaN));
            assertEquals(greeting(day, 50), greeting(day, 100));
        }
    }
}
