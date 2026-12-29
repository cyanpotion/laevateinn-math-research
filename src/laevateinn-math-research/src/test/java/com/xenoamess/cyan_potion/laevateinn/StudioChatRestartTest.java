package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class StudioChatRestartTest {
    @TempDir Path home;

    private Path profile() { return home.resolve("profile"); }

    private ResearchSession open() throws Exception {
        var advisor = SyntheticAdvisor.open(home, profile(), 0);
        var room = new ResearchSession(home, profile(), false, advisor);
        room.accounts.refresh.close();
        var account = advisor.profiles().isEmpty() ? advisor.addAccount("演示甲") : advisor.profiles().getFirst().id();
        advisor.login(account);
        advisor.followPriority();
        advisor.seedModels(advisor.profiles().getFirst(), List.of(
                new Model("gpt-6-astra", "Default", List.of("xhigh")),
                new Model("chosen", "Chat", List.of("high"))));
        room.chat.open(room);
        return room;
    }

    private static void turn(ResearchSession room, String question, String answer) {
        var dialogue = room.chat.dialogue;
        assertTrue(dialogue.completed(room, dialogue.begin(room, question), answer));
    }

    @Test void restoredHistoryRequiresPreviewAndKeepsSourcesAndPreferencesUntilDeleted() throws Exception {
        StudioDialogue.ThreadInfo first;
        String page = "https://arxiv.org/abs/2502.17655";
        try (var room = open()) {
            var dialogue = room.chat.dialogue;
            dialogue.choice(new Advisor.Choice("chosen", "high"));
            var ticket = dialogue.begin(room, "一个问题");
            dialogue.openedPages(ticket, List.of(page));
            assertTrue(dialogue.completed(room, ticket, "一个回答", List.of(page)));
            dialogue.toggleSearch();
            for (int i = 2; i <= 42; i++) turn(room, "再问" + i, "接着答" + i);
            first = dialogue.threads().getFirst();
            dialogue.draft("不保存草稿");
            dialogue.create();
            dialogue.toggleTemporary();
            turn(room, "不保存提问", "不保存回答");
            dialogue.toggleTemporary();
            assertTrue(dialogue.temporary());
        }
        var data = new String(ProfileFiles.readChats(profile()).orElseThrow(), UTF_8);
        assertFalse(data.contains("不保存"));
        assertFalse(data.contains("演示甲"));
        try (var room = open()) {
            var dialogue = room.chat.dialogue;
            assertFalse(room.chat.busy());
            assertTrue(dialogue.turns().isEmpty());
            assertEquals(1, dialogue.threadCount());
            var info = dialogue.threads().getFirst();
            assertEquals(first.startedAt(), info.startedAt());
            assertEquals(first.updatedAt(), info.updatedAt());
            assertEquals(first.title(), info.title());
            room.chat.press(room, "chat_history");
            room.chat.press(room, "chat_pick_" + info.id());
            assertEquals(42, dialogue.context().size());
            assertEquals("接着答42", dialogue.turns().getLast().answer());
            assertEquals(List.of(page), dialogue.sources(0));
            assertEquals(java.util.Set.of(page), dialogue.openedPages(0));
            assertTrue(dialogue.openedPages(1).isEmpty());
            assertTrue(dialogue.searched(0));
            assertFalse(dialogue.autoSearch());
            assertEquals(new Advisor.Choice("chosen", "high"), dialogue.choice());
            assertTrue(dialogue.restored());
            assertTrue(dialogue.needsConsent(room));
            room.chatText("继续谈谈");
            room.chat.press(room, "chat_send");
            assertTrue(room.approval.showing(), room.chat.hint);
            assertFalse(room.chat.busy());
            room.approval.press(room, "approval_cancel");
            assertEquals("继续谈谈", dialogue.draft());
            dialogue.toggleHistory();
            assertFalse(dialogue.needsConsent(room));
            dialogue.remove();
        }
        try (var room = open()) {
            assertEquals(0, room.chat.dialogue.threadCount());
        }
        assertTrue(StudioChatArchive.decode(ProfileFiles.readChats(profile()).orElseThrow()).isEmpty());
    }

    @Test void compactTexRowsDoNotCutOffTheRestoredConversation() throws Exception {
        String vector = "\\begin{pmatrix}1\\\\-2\\\\3\\end{pmatrix}";
        String followUp = "换成 \\begin{bmatrix}x_1+y_1\\\\x_2+y_2\\\\x_3+y_3\\end{bmatrix} 呢？";
        try (var room = open()) {
            turn(room, "讨论向量的长度。", "先看一个例子。");
            turn(room, "给出列向量。", vector);
            assertEquals(2, room.chat.dialogue.context().size());
            turn(room, followUp, "取各分量平方和的平方根。");
            turn(room, "再举个例子。", "\\begin{pmatrix}1\\\\server\\share\\end{pmatrix}");
            assertTrue(room.chat.dialogue.context().isEmpty());
            turn(room, "新问题。", "另举一个例子。");
            assertEquals(1, room.chat.dialogue.context().size());
        }
        try (var room = open()) {
            var dialogue = room.chat.dialogue;
            assertTrue(dialogue.select(dialogue.threads().getFirst().id()));
            assertTrue(dialogue.needsConsent(room));
            assertEquals(3, dialogue.context().size());
            assertEquals(vector, dialogue.context().get(1).answer());
            assertEquals(followUp, dialogue.context().getLast().question());
            assertEquals(dialogue.context(), dialogue.turns());
        }
    }

    @Test void privateAnswerDoesNotSpliceTheTailOntoTheSavedContext() throws Exception {
        try (var room = open()) {
            turn(room, "保留这条", "这条可以保存");
            turn(room, "第二问", "password: hidden");
            turn(room, "接着第二问", "后续内容");
            room.chat.dialogue.begin(room, "未完成的请求");
            room.chat.partial.append("流式片段");
        }
        var bytes = ProfileFiles.readChats(profile()).orElseThrow();
        var saved = StudioChatArchive.decode(bytes).getFirst();
        assertEquals(1, saved.turns().size());
        assertEquals("保留这条", saved.turns().getFirst().question());
        for (String marker : List.of("hidden", "第二问", "后续内容", "未完成的请求", "流式片段"))
            assertFalse(new String(bytes, UTF_8).contains(marker));
    }

    @Test void anotherWindowCannotUndoDeletionWhenSavingPreferences() throws Exception {
        try (var room = open()) {
            turn(room, "删除测试", "完成");
        }
        var stale = new StudioChatStore(profile());
        var original = stale.load();
        assertEquals(1, original.size());
        try (var room = open()) {
            var dialogue = room.chat.dialogue;
            assertTrue(dialogue.select(dialogue.threads().getFirst().id()));
            dialogue.remove();
        }
        stale.save(original);
        stale.close();
        assertTrue(stale.notice().contains("未保存"), stale.notice());
        assertTrue(StudioChatArchive.decode(ProfileFiles.readChats(profile()).orElseThrow()).isEmpty());
    }

    @Test void failedAllocationInBackgroundWriterCannotHangProfileClose() throws Exception {
        var store = new StudioChatStore(profile());
        assertTrue(store.load().isEmpty());
        store.save(new java.util.AbstractList<>() {
            @Override public StudioChatArchive.Entry get(int index) { throw new OutOfMemoryError(); }
            @Override public int size() { return 1; }
        });
        var closing = Thread.ofVirtual().start(store::close);
        assertTrue(closing.join(java.time.Duration.ofSeconds(5)));
        assertTrue(store.notice().contains("内存不足"));
        assertTrue(ProfileFiles.readChats(profile()).isEmpty());
    }

    @Test void damageLeavesOriginalBytesUntouched() throws Exception {
        byte[] bad = {1, 2, 3};
        ProfileFiles.updateChats(profile(), ignored -> bad);
        try (var room = open()) {
            assertTrue(room.chat.storageNotice().contains("读取失败"));
            turn(room, "还可以聊天", "本次可见");
        }
        assertArrayEquals(bad, ProfileFiles.readChats(profile()).orElseThrow());
    }
}
