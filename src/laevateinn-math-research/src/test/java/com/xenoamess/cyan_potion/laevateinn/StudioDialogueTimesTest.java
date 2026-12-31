package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioDialogue.TurnTimes;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class StudioDialogueTimesTest {
    @TempDir Path home;

    private Path profile() { return home.resolve("profile"); }

    private ResearchSession open() throws Exception {
        var advisor = SyntheticAdvisor.open(home, profile(), 0);
        var room = new ResearchSession(home, profile(), false, advisor);
        room.accounts.refresh.close();
        var account = advisor.profiles().isEmpty() ? advisor.addAccount("本机测试") : advisor.profiles().getFirst().id();
        advisor.login(account);
        advisor.followPriority();
        room.chat.open(room);
        return room;
    }

    @Test void firstAnswerTimeSurvivesCompletionPreferenceChangesAndReopen() throws Exception {
        TurnTimes first, second;
        var pair = new Turn("解释一下", "这是一个例子。");
        try (var room = open()) {
            var dialogue = room.chat.dialogue;
            Instant before = Instant.now();
            Object ticket = dialogue.begin(room, pair.question());
            var sent = dialogue.times(0);
            assertFalse(sent.askedAt().isBefore(before) || sent.askedAt().isAfter(Instant.now()));
            assertNull(sent.answeredAt());
            dialogue.searchCompleted(ticket, true);
            dialogue.firstReply(new Object());
            assertEquals(sent, dialogue.times(0));
            Instant start = Instant.now();
            dialogue.firstReply(ticket);
            first = dialogue.times(0);
            assertEquals(sent.askedAt(), first.askedAt());
            assertFalse(first.answeredAt().isBefore(start) || first.answeredAt().isAfter(Instant.now()));
            dialogue.firstReply(ticket);
            assertTrue(dialogue.completed(room, ticket, pair.answer()));
            assertSame(first.answeredAt(), dialogue.times(0).answeredAt());

            Object next = dialogue.begin(room, pair.question());
            dialogue.firstReply(ticket);
            assertNull(dialogue.times(1).answeredAt());
            Instant finish = Instant.now();
            assertTrue(dialogue.completed(room, next, pair.answer()));
            second = dialogue.times(1);
            assertFalse(second.answeredAt().isBefore(finish) || second.answeredAt().isAfter(Instant.now()));
            dialogue.toggleSearch();
            assertEquals(List.of(pair, pair), dialogue.context());
        }
        try (var room = open()) {
            var dialogue = room.chat.dialogue;
            assertEquals(TurnTimes.UNKNOWN, dialogue.times(0));
            assertTrue(dialogue.select(dialogue.threads().getFirst().id()));
            assertEquals(first, dialogue.times(0));
            assertEquals(second, dialogue.times(1));
            assertEquals(TurnTimes.UNKNOWN, dialogue.times(2));
            assertEquals(List.of(pair, pair), dialogue.context());
            assertFalse(dialogue.needsConsent(room));
        }
    }

    @Test void continuingAnOldThreadDoesNotInventTimesOrLoseItsOpenedPages() throws Exception {
        var old = Instant.parse("2025-01-01T12:00:00Z");
        String page = "https://example.test/proof";
        var evidence = new StudioDialogue.Sources(List.of(page), true, Set.of(page));
        var legacy = new StudioChatArchive.Entry(old, old.plusSeconds(30), null, true, true,
                List.of(new Turn("原问题", "原回答")), List.of(evidence));
        ProfileFiles.updateChats(profile(), ignored -> StudioChatArchive.encode(List.of(legacy)));
        TurnTimes added;
        try (var room = open()) {
            var dialogue = room.chat.dialogue;
            assertTrue(dialogue.select(dialogue.threads().getFirst().id()));
            assertEquals(new TurnTimes(null, null), dialogue.times(0));
            assertTrue(dialogue.needsConsent(room));
            assertTrue(dialogue.completed(room, dialogue.begin(room, "再问"), "继续答"));
            added = dialogue.times(1);
            assertNotNull(added.askedAt());
            assertNotNull(added.answeredAt());
        }
        try (var room = open()) {
            var dialogue = room.chat.dialogue;
            assertTrue(dialogue.select(dialogue.threads().getFirst().id()));
            assertEquals(TurnTimes.UNKNOWN, dialogue.times(0));
            assertFalse(dialogue.needsConsent(room));
            assertEquals(Set.of(page), dialogue.openedPages(0));
            assertEquals(added, dialogue.times(1));
            assertTrue(dialogue.openedPages(1).isEmpty());
        }
    }

    @Test void cancelledBlankAndTemporaryTurnsLeaveNoArchivedTimes() throws Exception {
        try (var room = open()) {
            var dialogue = room.chat.dialogue;
            var stale = dialogue.begin(room, "取消");
            dialogue.firstReply(stale);
            dialogue.cancel();
            assertEquals(TurnTimes.UNKNOWN, dialogue.times(0));
            var blank = dialogue.begin(room, "没有回答");
            dialogue.firstReply(stale);
            assertNull(dialogue.times(0).answeredAt());
            assertFalse(dialogue.completed(room, blank, "  \n"));
            assertEquals(TurnTimes.UNKNOWN, dialogue.times(0));
            dialogue.toggleTemporary();
            assertTrue(dialogue.completed(room, dialogue.begin(room, "临时问题"), "临时回答"));
            assertNotNull(dialogue.times(0).answeredAt());
            dialogue.create();
            assertEquals(TurnTimes.UNKNOWN, dialogue.times(0));
        }
        assertTrue(ProfileFiles.readChats(profile()).isEmpty());
    }
}
