package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Reopen the same collection with synthetic registrations and no model endpoint. */
final class StudioChatPrivacyRestartTest {
    @TempDir Path home;

    private ResearchSession open(Path profile) throws Exception {
        var room = new ResearchSession(home, profile, false, SyntheticAdvisor.open(home, profile, 0));
        room.accounts.refresh.close();
        room.chat.open(room);
        return room;
    }

    private static void signIn(ResearchSession room, UUID account) throws Exception {
        room.advisor.login(account);
        room.advisor.followPriority();
        assertEquals(account, room.advisor.selectedAccount().orElseThrow());
        room.chat.sync(room);
    }

    private static void answer(ResearchSession room, String question, String reply, String page) {
        var dialogue = room.chat.dialogue;
        assertTrue(dialogue.completed(room, dialogue.begin(room, question), reply, List.of(page)));
    }

    @Test void sharedCollectionKeepsPlayersSeparateAndMasksUnopenedHistoryAfterLogout() throws Exception {
        Path first = home.resolve("first"), second = home.resolve("second");
        try (var room = open(first)) {
            UUID owner = room.advisor.addAccount("测试账号");
            signIn(room, owner);
            answer(room, "甲的私聊", "第一份回答", "https://example.test/first");
            assertTrue(room.advisor.logout(owner));
        }
        byte[] original = ProfileFiles.readChats(first).orElseThrow();
        try (var room = open(second)) {
            assertFalse(room.chat.dialogue.hasPrivateContent());
            assertTrue(ProfileFiles.readChats(second).isEmpty());
            signIn(room, room.advisor.addAccount("测试账号"));
            answer(room, "乙的私聊", "第二份回答", "https://example.test/second");
        }
        assertFalse(new String(ProfileFiles.readChats(second).orElseThrow(), UTF_8).contains("甲的私聊"));
        try (var room = open(first)) {
            var dialogue = room.chat.dialogue;
            assertFalse(room.advisor.signedIn());
            assertTrue(dialogue.turns().isEmpty());
            assertEquals(1, dialogue.threadCount());
            room.nativeCapture(() -> fail("Saved titles must be masked even before selecting a conversation"));
            byte[] mask = room.screenshot();
            assertThrows(IllegalArgumentException.class, () -> room.execute("press",
                    JSON.createObjectNode().put("id", "chat_history")));
            assertFalse(room.chat.history);
            room.chat.press(room, "chat_history");
            assertTrue(room.chat.history);
            assertFalse(room.state().toString().contains("甲的私聊"));
            assertArrayEquals(mask, room.screenshot());
            room.chat.press(room, "chat_pick_" + dialogue.threads().getFirst().id());
            assertEquals("甲的私聊", dialogue.turns().getFirst().question());
            assertArrayEquals(mask, room.screenshot());
        }
        assertArrayEquals(original, ProfileFiles.readChats(first).orElseThrow());
    }

    @Test void aRenewedLoginCannotCompleteTheOldRequestOrInheritConsentAfterRestart() throws Exception {
        Path profile = home.resolve("player");
        UUID a, b;
        try (var room = open(profile)) {
            var dialogue = room.chat.dialogue;
            a = room.advisor.addAccount("接收甲");
            b = room.advisor.addAccount("接收乙");
            signIn(room, a);
            answer(room, "只给甲", "甲的回答", "https://example.test/a");
            assertTrue(room.advisor.logout(a));
            signIn(room, b);
            assertTrue(dialogue.needsConsent(room));
            dialogue.toggleHistory();
            answer(room, "只给乙", "乙的回答", "https://example.test/b");
            Object pending = dialogue.begin(room, "已撤回的请求");
            assertTrue(room.advisor.logout(b));
            signIn(room, b);
            assertFalse(dialogue.completed(room, pending, "迟到的回答", List.of("https://example.test/late")));
            assertFalse(dialogue.includeHistory());
        }
        String archive = new String(ProfileFiles.readChats(profile).orElseThrow(), UTF_8);
        for (String marker : List.of("已撤回", "迟到", "/late", "接收甲", "接收乙", a.toString(), b.toString(),
                "same@example.test", "synthetic-")) assertFalse(archive.contains(marker));
        try (var room = open(profile)) {
            var dialogue = room.chat.dialogue;
            signIn(room, b);
            assertTrue(dialogue.select(dialogue.threads().getFirst().id()));
            assertEquals(2, dialogue.turns().size());
            assertFalse(dialogue.includeHistory());
            assertFalse(dialogue.needsConsent(room));
            dialogue.toggleHistory();
            assertTrue(dialogue.needsConsent(room));
            assertTrue(room.advisor.logout(b));
            signIn(room, a);
            assertTrue(dialogue.needsConsent(room));
        }
    }

    @Test void deletingTheMiddleConversationRemovesItsSavedPrefixAndSourcesOnly() throws Exception {
        Path profile = home.resolve("player");
        UUID owner;
        try (var room = open(profile)) {
            owner = room.advisor.addAccount("测试账号");
            signIn(room, owner);
            for (String marker : List.of("first", "removed", "last")) {
                room.chat.dialogue.create();
                answer(room, "相同标题", marker, "https://example.test/" + marker);
            }
        }
        var original = StudioChatArchive.decode(ProfileFiles.readChats(profile).orElseThrow());
        assertEquals(3, original.size());
        try (var room = open(profile)) {
            var dialogue = room.chat.dialogue;
            signIn(room, owner);
            assertTrue(dialogue.select(dialogue.threads().get(1).id()));
            assertEquals("removed", dialogue.turns().getFirst().answer());
            dialogue.toggleHistory();
            answer(room, "不保存这一轮", "password: hidden", "https://example.test/omitted");
            dialogue.draft("临时草稿");
            dialogue.remove();
        }
        try (var files = Files.list(profile.resolve("chat-history"))) {
            assertEquals(List.of(".profile.lock", "conversations.bin"),
                    files.map(file -> file.getFileName().toString()).sorted().toList());
        }
        assertEquals(0, Files.size(profile.resolve("chat-history/.profile.lock")));
        byte[] remaining = ProfileFiles.readChats(profile).orElseThrow();
        assertArrayEquals(StudioChatArchive.encode(List.of(original.getFirst(), original.getLast())), remaining);
        try (var room = open(profile)) {
            var dialogue = room.chat.dialogue;
            assertEquals(2, dialogue.threadCount());
            assertTrue(dialogue.select(dialogue.threads().getFirst().id()));
            assertEquals("last", dialogue.turns().getFirst().answer());
            assertTrue(dialogue.select(dialogue.threads().getLast().id()));
            assertEquals("first", dialogue.turns().getFirst().answer());
        }
    }
}
