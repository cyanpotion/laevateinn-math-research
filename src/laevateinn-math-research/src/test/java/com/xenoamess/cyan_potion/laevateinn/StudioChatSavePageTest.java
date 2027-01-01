package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.StudioChatHistoryKeys.PAGE_SIZE;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioChatSavePageTest {
    @TempDir Path home;
    private ResearchSession room;
    private StudioCanvas canvas;

    @BeforeEach void open() throws Exception {
        var profile = home.resolve("profile");
        room = new ResearchSession(home, profile, false, SyntheticAdvisor.open(home, profile, 0));
        room.accounts.refresh.close();
        room.chat.open(room);
        canvas = new StudioCanvas();
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void login() throws Exception {
        var advisor = room.advisor;
        advisor.login(advisor.addAccount("演示账号"));
        advisor.followPriority();
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
        room.chat.sync(room);
    }

    @Test void bothHistorySettingsExplainCodexRetentionWithinTheAvailableSpace() {
        canvas.g = canvas.frame.createGraphics();
        try {
            for (boolean temporary : List.of(false, true)) {
                String hint = StudioChatPage.historyHint(temporary, true);
                assertTrue(hint.contains(temporary ? "重开游戏后，历史列表不再显示" : "游戏历史保留"), hint);
                assertTrue(hint.contains("Codex 原生会话均保存在本机"), hint);
                assertTrue(canvas.width(hint, 17) <= 720, hint);
                assertFalse(StudioChatPage.historyHint(temporary, false).contains("Codex"));
            }
            canvas.language.texts().setLanguage("en");
            String saved = canvas.caption(StudioChatPage.historyHint(false, false));
            assertTrue(saved.contains("Ctrl+S") && saved.contains("draft"), saved);
            String full = saved + canvas.tr("caption.chatPage.codexKeepsItsOwnLocal");
            assertTrue(canvas.width(full, 17) <= 772, full);
            assertFalse(canvas.caption(StudioChatPage.historyHint(true, false)).contains("Ctrl+S"));
            canvas.language.texts().setLanguage("zh-CN");
            String scope = StudioChatPage.HISTORY_SCOPE;
            assertTrue(scope.contains("仅管理游戏历史") && scope.contains("Codex 原生会话均保存在本机")
                    && scope.contains("登录密钥不写入会话目录"), scope);
            assertTrue(canvas.width(scope, 16) <= 826 - 240, scope);
        } finally {
            canvas.g.dispose();
        }
    }

    @Test void onlyDesktopClicksChangeTheModeAndTheDraftStaysInPlace() {
        var chat = room.chat;
        assertFalse(chat.dialogue.temporary());
        assertThrows(IllegalArgumentException.class,
                () -> room.execute("press", JSON.createObjectNode().put("id", "chat_temporary")));
        room.chatText("先写下这个问题");
        assertFalse(chat.dialogue.threads().getFirst().temporary());
        canvas.paint(room);
        var toggle = button("chat_temporary");
        var welcome = new Rectangle(80, 600, 720, 36);
        int[] local = pixels(toggle), explanation = pixels(welcome);
        click("chat_temporary");
        canvas.paint(room);
        assertTrue(chat.dialogue.temporary());
        assertTrue(chat.dialogue.threads().getFirst().temporary());
        assertFalse(Arrays.equals(local, pixels(toggle)));
        assertFalse(Arrays.equals(explanation, pixels(welcome)));
        assertEquals("先写下这个问题", chat.input.text());
        click("chat_new");
        canvas.paint(room);
        assertFalse(chat.dialogue.temporary());
        assertArrayEquals(local, pixels(toggle));
    }

    @Test void firstRequestKeepsItsModeVisibleButCannotSwitchDuringTheReply() throws Exception {
        login();
        room.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
        click("chat_temporary");
        var toggle = button("chat_temporary");
        room.chatText("仅用于离线绘图的提问");
        // The loopback endpoint is offline. Paint before ticking the queued failure.
        click("chat_send");
        assertFalse(room.chat.busy());
        click("approval_confirm");
        assertTrue(room.chat.busy(), room.chat.hint);
        canvas.paint(room);
        assertReadOnlyMode(toggle);
        assertTrue(room.chat.dialogue.temporary());
        button("chat_stop");
    }

    @Test void historyDistinguishesDraftsFromIdenticallyTitledLocalAndTemporaryRepliesAcrossPages() throws Exception {
        login();
        var dialogue = room.chat.dialogue;
        int local = dialogue.current();
        canvas.paint(room);
        var toggle = button("chat_temporary");
        assertTrue(dialogue.completed(room, dialogue.begin(room, "未发送的草稿"), "回答"));
        canvas.paint(room);
        assertReadOnlyMode(toggle);
        click("chat_new");
        click("chat_temporary");
        int temporary = dialogue.current();
        assertTrue(dialogue.completed(room, dialogue.begin(room, "未发送的草稿"), "回答"));
        click("chat_new");
        int draft = dialogue.current();
        room.chatText("待发送");
        var rows = dialogue.threads();
        assertTrue(rows.getFirst().draftOnly());
        assertTrue(rows.get(1).temporary());
        assertFalse(rows.getLast().draftOnly());
        assertFalse(rows.getLast().temporary());
        for (int i = 0; i < PAGE_SIZE; i++) {
            room.chat.press(room, "chat_new");
            room.chatText("草稿 " + i);
        }
        click("chat_history");
        click("chat_history_next");
        canvas.paint(room);
        assertNull(canvas.find("chat_temporary"));
        assertFalse(Arrays.equals(rowMode(local), rowMode(draft)));
        assertFalse(Arrays.equals(rowMode(temporary), rowMode(draft)));
        assertFalse(Arrays.equals(rowMode(temporary), rowMode(local)));
        click("chat_pick_" + temporary);
        canvas.paint(room);
        assertTrue(dialogue.temporary());
        assertReadOnlyMode(toggle);
    }

    @Test void archiveReadFailureIsVisibleInBothViewsAlongsideTheChatHint() throws Exception {
        var shortcuts = new Rectangle(555, 822, 268, 46);
        var hint = new Rectangle(409, 642, 414, 47);
        var historyFooter = new Rectangle(80, 819, 728, 41);
        room.chat.hint = "请先核对模型后再发送。";
        canvas.paint(room);
        int[] normal = pixels(shortcuts), sendHint = pixels(hint);
        room.chat.press(room, "chat_history");
        canvas.paint(room);
        int[] description = pixels(historyFooter);
        room.close();
        ProfileFiles.updateChats(home.resolve("profile"), old -> new byte[]{1});
        open();
        room.chat.hint = "请先核对模型后再发送。";
        canvas.paint(room);
        assertTrue(room.chat.storageNotice().contains("游戏历史读取失败"));
        assertFalse(Arrays.equals(normal, pixels(shortcuts)));
        assertArrayEquals(sendHint, pixels(hint));
        room.chat.press(room, "chat_history");
        canvas.paint(room);
        assertFalse(Arrays.equals(description, pixels(historyFooter)));
    }

    private void assertReadOnlyMode(Rectangle area) {
        assertNull(canvas.find("chat_temporary"));
        assertTrue(Arrays.stream(pixels(area)).anyMatch(pixel -> (pixel >> 16 & 255) > 150), "mode label");
    }

    private int[] rowMode(int id) {
        var row = button("chat_pick_" + id);
        return pixels(new Rectangle(row.x + row.width - 110, row.y + 28, 96, 22));
    }

    private int[] pixels(Rectangle area) {
        return canvas.frame.getRGB(area.x, area.y, area.width, area.height, null, 0, area.width);
    }

    private Rectangle button(String id) {
        var item = canvas.find(id);
        assertNotNull(item, id);
        assertTrue(item.nativeOnly(), id);
        var area = new Rectangle(item.x(), item.y(), item.w(), item.h());
        assertTrue(canvas.controls.stream().filter(c -> !id.equals(c.id()))
                .noneMatch(c -> area.intersects(c.x(), c.y(), c.w(), c.h())), id);
        assertEquals(id, canvas.hit((int) area.getCenterX(), (int) area.getCenterY()));
        return area;
    }

    private void click(String id) {
        canvas.paint(room);
        var area = button(id);
        var point = JSON.createObjectNode().put("x", (int) area.getCenterX()).put("y", (int) area.getCenterY());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }
}
