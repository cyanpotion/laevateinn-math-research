package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;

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

    @Test void languageSwitchAndSeparateDraftPreserveOlderHistoryByteForByte() throws Exception {
        try (var room = open()) {
            turn(room, "Why three?", "因为有三个顶点。");
        }
        byte[] old = ProfileFiles.readChats(profile()).orElseThrow();
        assertTrue(new String(old, UTF_8).startsWith("chat-history-v6\t"));
        try (var room = open()) {
            room.language.switchLanguage(profile());
            assertTrue(room.language.english());
            var d = room.chat.dialogue;
            d.create();
            d.draft("新问题 Δ = 3");
            assertTrue(d.saveDraft());
        }
        byte[] mixed = ProfileFiles.readChats(profile()).orElseThrow();
        assertTrue(new String(mixed, UTF_8).startsWith("chat-history-v7\t"));
        assertTrue(StudioChatArchive.decode(mixed).contains(StudioChatArchive.decode(old).getFirst()));
        try (var room = open()) {
            assertTrue(room.language.english());
            var d = room.chat.dialogue;
            assertEquals(2, d.threadCount());
            assertTrue(d.select(d.threads().stream().filter(StudioDialogue.ThreadInfo::draftOnly)
                    .findFirst().orElseThrow().id()));
            assertEquals("新问题 Δ = 3", d.draft());
            assertFalse(d.anyRunning());
            room.language.switchLanguage(profile());
            d.remove();
        }
        assertArrayEquals(old, ProfileFiles.readChats(profile()).orElseThrow());
    }

    @Test void explicitDraftSurvivesWithoutCreatingAnAnswerAndCanBeCleared() throws Exception {
        try (var room = open()) {
            room.chatText("A question still in my notebook");
            room.chatKey(org.lwjgl.glfw.GLFW.GLFW_KEY_S, org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL);
            assertTrue(room.chat.dialogue.hasSavedDraft(room.chat.dialogue.current()));
        }
        var bytes = ProfileFiles.readChats(profile()).orElseThrow();
        assertTrue(new String(bytes, UTF_8).startsWith("chat-history-v7\t"));
        try (var room = open()) {
            var dialogue = room.chat.dialogue;
            assertEquals(1, dialogue.threadCount());
            assertTrue(dialogue.draft().isEmpty());
            room.chat.press(room, "chat_history");
            room.chat.press(room, "chat_pick_" + dialogue.threads().getFirst().id());
            assertEquals("A question still in my notebook", room.chat.input.text());
            assertFalse(room.chat.busy());
            assertTrue(dialogue.context().isEmpty());
            dialogue.draft("");
        }
        try (var room = open()) { assertEquals(0, room.chat.dialogue.threadCount()); }
    }

    @Test void onlyExplicitSafeTextIsRecoverableAndQueuedTextIsNeverReplayed() throws Exception {
        try (var room = open()) {
            var d = room.chat.dialogue;
            d.draft("email: private@example.org");
            assertFalse(d.saveDraft());
            d.toggleTemporary();
            d.draft("secret temporary draft");
            assertFalse(d.saveDraft());
            d.create();
            turn(room, "Completed", "Verified");
            var ticket = d.begin(room, "Original");
            d.checkpoint(ticket, "Original\n\nQueued question");
            assertTrue(d.completed(room, ticket, "Result", List.of(), true, "Queued question"));
        }
        var bytes = ProfileFiles.readChats(profile()).orElseThrow();
        assertFalse(new String(bytes, UTF_8).contains("secret temporary draft"));
        try (var room = open()) {
            var d = room.chat.dialogue;
            assertTrue(d.select(d.threads().getFirst().id()));
            assertEquals("Queued question", d.draft());
            assertEquals(List.of(new Turn("Completed", "Verified"), new Turn("Original", "Result")), d.context());
            var interrupted = d.begin(room, "Another");
            d.checkpoint(interrupted, "Another\n\nStill waiting");
        }
        try (var room = open()) {
            var d = room.chat.dialogue;
            assertTrue(d.select(d.threads().getFirst().id()));
            assertEquals("Another\n\nStill waiting", d.draft());
            assertEquals(2, d.context().size());
            assertFalse(d.anyRunning());
            d.remove();
        }
        assertTrue(StudioChatArchive.decode(ProfileFiles.readChats(profile()).orElseThrow()).isEmpty());
    }

    @Test void sameRegistrationKeepsHistorySourcesAndPreferencesUntilDeleted() throws Exception {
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
            assertFalse(dialogue.needsConsent(room));
            dialogue.toggleHistory();
            turn(room, "只发本条", "只答本条");
            dialogue.toggleHistory();
            assertFalse(dialogue.needsConsent(room));
            dialogue.remove();
        }
        try (var room = open()) {
            assertEquals(0, room.chat.dialogue.threadCount());
        }
        assertTrue(StudioChatArchive.decode(ProfileFiles.readChats(profile()).orElseThrow()).isEmpty());
    }

    @Test void legacyHistoryWithUnknownRecipientStillRequiresSharingReview() throws Exception {
        var now = Instant.now();
        var legacy = new StudioChatArchive.Entry(now, now, new Advisor.Choice("chosen", "high"), true, true,
                List.of(new Turn("旧提问", "旧回答")),
                List.of(new StudioDialogue.Sources(List.of(), false)));
        ProfileFiles.updateChats(profile(), ignored -> StudioChatArchive.encode(List.of(legacy)));
        StudioUsageNotice.remember(profile());
        try (var room = open()) {
            var dialogue = room.chat.dialogue;
            room.chat.press(room, "chat_history");
            room.chat.press(room, "chat_pick_" + dialogue.threads().getFirst().id());
            assertTrue(dialogue.needsConsent(room));
            room.chatText("继续谈谈");
            room.chat.press(room, "chat_send");
            assertTrue(room.approval.showing(), room.chat.hint);
            assertFalse(room.chat.busy());
            room.approval.press(room, "approval_cancel");
            assertEquals("继续谈谈", dialogue.draft());
            dialogue.toggleHistory();
            turn(room, "只发新问题", "新回答");
        }
        try (var room = open()) {
            var dialogue = room.chat.dialogue;
            assertTrue(dialogue.select(dialogue.threads().getFirst().id()));
            assertFalse(dialogue.needsConsent(room));
            dialogue.toggleHistory();
            assertTrue(dialogue.needsConsent(room));
        }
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
            assertFalse(dialogue.needsConsent(room));
            assertEquals(4, dialogue.turns().size());
            assertEquals(vector, dialogue.turns().get(1).answer());
            assertEquals(followUp, dialogue.turns().get(2).question());
            assertEquals(List.of(dialogue.turns().getLast()), dialogue.context());
            assertEquals("新问题。", dialogue.context().getFirst().question());
            assertTrue(dialogue.storageNotice().contains("缺口"));
        }
    }

    @Test void privateAnswerDoesNotSpliceTheTailOntoTheSavedContext() throws Exception {
        try (var room = open()) {
            turn(room, "保留这条", "这条可以保存");
            turn(room, "第二问", "password: hidden");
            turn(room, "新的话题", "后续内容");
            room.chat.dialogue.begin(room, "未完成的请求");
            room.chat.partial.append("流式片段");
        }
        var bytes = ProfileFiles.readChats(profile()).orElseThrow();
        var saved = StudioChatArchive.decode(bytes).getFirst();
        assertEquals(2, saved.turns().size());
        assertEquals(Set.of(1), saved.gaps());
        assertEquals("保留这条", saved.turns().getFirst().question());
        assertEquals("后续内容", saved.turns().getLast().answer());
        for (String marker : List.of("hidden", "第二问", "未完成的请求", "流式片段"))
            assertFalse(new String(bytes, UTF_8).contains(marker));
        try (var room = open()) {
            var dialogue = room.chat.dialogue;
            assertTrue(dialogue.select(dialogue.threads().getFirst().id()));
            assertEquals(saved.turns(), dialogue.turns());
            assertEquals(List.of(saved.turns().getLast()), dialogue.context());
            turn(room, "继续", "可以");
            assertEquals(2, dialogue.context().size());
        }
        var continued = StudioChatArchive.decode(ProfileFiles.readChats(profile()).orElseThrow()).getFirst();
        assertEquals(Set.of(1), continued.gaps());
        assertEquals(3, continued.turns().size());
    }

    @Test void leadingRepeatedAndTrailingGapsKeepSourcesAlignedAndResetReplayAfterRestart() throws Exception {
        var visible = "https://example.test/visible";
        var omitted = "https://example.test/omitted";
        StudioDialogue.TurnTimes times;
        try (var room = open()) {
            var dialogue = room.chat.dialogue;
            turn(room, "隐私前缀", "token: hidden");
            var question = dialogue.begin(room, "同一个问题");
            dialogue.openedPages(question, List.of(visible));
            assertTrue(dialogue.completed(room, question, "保存回答", List.of(visible)));
            times = dialogue.times(1);
            assertTrue(dialogue.completed(room, dialogue.begin(room, "同一个问题"), "password: hidden", List.of(omitted)));
            turn(room, "隐私后缀", "token: hidden");
            assertTrue(dialogue.context().isEmpty());
        }
        byte[] bytes = ProfileFiles.readChats(profile()).orElseThrow();
        var entry = StudioChatArchive.decode(bytes).getFirst();
        assertEquals(Set.of(0, 1), entry.gaps());
        assertEquals(1, entry.turns().size());
        for (String marker : List.of("隐私前缀", "隐私后缀", "hidden", omitted)) {
            assertFalse(new String(bytes, UTF_8).contains(marker));
        }
        try (var room = open()) {
            var dialogue = room.chat.dialogue;
            assertTrue(dialogue.select(dialogue.threads().getFirst().id()));
            assertTrue(dialogue.context().isEmpty());
            assertFalse(dialogue.needsConsent(room));
            assertEquals(List.of(visible), dialogue.sources(0));
            assertEquals(Set.of(visible), dialogue.openedPages(0));
            assertEquals(times, dialogue.times(0));
            turn(room, "另一个问题", "另一个回答");
            assertEquals(1, dialogue.context().size());
        }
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

    @Test void reopensOnlyPublicEventsOfCompletedPersistentPairsWithTheirOriginalTimes() throws Exception {
        List<StudioChatActivity.Event> publicEvents;
        try (var room = open()) {
            var dialogue = room.chat.dialogue;
            var first = dialogue.begin(room, "讲解这份资料");
            dialogue.activity(first, "读取附件", "附件 1  ·  提取文字  ·  页码 [2, 3]");
            dialogue.activity(first, "已读取", "本轮附件 1  ·  第 2 页 / 共 3 页  ·  已提供文字");
            dialogue.activity(first, "检索", "几何与拓扑");
            dialogue.activity(first, "打开网页", "https://example.test/geometry");
            dialogue.activity(first, "公开摘要", "正在对照两个结论");
            dialogue.activity(first, "进度说明", "password: hidden");
            dialogue.activity(first, "打开网页", "https://example.test/note?private=hidden");
            dialogue.activity(first, "未批准事件", "不可保存的附件正文");
            dialogue.activity(first, "读取附件", "附件 1  ·  附件正文");
            dialogue.activity(first, "读取提示", "C:\\private\\hidden.pdf");
            publicEvents = dialogue.activityFor(first).archive();
            assertEquals(5, publicEvents.size());
            assertTrue(dialogue.completed(room, first, "这是第一份解答"));
            var secret = dialogue.begin(room, "不存这一轮");
            dialogue.activity(secret, "检索", "仅私密轮次");
            assertTrue(dialogue.completed(room, secret, "token: hidden"));
            var second = dialogue.begin(room, "同一主题");
            dialogue.activity(second, "进度说明", "第二份公开说明");
            assertTrue(dialogue.completed(room, second, "这是后续解答"));
            var cancelled = dialogue.begin(room, "取消的提问");
            dialogue.activity(cancelled, "检索", "取消的活动");
            dialogue.cancel();
            dialogue.create();
            dialogue.toggleTemporary();
            var temporary = dialogue.begin(room, "临时提问");
            dialogue.activity(temporary, "检索", "临时检索");
            assertTrue(dialogue.completed(room, temporary, "临时回答"));
        }
        byte[] bytes = ProfileFiles.readChats(profile()).orElseThrow();
        var text = new String(bytes, UTF_8);
        assertTrue(text.startsWith("chat-history-v6"));
        for (String marker : List.of("hidden", "仅私密轮次", "临时检索", "取消的活动", "未批准事件", "附件正文")) {
            assertFalse(text.contains(marker));
        }
        assertArrayEquals(bytes, StudioChatArchive.encode(StudioChatArchive.decode(bytes)));
        try (var room = open()) {
            var dialogue = room.chat.dialogue;
            assertTrue(dialogue.select(dialogue.threads().getFirst().id()));
            assertEquals(publicEvents, dialogue.activity(0).archive());
            assertTrue(dialogue.activity(1).summary().contains("第二份公开说明"));
            assertNull(dialogue.activity(2));
            assertTrue(dialogue.sources(0).isEmpty());
            assertTrue(dialogue.openedPages(0).isEmpty());
            assertFalse(dialogue.searched(0));
            assertEquals(List.of(dialogue.turns().getLast()), dialogue.context());
            assertEquals("这是后续解答", dialogue.context().getFirst().answer());
            assertFalse(room.state().toString().contains("几何与拓扑"));
        }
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
