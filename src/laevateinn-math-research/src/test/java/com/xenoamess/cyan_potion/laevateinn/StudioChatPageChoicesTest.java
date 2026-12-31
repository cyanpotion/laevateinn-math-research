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

import static com.xenoamess.cyan_potion.laevateinn.StudioChatHistoryKeys.PAGE_SIZE;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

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

    @Test void aRunningFirstQuestionCanBeReopenedWithoutDeletingItOrChangingAccount() {
        var chat = room.chat;
        var dialogue = chat.dialogue;
        int first = dialogue.current();
        String question = "第一段独有的问题" + "按步骤解释".repeat(30);
        var ticket = dialogue.begin(room, question);
        paint();
        assertTrue(chat.busy());
        assertNull(canvas.find("chat_login"));
        assertNull(canvas.find("chat_settings"));
        assertFalse(button("chat_history").intersects(button("chat_new")));
        button("chat_stop");
        click("chat_history");
        paint();
        var running = button("chat_pick_" + first);
        assertTrue(hasRunningBadge(running));
        assertNull(canvas.find("chat_delete"));
        chat.press(room, "chat_delete");
        assertFalse(chat.confirm);
        assertTrue(dialogue.running(first));
        assertTrue(canvas.controls.stream().allMatch(StudioCanvas.Control::nativeOnly));
        assertFalse(room.state().toString().contains("第一段独有的问题"));

        click("chat_new");
        int second = dialogue.current();
        assertNotEquals(first, second);
        assertFalse(chat.busy());
        assertTrue(chat.anyBusy());
        room.chatText("第二段先留作草稿");
        paint();
        button("chat_send");
        assertNull(canvas.find("chat_stop"));
        assertNull(canvas.find("chat_login"));
        click("chat_history");
        paint();
        assertTrue(hasRunningBadge(button("chat_pick_" + first)));
        assertFalse(hasRunningBadge(button("chat_pick_" + second)));
        button("chat_delete");
        room.chatKey(GLFW_KEY_END, 0);
        paint();
        assertNull(canvas.find("chat_delete"));
        room.chatKey(GLFW_KEY_ENTER, 0);
        assertEquals(first, dialogue.current());
        paint();
        button("chat_stop");
        assertNull(canvas.find("chat_login"));

        assertTrue(dialogue.completed(room, ticket, "已经完成。"));
        paint();
        button("chat_login");
        click("chat_history");
        paint();
        assertFalse(hasRunningBadge(button("chat_pick_" + first)));
        button("chat_delete");
        click("chat_pick_" + second);
        assertEquals("第二段先留作草稿", chat.input.text());
    }

    @Test void bothRunningThreadsStaySelectableAndOnlyTheFinishedOneRegainsDeletion() {
        var chat = room.chat;
        var dialogue = chat.dialogue;
        int first = dialogue.current();
        var one = dialogue.begin(room, "第一段");
        click("chat_new");
        int second = dialogue.current();
        var two = dialogue.begin(room, "第二段");
        click("chat_history");
        paint();
        assertTrue(hasRunningBadge(button("chat_pick_" + first)));
        assertTrue(hasRunningBadge(button("chat_pick_" + second)));
        assertNull(canvas.find("chat_delete"));
        click("chat_pick_" + first);
        assertEquals(first, dialogue.current());
        click("chat_history");
        assertTrue(dialogue.completed(room, two, "第二段先完成。"));
        paint();
        assertTrue(hasRunningBadge(button("chat_pick_" + first)));
        assertFalse(hasRunningBadge(button("chat_pick_" + second)));
        assertNull(canvas.find("chat_delete"));
        click("chat_pick_" + second);
        paint();
        assertNull(canvas.find("chat_login"));
        click("chat_history");
        paint();
        button("chat_delete");
        assertTrue(dialogue.completed(room, one, "第一段后完成。"));
        click("chat_history");
        paint();
        button("chat_login");
    }

    @Test void theAccountPromptAlsoStaysHiddenUntilAnInvalidatedBackgroundRequestIsCleared() throws Exception {
        var chat = room.chat;
        chat.dialogue.begin(room, "后台问题");
        click("chat_new");
        room.advisor.logout(room.advisor.selectedAccount().orElseThrow());
        // Draw the blocked state before the next tick reconciles the change of login.
        assertTrue(chat.anyBusy());
        assertFalse(StudioChat.sendBlock(room).isEmpty());
        paint();
        assertNull(canvas.find("chat_login"));
        assertNull(canvas.find("chat_settings"));
        assertNull(canvas.find("chat_send"));
        chat.sync(room);
        paint();
        button("chat_login");
        button("chat_settings");
    }

    private boolean hasRunningBadge(Rectangle row) {
        // The dark status chip lies between the title and the separate current-thread marker.
        var pixels = canvas.frame.getRGB(row.x + row.width - 169, row.y + 6, 76, 20, null, 0, 76);
        return Arrays.stream(pixels).filter(pixel -> (pixel & 0xffffff) == 0x153f38).count() > 600;
    }

    @Test void chatRouteStaysVisibleWithLongChoicesAndGivesWayToLocalPreviewAfterLogout() throws Exception {
        var chat = room.chat;
        chat.dialogue.choice(room.advisor.resolveChoice(new Advisor.Choice(LONG_MODEL, "xhigh")));
        chat.type(room, "保留草稿");
        chat.hint = "已复制所选回复。";
        assertHeader("ChatGPT 方案  ·  原版 Codex  ·  会话保存在本机  ·  按需搜索公开资料");
        click("chat_search");
        assertHeader("ChatGPT 方案  ·  原版 Codex  ·  会话保存在本机  ·  已关闭搜索");
        room.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
        assertHeader("ChatGPT 方案  ·  调试  ·  Responses 直连  ·  已关闭搜索");
        click("chat_search");
        assertHeader("ChatGPT 方案  ·  调试  ·  Responses 直连  ·  按需搜索公开资料");
        assertFalse(button("chat_model").intersects(button("chat_effort")));
        click("chat_history");
        assertHeader("仅管理游戏历史。Codex 原生会话均保存在本机。登录密钥不写入会话目录。", true);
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
        assertHeader(expected, false);
    }

    private void assertHeader(String expected, boolean rightAligned) {
        paint();
        int left = rightAligned ? 240 : 302;
        var strip = new Rectangle(left, 92, 826 - left, 32);
        for (var item : canvas.controls) {
            assertFalse(strip.intersects(item.x(), item.y(), item.w(), item.h()), item.id());
        }
        var mask = new BufferedImage(strip.width, strip.height, BufferedImage.TYPE_INT_ARGB);
        canvas.g = mask.createGraphics();
        try {
            int width = canvas.width(expected, 16);
            assertTrue(width <= strip.width);
            int start = rightAligned ? strip.width - width : (strip.width - width + 1) / 2;
            canvas.text(expected, start, 21, 16, Color.WHITE);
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

    @Test void eachPageShowsBothTimesAndDistinguishesSimilarLongTitles() {
        var dialogue = room.chat.dialogue;
        int count = PAGE_SIZE * 2 + 2;
        for (int i = 0; i < count; i++) {
            if (i > 0) room.chat.press(room, "chat_new");
            String question = "比较不同情形".repeat(6) + "第" + i + "问";
            assertTrue(dialogue.completed(room, dialogue.begin(room, question), "先从简单情形开始。"));
        }
        room.chat.press(room, "chat_history");
        paint();
        int bottom = button("chat_delete").y;
        int[] previous = null;
        var rows = dialogue.threads();
        assertEquals(count, rows.size());
        for (int i = 0; i < count; i++) {
            if (i % PAGE_SIZE == 0) {
                if (i > 0) click("chat_history_next");
                paint();
                assertEquals(i > 0, canvas.find("chat_history_prev") != null);
                assertEquals(i + PAGE_SIZE < count, canvas.find("chat_history_next") != null);
                assertEquals(Math.min(PAGE_SIZE, count - i), canvas.controls.stream()
                        .filter(control -> control.id().startsWith("chat_pick_")).count());
            }
            var item = rows.get(i);
            var row = button("chat_pick_" + item.id());
            assertTrue(row.getMaxY() < bottom);
            assertTrue(hasText(195, row.y + 30, 110), "start time");
            assertTrue(hasText(440, row.y + 30, 110), "last activity");
            if (item.id() == dialogue.current()) continue;
            var title = canvas.frame.getRGB(141, row.y + 4, 570, 23, null, 0, 570);
            if (previous != null) assertFalse(Arrays.equals(previous, title), "title suffix");
            previous = title;
        }
    }

    @Test void pagingKeepsBlankThreadsHiddenAndDeletingTheLastPageRestoresItsNeighbor() {
        var chat = room.chat;
        int first = chat.dialogue.current();
        for (int i = 0; i <= PAGE_SIZE; i++) {
            room.chatText("草稿 " + i);
            chat.press(room, "chat_new");
        }
        room.chatText("  ");
        int blank = chat.dialogue.current();
        click("chat_history");
        assertEquals(PAGE_SIZE + 1, room.state().path("chatSessions").asInt());
        paint();
        assertNull(canvas.find("chat_pick_" + blank));
        assertNull(canvas.find("chat_pick_" + first));
        assertNull(canvas.find("chat_delete"));
        room.chatKey(GLFW_KEY_PAGE_DOWN, 0);
        paint();
        assertNull(canvas.find("chat_delete"));
        assertEquals(blank, chat.dialogue.current());
        room.chatKey(GLFW_KEY_UP, 0);
        paint();
        assertNull(canvas.find("chat_pick_" + first));
        room.chatKey(GLFW_KEY_DOWN, 0);
        room.chatKey(GLFW_KEY_ENTER, 0);
        assertEquals("草稿 0", chat.input.text());

        click("chat_history");
        click("chat_delete");
        assertTrue(chat.confirm);
        room.chatWheel(1);
        assertFalse(chat.confirm);
        paint();
        assertNull(canvas.find("chat_delete"));
        assertEquals(first, chat.dialogue.current());
        room.chatWheel(-1);
        click("chat_history_prev");
        click("chat_history_next");
        click("chat_pick_" + first);
        assertFalse(chat.history);
        click("chat_history");
        click("chat_delete");
        click("chat_delete");
        assertEquals("草稿 1", chat.input.text());
        click("chat_history");
        paint();
        assertEquals(PAGE_SIZE, room.state().path("chatSessions").asInt());
        assertNull(canvas.find("chat_history_prev"));
        assertNull(canvas.find("chat_history_next"));
        assertNull(canvas.find("chat_pick_" + first));
        assertNotNull(canvas.find("chat_delete"));
    }

    @Test void pickingAnOlderConversationRestoresTheLongDraftAndAllEligibleTurns() {
        var dialogue = room.chat.dialogue;
        int original = dialogue.current();
        for (int i = 0; i < 40; i++) {
            assertTrue(dialogue.completed(room, dialogue.begin(room, "问题 " + i), "回答 " + i));
        }
        String draft = "继续推导".repeat(1500) + "最后一步";
        room.chatText(draft);
        for (int i = 0; i < PAGE_SIZE; i++) {
            room.chat.press(room, "chat_new");
            room.chatText("草稿 " + i);
        }
        click("chat_history");
        click("chat_history_next");
        click("chat_pick_" + original);
        assertEquals(draft, room.chat.input.text());
        assertEquals(40, room.state().path("chatTurns").asInt());
        assertEquals(40, room.state().path("chatContext").asInt());
        click("chat_context");
        assertEquals(0, room.state().path("chatContext").asInt());
        click("chat_context");
        assertEquals(40, room.state().path("chatContext").asInt());
        assertFalse(room.chat.busy());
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

    @Test void nonBreakingSpacesAloneDoNotEnableSendingOrCreateHistory() {
        String spaces = " \u00a0\u2007\u202f";
        int first = room.chatInputScope();
        room.chatText(spaces);
        paint();
        assertNull(canvas.find("chat_send"));
        assertEquals(0, room.state().path("chatSessions").asInt());
        click("chat_history");
        paint();
        assertNull(canvas.find("chat_pick_" + first));
        click("chat_history");

        room.chatText("问题" + spaces);
        click("chat_new");
        click("chat_history");
        click("chat_pick_" + first);
        assertEquals(spaces + "问题" + spaces, room.chat.input.text());
        paint();
        assertNotNull(canvas.find("chat_send"));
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
