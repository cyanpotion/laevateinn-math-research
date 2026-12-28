package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioChatMissingSourcesTest {
    private static final String PAGE = "https://arxiv.org/abs/2401.01234v2";
    @TempDir Path home;
    private ResearchSession room;

    @BeforeEach void open() throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, (id, browser) -> fail("No browser"));
        room = new ResearchSession(home, profile, false, advisor);
        advisor.login(advisor.addAccount("Synthetic"));
        assertTrue(advisor.followPriority());
        room.chat.open(room);
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    // Exercise the game's callbacks without starting a reader or sending the question.
    private Object begin(boolean allowed) throws Exception {
        var chat = room.chat;
        var ticket = chat.dialogue.begin(room, "Question");
        var field = StudioChat.class.getDeclaredField("ticket");
        field.setAccessible(true);
        field.set(chat, ticket);
        chat.approved = new StudioChatTransport.Approval(StudioConsent.previewAccount(room.advisor.profiles()),
                StudioExecution.Mode.CODEX, allowed);
        return ticket;
    }

    private int[] footer(StudioCanvas canvas) {
        canvas.paint(room);
        assertNull(canvas.find("chat_sources_0"));
        var copy = canvas.find("chat_copy_0");
        assertNotNull(copy);
        return canvas.frame.getRGB(copy.x() + copy.w() + 8, copy.y(), 250, copy.h(), null, 0, 250);
    }

    @Test void onlyACompletedSearchChangesTheLinklessFooterAndNeverReplayText() throws Exception {
        var chat = room.chat;
        var canvas = new StudioCanvas();
        var plain = begin(true);
        chat.complete(room, plain, "Answer", List.of());
        assertFalse(chat.dialogue.searched(0));
        int[] original = footer(canvas);
        chat.press(room, "chat_new");
        var searched = begin(true);
        var preview = chat.preview(searched, Runnable::run, () -> {});
        preview.activity(Phase.SEARCHED);
        preview.activity(Phase.GENERATING);
        preview.activity(Phase.COMPLETED);
        chat.complete(room, searched, "Answer", List.of());
        assertTrue(chat.dialogue.searched(0));
        assertFalse(Arrays.equals(original, footer(canvas)));
        assertEquals(List.of(new Turn("Question", "Answer")), chat.dialogue.turns());
        assertEquals(chat.dialogue.turns(), chat.dialogue.context());
        assertEquals("Question", chat.dialogue.threads().getFirst().title());
    }

    @Test void retryStaleCallbacksAndDisabledSearchCannotCreateNotices() throws Exception {
        var chat = room.chat;
        var first = begin(true);
        var stale = chat.preview(first, Runnable::run, () -> {});
        stale.activity(Phase.SEARCHED);
        stale.activity(Phase.RETRYING);
        chat.complete(room, first, "Retry answer", List.of());
        assertFalse(chat.dialogue.searched(0));
        var second = begin(true);
        stale.activity(Phase.SEARCHED);
        chat.preview(second, Runnable::run, () -> {}).activity(Phase.SEARCHING);
        chat.complete(room, second, "No completed search", List.of());
        assertFalse(chat.dialogue.searched(1));
        var third = begin(false);
        chat.preview(third, Runnable::run, () -> {}).activity(Phase.SEARCHED);
        chat.complete(room, third, "No search allowed", List.of(PAGE));
        assertFalse(chat.dialogue.searched(2));
        assertTrue(chat.dialogue.sources(2).isEmpty());
    }

    @Test void anEarlierAttemptOrAnotherTurnsEvidenceCannotUpgradeTheSameLink() throws Exception {
        var chat = room.chat;
        var first = begin(true);
        var preview = chat.preview(first, Runnable::run, () -> {});
        preview.chatOpenedPages(List.of(PAGE));
        preview.activity(Phase.RETRYING);
        chat.complete(room, first, "Citation after retry", List.of(PAGE));
        assertTrue(chat.dialogue.openedPages(0).isEmpty());
        var second = begin(true);
        preview.chatOpenedPages(List.of(PAGE));
        chat.preview(second, Runnable::run, () -> {}).chatOpenedPages(List.of("https://another.example.test/"));
        chat.complete(room, second, "Same citation", List.of(PAGE));
        assertTrue(chat.dialogue.openedPages(1).isEmpty());
        var third = begin(false);
        chat.preview(third, Runnable::run, () -> {}).chatOpenedPages(List.of(PAGE));
        chat.complete(room, third, "No search", List.of(PAGE));
        assertTrue(chat.dialogue.openedPages(2).isEmpty());
    }

    @Test void onlyPublicPagesGetButtonsAndNoticesStayWithTheirOriginalReply() throws Exception {
        var chat = room.chat;
        var dialogue = chat.dialogue;
        var first = begin(true);
        chat.preview(first, Runnable::run, () -> {}).activity(Phase.SEARCHED);
        chat.complete(room, first, "Answer", List.of("file:///private"));
        assertTrue(dialogue.sources(0).isEmpty());
        var next = begin(true);
        var preview = chat.preview(next, Runnable::run, () -> {});
        preview.activity(Phase.RETRYING);
        preview.activity(Phase.SEARCHED);
        chat.complete(room, next, "Answer", List.of("file:///private", PAGE, PAGE));
        assertEquals(List.of(PAGE), dialogue.sources(1));
        var canvas = new StudioCanvas();
        canvas.paint(room);
        assertNull(canvas.find("chat_sources_0"));
        assertNotNull(canvas.find("chat_sources_1"));
        int original = dialogue.current();
        chat.press(room, "chat_new");
        assertFalse(dialogue.searched(0));
        chat.press(room, "chat_pick_" + original);
        assertTrue(dialogue.searched(0));
        for (int i = 0; i < 40; i++)
            assertTrue(dialogue.completed(room, dialogue.begin(room, "Question"), "Answer"));
        assertEquals(42, dialogue.turns().size());
        assertTrue(dialogue.searched(0));
        assertTrue(dialogue.sources(0).isEmpty());
        assertTrue(dialogue.searched(1));
        assertEquals(List.of(PAGE), dialogue.sources(1));
        assertFalse(dialogue.searched(2));
        assertFalse(dialogue.searched(41));
    }
}
