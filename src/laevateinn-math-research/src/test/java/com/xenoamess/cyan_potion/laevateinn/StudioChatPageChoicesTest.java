package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioChatPageChoicesTest {
    private ResearchSession room;
    private StudioCanvas canvas;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        advisor.login(advisor.addAccount("演示账号"));
        advisor.followPriority();
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
        room.chat.open(room);
        canvas = new StudioCanvas();
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    @Test void choicesLeaveTheDraftAndSendButtonIndependentlyClickable() {
        room.chat.type(room, "保留这段草稿");
        paint();
        var model = button("chat_model");
        var effort = button("chat_effort");
        var input = button("chat_input");
        assertEquals(new Rectangle(71, 706, 615, 99), input);
        assertEquals(new Rectangle(704, 735, 104, 46), button("chat_send"));
        assertTrue(model.y > input.getMaxY());
        assertTrue(effort.y > input.getMaxY());
        assertFalse(model.intersects(effort));
        for (var id : List.of("chat_login", "chat_model", "chat_effort")) {
            var bounds = button(id);
            assertTrue(canvas.controls.stream().filter(c -> !id.equals(c.id()))
                    .noneMatch(c -> bounds.intersects(c.x(), c.y(), c.w(), c.h())), id);
        }

        room.chat.press(room, "chat_history");
        paint();
        assertNull(canvas.find("chat_model"));
        assertNull(canvas.find("chat_effort"));
        room.chat.press(room, "chat_history");
        paint();
        assertEquals(model, button("chat_model"));
        assertEquals(effort, button("chat_effort"));
        assertEquals("保留这段草稿", room.chat.input.text());
    }

    @Test void fullHistoryShowsBothTimesAndDistinguishesSimilarLongTitles() {
        var dialogue = room.chat.dialogue;
        for (int i = 0; i < dialogue.limit(); i++) {
            if (i > 0) room.chat.press(room, "chat_new");
            String question = "比较不同情形".repeat(6) + "第" + i + "问";
            assertTrue(dialogue.completed(room, dialogue.begin(room, question), "先从简单情形开始。"));
        }
        room.chat.press(room, "chat_history");
        paint();
        int[] previous = null;
        for (var item : dialogue.threads()) {
            var row = button("chat_pick_" + item.id());
            assertTrue(row.getMaxY() < button("chat_delete").y);
            assertTrue(hasText(195, row.y + 30, 110), "start time");
            assertTrue(hasText(440, row.y + 30, 110), "last activity");
            if (item.id() == dialogue.current()) continue;
            var title = canvas.frame.getRGB(141, row.y + 4, 570, 23, null, 0, 570);
            if (previous != null) assertFalse(Arrays.equals(previous, title), "title suffix");
            previous = title;
        }
    }

    private boolean hasText(int x, int y, int width) {
        return Arrays.stream(canvas.frame.getRGB(x, y, width, 16, null, 0, width))
                .anyMatch(pixel -> ((pixel >> 16) & 255) < 160);
    }

    private Rectangle button(String id) {
        var control = canvas.find(id);
        assertNotNull(control, id);
        assertTrue(control.nativeOnly(), id);
        var bounds = new Rectangle(control.x(), control.y(), control.w(), control.h());
        assertEquals(id, canvas.hit((int) bounds.getCenterX(), (int) bounds.getCenterY()));
        return bounds;
    }

    private void paint() {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            StudioChatPage.paint(canvas, room, room.chat, "");
        } finally {
            canvas.g.dispose();
        }
    }
}
