package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioDialogue.TurnTimes;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.IntFunction;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_END;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_HOME;

final class StudioChatActivityPageTest {
    private static final Turn TURN = new Turn("提问", "答复");
    private final StudioChatTranscript transcript = new StudioChatTranscript();
    private final StudioCanvas canvas = new StudioCanvas();

    StudioChatActivityPageTest() throws IOException {}

    private void draw(List<Turn> turns, String pending, IntFunction<TurnTimes> times, boolean activity) {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            canvas.g.setColor(Color.WHITE);
            canvas.g.fillRect(0, 0, canvas.frame.getWidth(), canvas.frame.getHeight());
            var details = new StudioChatTranscript.Details(i -> List.of("https://example.org"), _ -> false,
                    times, _ -> activity, null);
            transcript.paint(canvas, turns, pending, "", !pending.isEmpty(), "", details);
        } finally {
            canvas.g.dispose();
        }
    }

    private int[] column(int x) {
        return canvas.frame.getRGB(x, 220, 216, 32, null, 0, 216);
    }

    private StudioCanvas.Control activity(int index) {
        String id = "chat_activity_" + index;
        var control = canvas.find(id);
        assertNotNull(control);
        assertTrue(control.nativeOnly());
        assertEquals(1, canvas.controls.stream().filter(c -> c.id().equals(id)).count());
        var rect = new Rectangle(control.x(), control.y(), control.w(), control.h());
        assertEquals(id, canvas.hit((int) rect.getCenterX(), (int) rect.getCenterY()));
        assertTrue(canvas.controls.stream().filter(c -> !c.id().equals(id))
                .noneMatch(c -> rect.intersects(c.x(), c.y(), c.w(), c.h())));
        return control;
    }

    @Test void localDatesAndSecondsAppearInSeparateColumnsOnlyWhenRecorded() {
        var asked = LocalDateTime.of(2026, 12, 31, 23, 59, 57).atZone(ZoneId.systemDefault()).toInstant();
        var answer = asked.plusSeconds(5);
        assertEquals("2026-12-31 23:59:57", StudioChatPage.CLOCK.format(asked));
        assertEquals("2027-01-01 00:00:02", StudioChatPage.CLOCK.format(answer));
        draw(List.of(TURN), "", _ -> TurnTimes.UNKNOWN, false);
        var blank = column(198);
        assertTrue(Arrays.stream(blank).allMatch(pixel -> pixel == Color.WHITE.getRGB()));
        assertArrayEquals(blank, column(423));
        assertNull(canvas.find("chat_activity_0"));
        draw(List.of(), TURN.question(), i -> {
            assertEquals(0, i);
            return new TurnTimes(asked, null);
        }, false);
        var question = column(198);
        assertFalse(Arrays.equals(blank, question));
        assertArrayEquals(blank, column(423));
        draw(List.of(TURN), "", _ -> new TurnTimes(asked, answer), true);
        assertArrayEquals(question, column(198));
        var reply = column(423);
        assertFalse(Arrays.equals(blank, reply));
        activity(0);
        draw(List.of(TURN), "", _ -> new TurnTimes(null, answer), false);
        assertArrayEquals(blank, column(198));
        assertArrayEquals(reply, column(423));
        assertNull(canvas.find("chat_activity_0"));
    }

    @Test void activitiesScrollWithCompletedRepliesWithoutCoveringCopyOrSources() {
        var turns = Collections.nCopies(5, TURN);
        transcript.restore(0);
        draw(turns, "", _ -> TurnTimes.UNKNOWN, true);
        var first = activity(0);
        assertNotNull(canvas.find("chat_sources_0"));
        assertNotNull(canvas.find("chat_copy_0"));
        assertNull(canvas.find("chat_activity_4"));
        transcript.restore(first.y() - 145 + 1);
        draw(turns, "", _ -> TurnTimes.UNKNOWN, true);
        assertNull(canvas.find("chat_activity_0"));
        activity(1);
        transcript.bottom();
        draw(turns, "", _ -> TurnTimes.UNKNOWN, true);
        activity(4);
    }

    @Test void liveActivityRemainsAccessibleWhileReadingOlderMessagesAndMovesToTheCompletedRow(@TempDir Path home)
            throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, (id, browser) -> fail("No browser"));
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            advisor.login(advisor.addAccount("Synthetic"));
            assertTrue(advisor.followPriority());
            var chat = room.chat;
            chat.open(room);
            var dialogue = chat.dialogue;
            assertTrue(dialogue.completed(room, dialogue.begin(room, "旧提问"), "旧答复"));
            chat.question = "解释";
            var ticket = dialogue.begin(room, chat.question);
            var field = StudioChat.class.getDeclaredField("ticket");
            field.setAccessible(true);
            field.set(chat, ticket);
            var sent = StudioChat.class.getDeclaredField("sentAt");
            sent.setAccessible(true);
            sent.setLong(chat, System.nanoTime());
            chat.approved = new StudioChatTransport.Approval(StudioConsent.previewAccount(advisor.profiles()),
                    StudioExecution.Mode.CODEX, true, dialogue.current(), List.of(ChatDocument.text("a", "A")));
            var preview = chat.preview(ticket, Runnable::run, () -> {});
            canvas.paint(room);
            var asked = dialogue.times(1);
            assertNotNull(asked.askedAt());
            assertNull(asked.answeredAt());
            var before = canvas.frame.getRGB(409, 640, 288, 52, null, 0, 288);
            var stop = canvas.find("chat_stop");
            preview.attachmentPage(1, 1, 1, false);
            canvas.paint(room);
            assertNotNull(chat.readingProgress());
            assertFalse(Arrays.equals(before, canvas.frame.getRGB(409, 640, 288, 52, null, 0, 288)));
            var pinned = activity(1);
            assertTrue(pinned.y() >= 638);
            String longDetail = "查找本章开头\n" + "页码与图示".repeat(300);
            preview.chatActivity("定位章首", longDetail);
            canvas.paint(room);
            assertTrue(chat.activitySummary(1).endsWith(longDetail));
            assertEquals(pinned, activity(1));
            assertEquals(asked, dialogue.times(1));
            chat.press(room, pinned.id());
            canvas.paint(room);
            assertNotNull(canvas.find("chat_activity_back"));
            assertNull(canvas.find("chat_activity_latest"));
            chat.key(room, GLFW_KEY_HOME, 0);
            canvas.paint(room);
            assertNotNull(canvas.find("chat_activity_latest"));
            var first = canvas.frame.getRGB(197, 151, 608, 32, null, 0, 608);
            chat.scroll(-1);
            canvas.paint(room);
            assertFalse(Arrays.equals(first, canvas.frame.getRGB(197, 151, 608, 32, null, 0, 608)));
            chat.key(room, GLFW_KEY_END, 0);
            canvas.paint(room);
            assertNull(canvas.find("chat_activity_latest"));
            chat.press(room, "chat_activity_back");
            preview.accept("演算\n".repeat(60));
            var answered = dialogue.times(1);
            assertEquals(asked.askedAt(), answered.askedAt());
            assertNotNull(answered.answeredAt());
            canvas.paint(room);
            assertEquals(pinned, activity(1));
            chat.scroll(100);
            canvas.paint(room);
            assertNotNull(canvas.find("chat_bottom"));
            assertEquals(pinned, activity(1));
            assertEquals(stop, canvas.find("chat_stop"));
            assertTrue(chat.complete(room, ticket, "答复", List.of()));
            assertEquals(answered, dialogue.times(1));
            canvas.paint(room);
            assertTrue(activity(1).y() < 638);
            assertNull(canvas.find("chat_stop"));
            chat.press(room, "chat_activity_1");
            canvas.paint(room);
            assertNotNull(canvas.find("chat_activity_back"));
        }
    }
}
