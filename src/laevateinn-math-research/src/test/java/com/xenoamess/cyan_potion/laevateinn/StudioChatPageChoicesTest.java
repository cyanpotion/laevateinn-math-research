package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_END;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_HOME;

final class StudioChatPageChoicesTest {
    private static final String LONG_MODEL = "long-model-name-".repeat(8) + "preview";
    private ResearchSession room;
    private StudioCanvas canvas;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        advisor.login(advisor.addAccount("演示账号"));
        advisor.followPriority();
        advisor.seedModels(advisor.profiles().getFirst(), List.of(
                new Model("gpt-6-astra", "Test", List.of("xhigh")),
                new Model(LONG_MODEL, "Long", List.of("xhigh"))));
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

    @Test void chatRouteStaysVisibleWithLongChoicesAndGivesWayToLocalPreviewAfterLogout() throws Exception {
        var chat = room.chat;
        chat.dialogue.choice(room.advisor.resolveChoice(new Advisor.Choice(LONG_MODEL, "xhigh")));
        chat.type(room, "保留草稿");
        chat.hint = "已复制所选回复。";
        assertHeader("ChatGPT 方案  ·  原版 Codex  ·  按需搜索公开资料");
        click("chat_search");
        assertHeader("ChatGPT 方案  ·  原版 Codex  ·  已关闭搜索");
        room.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
        assertHeader("ChatGPT 方案  ·  Responses 直连  ·  不经 Codex  ·  已关闭搜索");
        click("chat_search");
        assertHeader("ChatGPT 方案  ·  Responses 直连  ·  不经 Codex  ·  按需搜索公开资料");
        assertFalse(button("chat_model").intersects(button("chat_effort")));
        click("chat_history");
        assertHeader("");
        click("chat_history");
        room.advisor.logout(room.advisor.selectedAccount().orElseThrow());
        chat.sync(room);
        assertHeader("本机预览  ·  可编辑草稿，暂不能发送");
        assertNull(canvas.find("chat_send"));
        assertNull(canvas.find("chat_model"));
        assertEquals("保留草稿", chat.input.text());
    }

    // Compare the rendered text with the local font, without relying on a platform-specific screenshot.
    private void assertHeader(String expected) {
        paint();
        var strip = new Rectangle(302, 92, 524, 32);
        for (var item : canvas.controls) {
            assertFalse(strip.intersects(item.x(), item.y(), item.w(), item.h()), item.id());
        }
        var mask = new BufferedImage(strip.width, strip.height, BufferedImage.TYPE_INT_ARGB);
        canvas.g = mask.createGraphics();
        try {
            int width = canvas.width(expected, 16);
            assertTrue(width <= strip.width);
            canvas.text(expected, (strip.width - width + 1) / 2, 21, 16, Color.WHITE);
        } finally {
            canvas.g.dispose();
        }
        for (int y = 0; y < strip.height; y++) {
            for (int x = 0; x < strip.width; x++) {
                boolean gold = (canvas.frame.getRGB(x + strip.x, y + strip.y) >> 16 & 255) > 130;
                if (gold != ((mask.getRGB(x, y) >>> 24) > 128)) fail("Header should read " + expected);
            }
        }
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

    @Test void emptyHistoryOffersAReturnToTheComposerWithoutRowsOrDeletion() {
        click("chat_history");
        paint();
        assertTrue(canvas.controls.stream().noneMatch(control -> control.id().startsWith("chat_pick_")));
        assertNull(canvas.find("chat_delete"));
        assertTrue(hasText(325, 447, 240), "empty history heading");
        assertTrue(hasText(236, 501, 416), "what appears in history");
        click("chat_history");
        paint();
        assertNotNull(canvas.find("chat_input"));
    }

    @Test void aBlankCurrentConversationDoesNotOfferToDeleteTheOnlyVisibleDraft() {
        int saved = room.chat.dialogue.current();
        room.chatText("保留这一段草稿");
        click("chat_new");
        int blank = room.chat.dialogue.current();
        click("chat_history");
        room.chatKey(GLFW_KEY_HOME, 0);
        paint();
        assertNull(canvas.find("chat_pick_" + blank));
        assertNull(canvas.find("chat_delete"));
        assertEquals(blank, room.chat.dialogue.current());
        click("chat_pick_" + saved);
        assertEquals("保留这一段草稿", room.chat.input.text());
    }

    @Test void browsingAnotherRowHidesDeletionAndADoubleClickCannotConfirmIt() {
        room.chatText("第一段草稿");
        click("chat_new");
        room.chatText("第二段草稿");
        click("chat_history");
        room.chatKey(GLFW_KEY_END, 0);
        paint();
        assertNull(canvas.find("chat_delete"));
        room.chatKey(GLFW_KEY_HOME, 0);
        var delete = click("chat_delete");
        paint();
        var confirm = button("chat_delete");
        assertFalse(confirm.intersects(delete));
        click(delete);
        assertTrue(room.chat.confirm);
        assertEquals(2, room.chat.dialogue.threads().size());
        click(confirm);
        paint();
        assertFalse(confirm.intersects(button("chat_send")));
        assertEquals("第一段草稿", room.chat.input.text());
    }

    private Rectangle click(String id) {
        paint();
        var area = button(id);
        click(area);
        return area;
    }

    private void click(Rectangle area) {
        var point = JSON.createObjectNode().put("x", (int) area.getCenterX()).put("y", (int) area.getCenterY());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean());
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
