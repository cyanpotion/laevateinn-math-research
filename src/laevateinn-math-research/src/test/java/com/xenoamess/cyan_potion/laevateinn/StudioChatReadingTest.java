package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

final class StudioChatReadingTest {
    private static final List<Turn> TURNS = IntStream.range(0, 6).mapToObj(i -> new Turn("Q" + i, "A" + i)).toList();
    private ResearchSession room;
    private StudioChat chat;
    private StudioCanvas canvas;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        room = new ResearchSession(home, home.resolve("profile"), false);
        chat = room.chat;
        chat.open(room);
        canvas = new StudioCanvas();
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    // Both threads show the same synthetic answers, so a change of position is visible in the controls.
    private void draw() {
        draw("");
    }

    private void draw(String preview) {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            chat.transcript.paint(canvas, TURNS, preview.isEmpty() ? "" : "Q6", preview, false, "");
        } finally {
            canvas.g.dispose();
        }
    }

    private void pick(int id) {
        chat.press(room, "chat_history");
        chat.press(room, "chat_pick_" + id);
    }

    @Test void switchingBeforeTheNextFramePreservesBothReaders() {
        int first = chat.dialogue.current();
        room.chatText("第一段笔记");
        draw();
        chat.scroll(2.5);
        draw();
        int middle = canvas.find("chat_copy_3").y();
        chat.press(room, "chat_new");
        room.chatText("第二段笔记");
        int second = chat.dialogue.current();
        draw();
        assertNull(canvas.find("chat_bottom"));
        chat.scroll(100);
        draw();
        assertNotNull(canvas.find("chat_edit_0"));

        pick(first);
        pick(second);
        draw();
        assertNotNull(canvas.find("chat_edit_0"));
        pick(first);
        draw();
        assertNotNull(canvas.find("chat_bottom"));
        assertEquals(middle, canvas.find("chat_copy_3").y());
    }

    @Test void deletingTheSelectedThreadRestoresItsNeighborAndChangingEditionsKeepsItsPosition() {
        int first = chat.dialogue.current();
        room.chatText("第一段笔记");
        draw();
        chat.scroll(100);
        chat.press(room, "chat_new");
        room.chatText("第二段笔记");
        draw();
        chat.scroll(2.5);
        chat.press(room, "chat_history");
        chat.press(room, "chat_delete");
        chat.press(room, "chat_delete");
        draw();
        assertEquals(first, chat.dialogue.current());
        assertNotNull(canvas.find("chat_edit_0"));

        int position = canvas.find("chat_edit_0").y();
        room.edition++;
        assertFalse(chat.sync(room));
        draw();
        assertEquals(first, chat.dialogue.current());
        assertNotNull(canvas.find("chat_bottom"));
        assertEquals(position, canvas.find("chat_edit_0").y());
    }

    @Test void anOffsetInsideADiscardedPreviewFallsBackToFollowingTheLastAnswer() {
        int first = chat.dialogue.current();
        room.chatText("第一段笔记");
        String preview = "未完成的推导\n".repeat(30);
        draw(preview);
        chat.scroll(2.5);
        draw(preview);
        assertNotNull(canvas.find("chat_bottom"));
        assertNull(canvas.find("chat_copy_5"));
        chat.press(room, "chat_new");
        room.chatText("第二段笔记");
        pick(first);
        draw();
        assertNotNull(canvas.find("chat_copy_5"));
        assertNull(canvas.find("chat_bottom"));
        draw("新回复\n".repeat(30));
        assertNull(canvas.find("chat_bottom"));
    }
}
