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

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioChatSearchPageTest {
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

    @Test void switchFollowsEachConversationWithoutReplacingItsDraft() {
        var dialogue = room.chat.dialogue;
        int first = dialogue.current();
        room.chatText("第一段的草稿");
        canvas.paint(room);
        var toggle = button("chat_search");
        int[] enabled = pixels(toggle);
        assertTrue(dialogue.autoSearch());
        click("chat_search");
        assertFalse(dialogue.autoSearch());
        assertEquals("第一段的草稿", room.chat.input.text());
        canvas.paint(room);
        int[] disabled = pixels(toggle);
        assertFalse(Arrays.equals(enabled, disabled));
        click("chat_new");
        assertTrue(dialogue.autoSearch());
        canvas.paint(room);
        assertArrayEquals(enabled, pixels(toggle));
        click("chat_history");
        canvas.paint(room);
        assertNull(canvas.find("chat_search"));
        click("chat_pick_" + first);
        canvas.paint(room);
        assertArrayEquals(disabled, pixels(toggle));
        assertFalse(dialogue.autoSearch());
        assertEquals("第一段的草稿", room.chat.input.text());
    }

    @Test void longRetryNoticeFitsBetweenTheSwitchAndTheRetrieveButton() {
        var chat = room.chat;
        var dialogue = chat.dialogue;
        assertTrue(dialogue.completed(room, dialogue.begin(room, "首问"), "回答"));
        chat.question = "被中断的问题";
        canvas.paint(room);
        var toggle = button("chat_search");
        var retry = button("chat_retry");
        assertTrue(button("chat_context").getMaxX() < toggle.x);
        assertTrue(toggle.getMaxY() < button("chat_input").y);
        var lowerLine = new Rectangle(409, 678, 288, 11);
        int[] blank = pixels(lowerLine);
        int[] mode = pixels(toggle), retrieve = pixels(retry);
        chat.hint = "请先核对模型、账号和推理通道后再发送。".repeat(5);
        canvas.paint(room);
        assertFalse(Arrays.equals(blank, pixels(lowerLine)));
        assertArrayEquals(mode, pixels(toggle));
        assertArrayEquals(retrieve, pixels(retry));
        click("chat_context");
        click("chat_search");
        assertFalse(dialogue.includeHistory());
        assertFalse(dialogue.autoSearch());
        click("chat_retry");
        assertEquals("被中断的问题", chat.input.text());
        canvas.paint(room);
        assertNull(canvas.find("chat_retry"));
        assertEquals(toggle, button("chat_search"));
    }

    @Test void activeRequestReplacesTheSwitchWithReadOnlySearchStatus() throws Exception {
        room.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
        room.chatText("仅用于离线绘图的提问");
        canvas.paint(room);
        var toggle = button("chat_search");
        click("chat_send");
        assertFalse(room.chat.busy());
        click("approval_confirm");
        // The synthetic endpoint is offline. Draw both phases before ticking the queued failure.
        assertTrue(room.chat.busy(), room.chat.hint);
        canvas.paint(room);
        assertNull(canvas.find("chat_search"));
        int[] automatic = pixels(toggle);
        room.chat.searching = true;
        canvas.paint(room);
        assertNull(canvas.find("chat_search"));
        assertFalse(Arrays.equals(automatic, pixels(toggle)));
        button("chat_stop");
        button("chat_model");
        button("chat_effort");
    }

    private Rectangle button(String id) {
        var control = canvas.find(id);
        assertNotNull(control, id);
        assertTrue(control.nativeOnly(), id);
        var bounds = new Rectangle(control.x(), control.y(), control.w(), control.h());
        assertEquals(id, canvas.hit((int) bounds.getCenterX(), (int) bounds.getCenterY()));
        assertTrue(canvas.controls.stream().filter(c -> !id.equals(c.id()))
                .noneMatch(c -> bounds.intersects(c.x(), c.y(), c.w(), c.h())), id);
        return bounds;
    }

    private int[] pixels(Rectangle area) {
        return canvas.frame.getRGB(area.x, area.y, area.width, area.height, null, 0, area.width);
    }

    private void click(String id) {
        canvas.paint(room);
        var bounds = button(id);
        var point = JSON.createObjectNode().put("x", (int) bounds.getCenterX()).put("y", (int) bounds.getCenterY());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }
}
