package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudioPostTest {
    private static final LocalDate ORDINARY = LocalDate.of(2028, 2, 29);
    private static final LocalDate BIRTHDAY = LocalDate.of(2028, 3, 14);

    @Test void milestonesOnlyAppendUnlockedLettersAndNeverInferPaperCounts() {
        var opened = StudioPost.letters(ORDINARY, 0);
        assertEquals(1, opened.size());
        assertTrue(opened.getFirst().contains("我是莱雯婷"));
        for (double point : new double[]{3, 10, 30, 50}) {
            assertEquals(opened, StudioPost.letters(ORDINARY, Math.nextDown(point)));
            var more = StudioPost.letters(ORDINARY, point);
            assertEquals(opened.size() + 1, more.size());
            assertEquals(opened, more.subList(0, opened.size()));
            assertFalse(opened.toString().contains(more.getLast().lines().findFirst().orElseThrow()));
            opened = more;
        }
        assertEquals(opened, StudioPost.letters(ORDINARY.plusYears(1), 500));
        assertThrows(UnsupportedOperationException.class, () -> StudioPost.letters(ORDINARY, 0).clear());
    }

    @Test void birthdayCardWorksBeforeAnyPapersAndIsStableByLocalYear() {
        var initial = StudioPost.letters(ORDINARY, 0);
        assertEquals(initial, StudioPost.letters(BIRTHDAY.minusDays(1), 0));
        assertEquals(initial, StudioPost.letters(BIRTHDAY.plusDays(1), 0));
        var letters = StudioPost.letters(BIRTHDAY, 0);
        assertEquals(2, letters.size());
        assertEquals(initial.getFirst(), letters.getFirst());
        var card = letters.getLast();
        assertTrue(card.startsWith("蛋糕旁的小纸签 · 2028 年 3 月 14 日"));
        assertEquals(card, StudioPost.letters(BIRTHDAY, 50).getLast());
        assertEquals(card.replace("2028", "2029"), StudioPost.letters(BIRTHDAY.plusYears(1), 10).getLast());
    }

    @Test void eachEnvelopeHasADistinctTitleReadableBodyAndSignature() {
        var titles = new HashSet<String>();
        for (String letter : StudioPost.letters(BIRTHDAY, 50)) {
            var parts = letter.split("\n\n");
            assertEquals(3, parts.length);
            assertFalse(parts[0].isBlank());
            assertTrue(titles.add(parts[0]));
            long size = parts[1].codePoints().filter(i -> !Character.isWhitespace(i)).count();
            assertTrue(size >= 160 && size <= 260, () -> parts[0] + " " + size);
            assertEquals("Lævateinn", parts[2]);
        }
    }

    @Test void originalLettersKeepDeliveryDateAndSurviveProfileMoves(@TempDir Path home) throws IOException {
        Path profile = home.resolve("first");
        var letters = StudioPost.letters(profile, ORDINARY, 10);
        assertEquals(3, letters.size());
        for (String item : letters) assertTrue(item.lines().findFirst().orElseThrow().contains("2028-02-29"));
        Path moved = Files.move(profile, home.resolve("moved"));
        Path file = moved.resolve("studio/post.json");
        // Simulate reading originals from a previous release after its templates were updated.
        Files.writeString(file, Files.readString(file).replace("我是莱雯婷", "午安，我是莱雯婷"));
        var then = Files.setLastModifiedTime(file, FileTime.fromMillis(1_700_000_000_000L));
        var stamp = Files.getLastModifiedTime(then);
        var reopened = StudioPost.letters(moved, ORDINARY.plusDays(1), 0);
        assertEquals(letters.size(), reopened.size());
        assertEquals(letters.getFirst().replace("我是莱雯婷", "午安，我是莱雯婷"), reopened.getFirst());
        assertEquals(stamp, Files.getLastModifiedTime(file));
        assertEquals(1, StudioPost.letters(home.resolve("another"), ORDINARY, 0).size());
    }

    @Test void missedBirthdayArrivesOnceAndSubsequentCardsFollowThePlayer(@TempDir Path profile) throws IOException {
        var first = StudioPost.letters(profile, BIRTHDAY.minusDays(1), 0);
        var missed = StudioPost.letters(profile, BIRTHDAY.plusDays(2), 0);
        assertEquals(first.size() + 1, missed.size());
        assertTrue(missed.getLast().startsWith("蛋糕旁的小纸签 · 2028 年"));
        assertEquals(missed, StudioPost.letters(profile, BIRTHDAY, 0));
        var later = StudioPost.letters(profile, BIRTHDAY.plusYears(4), 0);
        assertEquals(missed.size() + 2, later.size());
        assertEquals(missed, later.subList(0, missed.size()));
        assertTrue(later.get(missed.size()).startsWith("跨年的那一行 · 2032 年"));
        assertTrue(later.getLast().startsWith("糖霜上的两条路 · 2032 年"));
        assertEquals(later, StudioPost.letters(profile, BIRTHDAY.plusYears(1), 0));
        assertEquals(later, StudioPost.letters(profile, BIRTHDAY.plusYears(4).plusDays(1), 0));
        var third = StudioPost.letters(profile, BIRTHDAY.plusYears(5), 0);
        assertTrue(third.getLast().startsWith("草莓书签 · 2033 年"));
        assertEquals(1, StudioPost.letters(profile.resolve("unrelated"),
                BIRTHDAY.plusDays(1), 0).size());
    }

    @Test void newYearNoteUsesNoResearchHistoryAndCannotRepeatOnClockRollback(@TempDir Path profile) throws IOException {
        var day = LocalDate.of(2028, 1, 1);
        var ordinary = StudioPost.letters(profile, day.minusDays(1), 0);
        var letters = StudioPost.letters(profile, day.plusDays(4), 0);
        assertEquals(ordinary.size() + 1, letters.size());
        String note = letters.getLast();
        assertTrue(note.startsWith("跨年的那一行 · 2028 年 1 月 1 日"));
        assertFalse(note.contains("发表"));
        assertFalse(note.contains("录用"));
        assertEquals(letters, StudioPost.letters(profile, day.minusDays(1), 0));
        assertEquals(letters, StudioPost.letters(profile, day, 0));
    }

    @Test void sameDayConcurrentReadersDeliverOneCopyAndPreserveBadData(@TempDir Path profile) throws Exception {
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> StudioPost.letters(profile, BIRTHDAY, 50));
            var second = workers.submit(() -> StudioPost.letters(profile, BIRTHDAY, 50));
            assertEquals(6, first.get().size());
            assertEquals(first.get(), second.get());
        }
        Path file = profile.resolve("studio/post.json");
        Files.writeString(file, "private unavailable");
        var failure = assertThrows(IOException.class, () -> StudioPost.letters(profile, BIRTHDAY.plusYears(1), 50));
        assertFalse(failure.getMessage().contains("private"));
        assertEquals("private unavailable", Files.readString(file));
    }

    @Test void menuReopensThePlayersInboxAndPagesWithoutChangingTheResearchShelf(@TempDir Path home)
            throws IOException {
        var profile = home.resolve("profile");
        var stored = StudioPost.letters(profile, LocalDate.now(), 3);
        try (var session = new ResearchSession(home, profile, false)) {
            for (String id : new String[]{"daily", "post", "post_next"}) {
                session.execute("press", JsonNodeFactory.instance.objectNode().put("id", id));
            }
            assertEquals("POST", session.state().path("screen").asText());
            assertEquals(1, session.postPage);
            assertEquals(stored.get(1), session.letters.get(1));
            assertEquals(0, session.state().path("papers").asInt());
            assertFalse(session.state().toString().contains("糖包"));
        }
    }

    @Test void interruptedLocalWriteKeepsPriorLettersAndRetriesOnlyUnlockedEvents(@TempDir Path profile)
            throws IOException {
        var before = StudioPost.letters(profile, BIRTHDAY.minusDays(2), 0);
        Path studio = profile.resolve("studio");
        Path file = studio.resolve("post.json");
        var committed = Files.readString(file);
        // A partial temporary record is never a committed delivery, even when it claims a later tier.
        Files.writeString(studio.resolve(".profile-abandoned.tmp"), committed.replace("letter-0", "letter-50"));
        try (var lockFile = FileChannel.open(studio.resolve(".profile.lock"), StandardOpenOption.WRITE);
                var lock = lockFile.lock()) {
            assertTrue(lock.isValid());
            assertThrows(IOException.class, () -> StudioPost.letters(profile, BIRTHDAY, 3));
            assertEquals(committed, Files.readString(file));
            assertEquals(before, StudioPost.letters(profile, BIRTHDAY.minusDays(1), 0));
        }

        var recovered = StudioPost.letters(profile, BIRTHDAY.plusDays(1), 3);
        assertEquals(3, recovered.size());
        assertEquals(before.getFirst(), recovered.getFirst());
        assertTrue(recovered.get(1).startsWith("请把糖包"));
        assertTrue(recovered.get(2).startsWith("蛋糕旁"));
        assertFalse(Files.readString(file).contains("letter-10"));
        assertEquals(recovered, StudioPost.letters(profile, BIRTHDAY.plusDays(2), 3));
        var more = StudioPost.letters(profile, BIRTHDAY.plusDays(3), 10);
        assertEquals(4, more.size());
        assertEquals(recovered, more.subList(0, recovered.size()));
        assertTrue(more.getLast().startsWith("左边一张"));
    }

    @Test void aRecoveredSameDayPrefixDoesNotSuppressTheMissingBirthday(@TempDir Path profile)
            throws IOException {
        StudioPost.letters(profile, BIRTHDAY.minusDays(1), 0);
        var file = profile.resolve("studio/post.json");
        // A restored mailbox may end on an ordinary letter delivered on the event day.
        Files.writeString(file, Files.readString(file).replace(BIRTHDAY.minusDays(1).toString(), BIRTHDAY.toString()));
        var resumed = StudioPost.letters(profile, BIRTHDAY.plusDays(1), 0);
        assertEquals(2, resumed.size());
        assertTrue(resumed.getLast().startsWith("蛋糕旁"));
        assertEquals(resumed, StudioPost.letters(profile, BIRTHDAY.plusDays(2), 0));
    }

    @Test void outOfOrderOrNonCanonicalEventsDoNotSuppressOrExposeLaterLetters(@TempDir Path profile)
            throws IOException {
        StudioPost.letters(profile, BIRTHDAY, 3);
        var file = profile.resolve("studio/post.json");
        String saved = Files.readString(file);
        for (String invalid : new String[]{"letter-50", "letter-03", "letter-999", "birthday-2035", "year-2035"}) {
            var changed = saved.replace("letter-3", invalid);
            Files.writeString(file, changed);
            assertThrows(IOException.class, () -> StudioPost.letters(profile, BIRTHDAY.plusDays(1), 3), invalid);
            assertEquals(changed, Files.readString(file));
        }
    }

    @Test void malformedAffectionDoesNotRevealLaterLetters() {
        for (double score : new double[]{-1, Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY}) {
            assertEquals(StudioPost.letters(ORDINARY, 0), StudioPost.letters(ORDINARY, score));
        }
    }
}
