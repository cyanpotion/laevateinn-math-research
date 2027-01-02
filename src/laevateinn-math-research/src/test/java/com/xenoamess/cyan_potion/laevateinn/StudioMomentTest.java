package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioMomentTest {
    @Test void birthdayAddsPiToTheStrawberryPageWithoutExtendingOrGatingTheCollection() {
        var ordinary = new HashSet<String>();
        for (int i = 0; i < 10; i++) ordinary.add(StudioMoment.next(LocalDate.EPOCH, i, 0).lines().findFirst().orElseThrow());
        for (var birthday : List.of(LocalDate.of(2024, 3, 14), LocalDate.of(2025, 3, 14))) {
            var today = new HashSet<String>();
            for (int i = 0; i < 10; i++) {
                String story = StudioMoment.next(birthday, i, 0);
                assertTrue(today.add(story.lines().findFirst().orElseThrow()));
                assertEquals(i == 0, story.contains("3.14159"));
                assertFalse(StudioMoment.next(birthday.minusDays(1), i, 0).contains("3.14159"));
                assertFalse(StudioMoment.next(birthday.plusDays(1), i, 0).contains("3.14159"));
            }
            assertEquals(ordinary, today);
            assertEquals(StudioMoment.next(birthday, 0, 0), StudioMoment.next(birthday, 10, 0));
            var endings = new HashSet<String>();
            for (int level : List.of(0, 3, 10, 30, 50)) {
                String[] page = StudioMoment.next(birthday, 0, level).split("\n\n");
                assertEquals("草莓那一角", page[0]);
                assertTrue(endings.add(page[2]));
            }
        }
    }

    @Test void bookmarkTurnsPagesAndReturnsToMore(@TempDir Path home) throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            press(session, "more");
            for (int i = 0; i < 2; i++) {
                var before = LocalDate.now();
                press(session, "moment");
                assertEquals("窗边书签", session.reportTitle);
                assertTrue(List.of(StudioMoment.next(before, i, 0), StudioMoment.next(LocalDate.now(), i, 0))
                        .contains(session.report));
                press(session, "report_close");
                assertEquals(ResearchSession.Screen.MORE, session.screen);
            }
        }
    }

    @Test void bothAnswersAreReplayableInEachLanguage(@TempDir Path home) throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            press(session, "more");
            for (var tag : List.of("en", "zh-CN")) {
                session.language.texts().setLanguage(tag);
                press(session, "moment");
                var titles = new HashSet<String>();
                for (int page = 0; page < 10; page++) {
                    if (page > 0) press(session, "moment_next");
                    String story = session.report;
                    assertTrue(titles.add(story.lines().findFirst().orElseThrow()));
                    assertFalse(story.matches("(?s).*bookmark[.][0-9]+[.].*"));
                    assertEquals(tag.equals("zh-CN"), story.codePoints().anyMatch(cp ->
                            Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN));
                    press(session, "moment_left");
                    press(session, "moment_again");
                    press(session, "moment_right");
                    assertEquals(story, session.report);
                    assertNull(session.run);
                }
                press(session, "report_close");
                assertNull(session.bookmark);
                assertEquals(ResearchSession.Screen.MORE, session.screen);
            }
        }
    }

    private static void press(ResearchSession session, String id) {
        assertTrue(session.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    @Test void rereadingAndTurningPagesUseOnlyTheRequestedDayAndIndex() {
        for (var date : List.of(LocalDate.of(2024, 2, 29), LocalDate.of(1969, 12, 31), LocalDate.of(2025, 12, 31))) {
            String first = StudioMoment.next(date, 0, 0);
            assertNotEquals(first, StudioMoment.next(date, 1, 0));
            assertEquals(first, StudioMoment.next(date.plusDays(1), -1, 0));
            assertEquals(first, StudioMoment.next(date, 0, 0));
        }
        assertDoesNotThrow(() -> StudioMoment.next(LocalDate.MIN, Integer.MIN_VALUE, 0));
        assertDoesNotThrow(() -> StudioMoment.next(LocalDate.MAX, Integer.MAX_VALUE, 50));
    }

    @Test void trustChangesOnlyTheClosingLineAndNeverUnlocksAnExtraPage() {
        var titles = new HashSet<String>();
        for (int i = 0; i < 10; i++) {
            String[] original = StudioMoment.next(LocalDate.EPOCH, i, 0).split("\n\n");
            assertEquals(3, original.length);
            assertTrue(titles.add(original[0]));
            var lines = new HashSet<String>();
            for (double threshold : List.of(0d, 3d, 10d, 30d, 50d)) {
                String story = StudioMoment.next(LocalDate.EPOCH, i, threshold);
                String[] parts = story.split("\n\n");
                assertEquals(original[0], parts[0]);
                assertEquals(original[1], parts[1]);
                assertTrue(lines.add(parts[2]));
                assertTrue(parts[2].startsWith("“") && parts[2].endsWith("”"));
                assertEquals(story, StudioMoment.next(LocalDate.EPOCH, i, threshold + .5));
            }
        }
        assertEquals(StudioMoment.next(LocalDate.EPOCH, 0, 0), StudioMoment.next(LocalDate.EPOCH, 10, 0));
    }

    @Test void birthdayDoesNotRepeatTheSameStoryOnReopeningOrTurningAtMidnight() {
        // Across enough leap and ordinary years to cover all ten offsets of the normal rotation.
        for (int year = 2018; year <= 2040; year++) {
            for (int day = 12; day <= 15; day++) {
                var date = LocalDate.of(year, 3, day);
                String first = StudioMoment.next(date, 0, 0).lines().findFirst().orElseThrow();
                String tomorrow = StudioMoment.next(date.plusDays(1), 0, 0).lines().findFirst().orElseThrow();
                assertNotEquals(first, tomorrow, date.toString());
                for (int page = 0; page < 10; page++) {
                    var current = StudioMoment.next(date, page, 50);
                    var following = StudioMoment.next(date.plusDays(1), page + 1, 50);
                    assertNotEquals(current.lines().findFirst(), following.lines().findFirst(), date.toString());
                }
            }
        }
    }

    @Test void repaintingTheWindowDoesNotTurnPagesWithoutARequest(@TempDir Path home) throws IOException {
        var profile = home.resolve("profile");
        StudioRoomOptions.save(profile, "触碰=关\n动态光照=关\n按时问候=关");
        try (var session = new ResearchSession(home, profile, false)) {
            press(session, "more");
            session.render();
            session.render();
            assertEquals(0, session.moment);
            press(session, "moment");
            assertEquals(1, session.moment);
            assertEquals(ResearchSession.Screen.REPORT, session.screen);
            press(session, "report_close");
            assertEquals(1, session.moment);
            assertFalse(session.options.greetings());
            assertFalse(session.options.touch());
        }
    }

    @Test void invalidAffectionCannotSelectALaterLine() {
        for (double value : List.of(-1d, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertEquals(StudioMoment.next(LocalDate.EPOCH, 4, 0), StudioMoment.next(LocalDate.EPOCH, 4, value));
        }
    }
}
