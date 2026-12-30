package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioDialogueSearchTest {
    private static final List<String> LINKS = List.of("https://example.test/first", "https://example.test/second");
    private final StudioDialogue dialogue = new StudioDialogue();
    @TempDir Path home;
    private ResearchSession room;

    @BeforeEach void open() throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, (id, browser) -> fail("No browser"));
        room = new ResearchSession(home, profile, false, advisor);
        advisor.login(advisor.addAccount("First"));
        assertTrue(advisor.followPriority());
        dialogue.sync(room);
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    @Test void referencesAreImmutableAndNeverEnterReplayOrHistoryTitles() {
        var links = new ArrayList<>(LINKS);
        var ticket = dialogue.begin(room, "Question");
        dialogue.toggleSearch();
        assertTrue(dialogue.completed(room, ticket, "Answer", links));
        links.clear();
        assertFalse(dialogue.completed(room, ticket, "Duplicate", List.of()));
        assertEquals(LINKS, dialogue.sources(0));
        assertThrows(UnsupportedOperationException.class, () -> dialogue.sources(0).clear());
        assertTrue(dialogue.completed(room, dialogue.begin(room, "Follow up"), "Another answer"));
        assertTrue(dialogue.sources(1).isEmpty());
        assertEquals("Question", dialogue.threads().getFirst().title());
        assertEquals(List.of(new Turn("Question", "Answer"), new Turn("Follow up", "Another answer")), dialogue.turns());
        assertEquals(dialogue.turns(), dialogue.context());

        dialogue.toggleSearch();
        assertTrue(dialogue.completed(room, dialogue.begin(room, "Long reply"), "a".repeat(4097), LINKS));
        assertEquals(dialogue.turns(), dialogue.context());
        assertEquals(LINKS, dialogue.sources(2));
    }

    @Test void duplicateQuestionsKeepTheirOwnSourcesThroughoutALongConversation() {
        for (int i = 0; i < 40; i++) {
            var ticket = dialogue.begin(room, "Same question");
            if (i % 5 == 0) assertTrue(dialogue.completed(room, ticket, "Same answer"));
            else assertTrue(dialogue.completed(room, ticket, "Same answer", List.of("source " + i)));
        }
        assertEquals(40, dialogue.turns().size());
        assertEquals(40, dialogue.context().size());
        for (int i = 0; i < 40; i++) {
            assertEquals(i % 5 == 0 ? List.of() : List.of("source " + i), dialogue.sources(i));
        }
        assertTrue(dialogue.sources(-1).isEmpty());
        assertTrue(dialogue.sources(40).isEmpty());
    }

    @Test void preferencesAndReferencesStayWithTheirConversation() {
        assertTrue(dialogue.autoSearch());
        int first = dialogue.current();
        assertTrue(dialogue.completed(room, dialogue.begin(room, "First"), "Answer", LINKS));
        dialogue.toggleSearch();
        dialogue.draft("First draft");
        var late = dialogue.begin(room, "Pending");
        int second = dialogue.create();
        assertTrue(dialogue.autoSearch());
        assertTrue(dialogue.sources(0).isEmpty());
        dialogue.draft("Second draft");
        assertTrue(dialogue.completed(room, late, "Late", LINKS));
        assertEquals(second, dialogue.current());
        assertTrue(dialogue.sources(1).isEmpty());
        assertTrue(dialogue.select(first));
        assertFalse(dialogue.autoSearch());
        assertTrue(dialogue.includeHistory());
        assertEquals("First draft", dialogue.draft());
        assertEquals(LINKS, dialogue.sources(0));
        assertEquals(LINKS, dialogue.sources(1));
        dialogue.remove();
        assertEquals(second, dialogue.current());
        assertEquals("Second draft", dialogue.draft());
        assertTrue(dialogue.autoSearch());
        assertTrue(dialogue.sources(0).isEmpty());
        dialogue.toggleSearch();
        dialogue.clear();
        assertTrue(dialogue.autoSearch());
        assertFalse(dialogue.hasPrivateContent());
    }

    @Test void changedGrantsAndCancelledRequestsCannotAttachLateReferences() throws Exception {
        assertTrue(dialogue.completed(room, dialogue.begin(room, "First"), "Answer", LINKS));
        var stale = dialogue.begin(room, "Next");
        var other = room.advisor.addAccount("Second");
        room.advisor.login(other);
        room.advisor.moveAccount(other, 0);
        assertTrue(room.advisor.followPriority());
        assertFalse(dialogue.completed(room, stale, "Late", LINKS));
        assertTrue(dialogue.needsConsent(room));

        dialogue.toggleHistory();
        var cancelled = dialogue.begin(room, "Next");
        dialogue.cancel();
        var retry = dialogue.begin(room, "Next");
        assertFalse(dialogue.completed(room, cancelled, "Late", LINKS));
        assertFalse(dialogue.completed(room, retry, " ", LINKS));
        assertTrue(dialogue.completed(room, dialogue.begin(room, "Next"), "Second answer", List.of("new source")));
        dialogue.toggleHistory();
        assertTrue(dialogue.needsConsent(room));

        var oldGrant = dialogue.begin(room, "Last");
        room.advisor.logout(other);
        room.advisor.login(other);
        assertTrue(room.advisor.followPriority());
        assertFalse(dialogue.completed(room, oldGrant, "Revoked", LINKS));
        assertTrue(dialogue.needsConsent(room));
        assertEquals(2, dialogue.turns().size());
        assertEquals(LINKS, dialogue.sources(0));
        assertEquals(List.of("new source"), dialogue.sources(1));
        assertTrue(dialogue.sources(2).isEmpty());
    }
}
