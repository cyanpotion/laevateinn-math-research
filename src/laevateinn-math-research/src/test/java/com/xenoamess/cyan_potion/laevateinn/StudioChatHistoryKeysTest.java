package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

class StudioChatHistoryKeysTest {
    private final StudioDialogue dialogue = new StudioDialogue();
    private final StudioChatHistoryKeys keys = new StudioChatHistoryKeys();

    @Test void arrowsFollowDisplayOrderWithoutSwitchingConversations() {
        int oldest = dialogue.current();
        int middle = dialogue.create();
        dialogue.draft("先保留这个问题");
        int newest = dialogue.create();
        assertTrue(dialogue.select(middle));
        assertEquals(middle, keys.focused(dialogue));
        moveTo(GLFW_KEY_UP, newest);
        moveTo(GLFW_KEY_UP, newest);
        moveTo(GLFW_KEY_DOWN, middle);
        moveTo(GLFW_KEY_DOWN, oldest);
        moveTo(GLFW_KEY_DOWN, oldest);
        assertEquals(middle, dialogue.current());
        assertEquals("先保留这个问题", dialogue.draft());
        keys.reset();
        assertEquals(middle, keys.focused(dialogue));
    }

    @Test void firstAndLastStayInBoundsForOneRowAndAFullList() {
        int oldest = dialogue.current();
        for (int key : new int[]{GLFW_KEY_HOME, GLFW_KEY_END, GLFW_KEY_UP, GLFW_KEY_DOWN}) {
            moveTo(key, oldest);
        }
        for (int i = 1; i < dialogue.limit(); i++) dialogue.create();
        int newest = dialogue.current();
        moveTo(GLFW_KEY_HOME, newest);
        moveTo(GLFW_KEY_UP, newest);
        moveTo(GLFW_KEY_END, oldest);
        moveTo(GLFW_KEY_DOWN, oldest);
    }

    @Test void removedOrClearedFocusFallsBackToTheActiveThread() {
        int oldest = dialogue.current();
        int middle = dialogue.create();
        int newest = dialogue.create();
        moveTo(GLFW_KEY_DOWN, middle);
        assertTrue(dialogue.select(middle));
        dialogue.remove();
        assertEquals(oldest, keys.focused(dialogue));
        moveTo(GLFW_KEY_UP, newest);
        dialogue.clear();
        assertEquals(dialogue.current(), keys.focused(dialogue));
    }

    @Test void navigationNeverHandlesActivationCancellationOrDeletion() {
        int oldest = dialogue.current();
        int newest = dialogue.create();
        moveTo(GLFW_KEY_END, oldest);
        for (int key : new int[]{GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER, GLFW_KEY_ESCAPE,
                GLFW_KEY_DELETE, GLFW_KEY_BACKSPACE, GLFW_KEY_SPACE}) {
            assertFalse(keys.move(dialogue, key));
            assertEquals(oldest, keys.focused(dialogue));
        }
        assertEquals(2, dialogue.threads().size());
        assertEquals(newest, dialogue.current());
    }

    @Test void focusOutlineMovesWhileTheCurrentConversationStaysHighlighted(@TempDir Path home) throws Exception {
        var session = new ResearchSession(home, home.resolve("profile"), false);
        var chat = new StudioChat();
        chat.open(session);
        int oldest = chat.dialogue.current();
        chat.press(session, "chat_new");
        int newest = chat.dialogue.current();
        chat.press(session, "chat_history");

        var canvas = new StudioCanvas();
        paintList(canvas, chat, session);
        var first = canvas.find("chat_pick_" + newest);
        var last = canvas.find("chat_pick_" + oldest);
        int outline = canvas.frame.getRGB(first.x() + first.w() / 2, first.y() + 1);
        int active = canvas.frame.getRGB(first.x() + first.w() / 2, first.y() + 5);
        assertNotEquals(outline, active);
        assertNotEquals(outline, canvas.frame.getRGB(last.x() + last.w() / 2, last.y() + 1));

        chat.key(session, GLFW_KEY_DOWN, 0);
        paintList(canvas, chat, session);
        assertEquals(outline, canvas.frame.getRGB(last.x() + last.w() / 2, last.y() + 1));
        assertEquals(active, canvas.frame.getRGB(first.x() + first.w() / 2, first.y() + 1));
        assertEquals(newest, chat.dialogue.current());
    }

    private static void paintList(StudioCanvas canvas, StudioChat chat, ResearchSession session) {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            chat.paint(canvas, session, "");
        } finally {
            canvas.g.dispose();
        }
    }

    private void moveTo(int key, int id) {
        assertTrue(keys.move(dialogue, key));
        assertEquals(id, keys.focused(dialogue));
    }
}
