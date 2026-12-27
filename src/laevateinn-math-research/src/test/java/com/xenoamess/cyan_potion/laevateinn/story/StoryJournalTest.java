package com.xenoamess.cyan_potion.laevateinn.story;

import com.xenoamess.cyan_potion.laevateinn.career.Career;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class StoryJournalTest {
    @TempDir Path profile;
    private Path file() { return profile.resolve("story/notebook.json"); }

    private StoryJournal session(int day) {
        var clock = Clock.fixed(LocalDate.of(2026, 1, 1).plusDays(day).atStartOfDay().toInstant(ZoneOffset.UTC),
                ZoneOffset.UTC);
        return new StoryJournal(profile, clock, new Random() {
            @Override public int nextInt(int bound) { return 0; }
        });
    }

    private static Career.Summary career(int papers, int reviews) {
        var completed = IntStream.range(0, papers).mapToObj(n ->
                new Career.Completion("paper" + n, "target" + n, 1, "2026-01-01", Set.of())).toList();
        var open = IntStream.range(0, reviews).mapToObj(i -> "review" + i).collect(Collectors.toSet());
        return new Career.Summary(completed, open, "", Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
    }

    private static void readToLast(StoryJournal journal) throws IOException {
        while (!journal.last()) {
            if (journal.line().choices().isEmpty()) journal.next();
            else journal.choose(0);
        }
    }

    private static void skip(StoryJournal journal, int index) throws IOException {
        journal.begin(index);
        journal.finish(true);
    }

    @Test void trueCareerMilestonesAreSequentialAndSeparateFromTheHundredPaperGate() throws IOException {
        var journal = session(0);
        journal.open(0, 0, false);
        assertTrue(journal.available(0));
        assertThrows(IllegalStateException.class, () -> journal.begin(1));
        skip(journal, 0);
        skip(journal, 1);
        for (int index : new int[]{2, 3, 4, 6}) {
            int boundary = StoryBook.chapters().get(index).threshold();
            var before = career(boundary - 1, 3);
            journal.open(before.affection(), before.completed(), false);
            assertFalse(journal.available(index));
            var at = career(boundary - 1, 4);
            journal.open(at.affection(), at.completed(), false);
            assertTrue(journal.available(index));
            skip(journal, index);
            if (index == 4) skip(journal, 5);
        }
        var high = career(99, 100);
        journal.open(high.affection(), high.completed(), false);
        assertFalse(journal.available(7));
        var hundred = career(100, 0);
        journal.open(hundred.affection(), hundred.completed(), false);
        assertFalse(journal.available(8));
        skip(journal, 7);
        assertTrue(journal.available(8));
        assertFalse(journal.ended());
        journal.begin(8);
        readToLast(journal);
        assertFalse(journal.ended());
        journal.finish(false);
        String recorded = Files.readString(file());
        assertTrue(recorded.contains("bookmarks") && recorded.contains("ending"));
        var reopened = session(8);
        reopened.open(100, 100, false);
        assertTrue(reopened.ended());
        skip(reopened, 8);
        skip(reopened, 0);
        assertEquals(recorded, Files.readString(file()));
        assertEquals(100, reopened.papers());
        assertEquals(100, reopened.affection());
    }

    @Test void lowerCareerSnapshotAllowsReplaysButNeverUnlocksANewChapter() throws IOException {
        var journal = session(0);
        journal.open(100, 100, false);
        int ending = StoryBook.chapters().size() - 1;
        for (int i = 0; i < ending; i++) skip(journal, i);
        String before = Files.readString(file());

        var reopened = session(1);
        reopened.open(0, 0, false);
        for (int i = 0; i < ending; i++) {
            assertTrue(reopened.available(i));
            skip(reopened, i);
        }
        assertFalse(reopened.ended());
        assertThrows(IllegalStateException.class, () -> reopened.begin(ending));
        assertEquals(before, Files.readString(file()));

        reopened.open(100, 100, false);
        skip(reopened, ending);
        String complete = Files.readString(file());
        reopened.open(0, 0, false);
        assertTrue(reopened.ended());
        reopened.begin(ending);
        readToLast(reopened);
        reopened.finish(false);
        assertEquals(complete, Files.readString(file()));
    }

    @Test void failedReopenCannotExposePreviousInvitationsOrProgress() throws IOException {
        var journal = session(0);
        journal.open(100, 100, true);
        var invitation = journal.invitation();
        assertNotNull(invitation);
        skip(journal, 0);
        String saved = Files.readString(file());
        Files.writeString(file(), "{}");
        assertThrows(IOException.class, () -> journal.open(100, 100, true));
        assertNull(journal.invitation());
        assertThrows(IllegalStateException.class, () -> journal.beginMoment(invitation));
        assertFalse(journal.read(0));
        assertFalse(journal.available(1));
        assertEquals("{}", Files.readString(file()));

        Files.writeString(file(), saved);
        journal.open(100, 100, true);
        assertTrue(journal.read(0));
        assertNull(journal.invitation());
    }

    @Test void aChoiceReplySurvivesClosingAndReplayNeverMovesAnotherBookmark() throws IOException {
        var journal = session(0);
        journal.open(30, 30, false);
        skip(journal, 0);
        journal.begin(1);
        while (journal.line().choices().isEmpty()) journal.next();
        var answer = journal.line().choices().getLast();
        assertThrows(IllegalStateException.class, journal::next);
        journal.choose(journal.line().choices().size() - 1);
        journal.close();
        String saved = Files.readString(file());
        assertFalse(saved.contains(answer.reply()));
        var reopened = session(1);
        reopened.open(30, 30, false);
        assertTrue(reopened.bookmarked(1));
        reopened.begin(0);
        readToLast(reopened);
        reopened.finish(false);
        assertEquals(saved, Files.readString(file()));
        reopened.begin(1);
        assertTrue(reopened.replying());
        assertEquals(answer.reply(), reopened.line().text());
        reopened.next();
        assertFalse(reopened.replying());
    }

    @Test void rareInvitationsHonorQuietSessionsAndOnlyExplicitlyKeptScenesCanBeReplayed() throws IOException {
        var quiet = session(0);
        quiet.open(10, 10, false);
        assertNull(quiet.invitation());
        assertFalse(Files.exists(file()));
        var first = session(0);
        first.open(10, 10, true);
        var sugar = first.invitation();
        assertNotNull(sugar);
        first.beginMoment(sugar);
        first.finish(true);
        assertFalse(first.kept(sugar));
        first.open(10, 10, true);
        assertNull(first.invitation());
        assertThrows(IllegalStateException.class, () -> first.beginMoment(sugar));
        var early = session(6);
        early.open(10, 10, true);
        assertNull(early.invitation());
        var due = session(7);
        due.open(10, 10, true);
        due.beginMoment(due.invitation());
        readToLast(due);
        due.keep();
        assertTrue(due.kept(sugar));
        var reread = session(8);
        reread.open(10, 10, false);
        reread.beginMoment(sugar);
        assertEquals(0, reread.page());
        assertFalse(reread.read(0));
    }

    @Test void staleOrDamagedRecordsCannotReplaceAValidBookmarkOrUnlockTheEnding() throws IOException {
        var left = session(0);
        var right = session(0);
        left.open(100, 100, false);
        right.open(100, 100, false);
        left.begin(0);
        skip(right, 0);
        String current = Files.readString(file());
        assertThrows(IOException.class, left::next);
        assertEquals(0, left.page());
        assertEquals(current, Files.readString(file()));
        for (String broken : new String[]{current.replace("clean", "ending"), current + current,
                current.replace("\"page\":0", "\"page\":999"), "{}"}) {
            Files.writeString(file(), broken);
            assertThrows(IOException.class, () -> session(1).open(100, 100, false));
            assertEquals(broken, Files.readString(file()));
        }
    }

    @Test void starExperimentCountsUnorderedDistinctPairsAndOrderedDrawsWithReplacement() {
        var pairs = PathSlips.outcomes(false);
        var draws = PathSlips.outcomes(true);
        assertEquals(15, Set.copyOf(pairs).size());
        assertEquals(12, pairs.stream().filter(p -> p.sharedEdges() == 1).count());
        assertEquals(3, pairs.stream().filter(p -> p.sharedEdges() == 0).count());
        assertEquals(36, Set.copyOf(draws).size());
        assertEquals(30, draws.stream().filter(p -> p.sharedEdges() > 0).count());
        assertEquals(6, draws.stream().filter(p -> p.sharedEdges() == 2).count());
    }
}
