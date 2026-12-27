package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

final class StudioChatDesktopTest {
    private ResearchSession room;

    @BeforeEach void open(@TempDir Path home) throws IOException {
        room = new ResearchSession(home, home.resolve("profile"), false);
        room.chat.open(room);
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void click(int x, int y) {
        var point = JSON.createObjectNode().put("x", x).put("y", y);
        assertTrue(room.input("ui_click", point).path("ok").asBoolean());
    }

    @Test void signedOutChatGoesStraightToTheSingleAccountPicker() {
        click(750, 750);
        assertEquals(ResearchSession.Screen.ACCOUNTS, room.screen);
        assertTrue(room.advisor.profiles().isEmpty());
    }

    @Test void aDraftInAnotherConversationKeepsSignedOutChatLocal() throws IOException {
        int saved = room.chat.dialogue.current();
        room.chatText("留在上一段对话里的草稿");
        room.chat.press(room, "chat_new");
        assertTrue(room.chat.input.text().isEmpty());
        assertFalse(room.advisor.signedIn());

        var canvas = new StudioCanvas();
        canvas.paint(room);
        assertNotNull(canvas.find("chat_history"));
        assertTrue(canvas.controls.stream().allMatch(StudioCanvas.Control::nativeOnly));
        room.chat.press(room, "chat_history");
        canvas.paint(room);
        assertNull(canvas.find("chat_delete"));
        assertNotNull(canvas.find("chat_pick_" + saved));
        assertTrue(canvas.controls.stream().allMatch(StudioCanvas.Control::nativeOnly));
    }

    @Test void releaseEndsDraftDragAndAStaleReleaseCannotMoveAnotherDraft() {
        room.chatText("旧题𠀀");
        click(80, 725);
        room.hover(190, 725);
        room.nativeRelease(680, 725);
        room.hover(80, 725);
        room.chatText("新题");
        assertEquals("新题", room.chat.dialogue.draft());

        click(80, 725);
        room.cancelChatDrag();
        room.nativeRelease(680, 725);
        room.chatText("一道");
        assertEquals("一道新题", room.chat.dialogue.draft());

        click(80, 725);
        room.hover(680, 725);
        room.chat.press(room, "chat_new");
        room.nativeRelease(80, 725);
        room.chatText("另一段");
        room.chat.press(room, "chat_history");
        room.chatKey(GLFW_KEY_END, 0);
        room.chatKey(GLFW_KEY_ENTER, 0);
        room.chatText("。");
        assertEquals("一道新题。", room.chat.dialogue.draft());
    }

    @Test void browsingWhileDeletionIsArmedDoesNotDeleteOrSend() {
        room.chatText("甲");
        room.chat.press(room, "chat_new");
        room.chatText("乙");
        room.chat.press(room, "chat_history");
        room.chat.press(room, "chat_delete");
        assertTrue(room.chat.confirm);
        room.chatKey(GLFW_KEY_DOWN, 0);
        assertFalse(room.chat.confirm);
        room.chatKey(GLFW_KEY_ENTER, GLFW_MOD_SHIFT);
        assertTrue(room.chat.history);
        room.chatKey(GLFW_KEY_ESCAPE, 0);
        assertEquals("乙", room.chat.input.text());
        room.chat.press(room, "chat_history");
        room.chatKey(GLFW_KEY_DOWN, 0);
        room.chatKey(GLFW_KEY_KP_ENTER, 0);
        assertEquals("甲", room.chat.input.text());
        assertEquals(2, room.chat.dialogue.threads().size());
        assertFalse(room.chat.busy());
    }

    @Test void localSelectionOfStoppedReplyIsPrivateAndEndsOnLeavingChat() throws IOException {
        room.chat.question = "已中断的合成提问";
        room.chat.partial.append("合成回答");
        var point = JSON.createObjectNode().put("x", 112).put("y", 275);
        room.execute("ui_click", point);
        room.nativeRelease(772, 275);
        assertFalse(room.chat.transcript.hasSelection());
        click(112, 275);
        room.nativeRelease(772, 275);
        assertEquals("合成回答", room.chat.transcript.selectedText());
        assertFalse(room.state().toString().contains("合成"));
        room.nativeCapture(() -> fail("Private chat must not read the native framebuffer"));
        assertTrue(room.screenshot().length > 0);
        room.chatKey(GLFW_KEY_ESCAPE, 0);
        assertFalse(room.chat.transcript.hasSelection());
    }

    @Test void anEditionChangeKeepsTheSelectionButANewConversationReleasesIt() throws Exception {
        var clipboard = new Clipboard("isolated");
        var chat = new StudioChat(clipboard);
        chat.open(room);
        chat.type(room, "草稿");
        chat.key(room, GLFW_KEY_A, GLFW_MOD_CONTROL);
        chat.question = "合成提问";
        chat.partial.append("**第一行**\n第二行");
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            chat.paint(canvas, room, "");
        } finally {
            canvas.g.dispose();
        }
        chat.click(false, 112, 275);
        assertTrue(chat.drag(772, 275));
        chat.key(room, GLFW_KEY_C, GLFW_MOD_CONTROL);
        assertEquals("第一行", clipboard.getData(DataFlavor.stringFlavor));
        assertEquals("草稿", chat.input.text());

        clipboard.setContents(new StringSelection("未改动"), null);
        room.edition++;
        chat.key(room, GLFW_KEY_C, GLFW_MOD_CONTROL);
        assertTrue(chat.transcript.hasSelection());
        assertEquals("第一行", clipboard.getData(DataFlavor.stringFlavor));
        assertEquals("草稿", chat.input.text());

        // Opening a different conversation must still release the old selection.
        chat.press(room, "chat_new");
        clipboard.setContents(new StringSelection("未改动"), null);
        chat.key(room, GLFW_KEY_C, GLFW_MOD_CONTROL);
        assertFalse(chat.transcript.hasSelection());
        assertEquals("未改动", clipboard.getData(DataFlavor.stringFlavor));
        assertTrue(chat.input.text().isEmpty());
    }
}
