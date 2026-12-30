package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

@Timeout(30)
final class StudioDialogueUsagePauseTest {
    @TempDir Path home;
    private HttpServer server;
    private ResearchSession room;
    private UUID owner, other;
    private volatile String latest = "gpt-6-astra";

    @BeforeEach void open() throws Exception {
        // A synthetic model catalog only. There is no inference endpoint.
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                byte[] body = """
                        {"models":[{"slug":"%s","display_name":"Test","visibility":"list",
                        "supported_reasoning_levels":["xhigh"]}]}
                        """.formatted(latest).getBytes(UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        var profile = home.resolve("profile");
        var roster = SyntheticAccounts.open(profile);
        owner = roster.add("First");
        other = roster.add("Second");
        roster.markUsageLimited(other);
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
        advisor.login(owner);
        advisor.login(other);
        advisor.selectAccount(owner);
        room.chat.open(room);
    }

    @AfterEach void close() {
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private void pause() throws Exception {
        SyntheticAccounts.open(home.resolve("profile")).markUsageLimited(owner);
        assertTrue(room.advisor.refreshUsagePause());
        room.tick();
        assertTrue(room.advisor.usageLimited());
    }

    @Test void pauseBlocksSendingButPreservesDraftsAndContextWhenTheSameModelReturns() throws Exception {
        var dialogue = room.chat.dialogue;
        int first = room.chatInputScope();
        assertTrue(dialogue.completed(room, dialogue.begin(room, "第一问"), "第一答"));
        room.chatText("第一份草稿");
        room.chat.press(room, "chat_new");
        int second = room.chatInputScope();
        room.chatText("第二份草稿");
        pause();
        assertEquals(second, room.chatInputScope());
        assertFalse(dialogue.available(room));
        room.chatKey(GLFW_KEY_ENTER, 0);
        assertFalse(room.chat.busy());
        assertEquals("第二份草稿", room.chat.input.text());
        assertThrows(IllegalStateException.class, () -> dialogue.begin(room, dialogue.draft()));
        room.chat.press(room, "chat_history");
        room.chat.press(room, "chat_pick_" + first);
        assertEquals("第一份草稿", room.chat.input.text());
        room.advisor.resumeAfterUsageCheck(owner);
        room.tick();
        assertTrue(dialogue.available(room));
        assertEquals(first, room.chatInputScope());
        assertEquals("第一份草稿", dialogue.draft());
        assertEquals(List.of(new Turn("第一问", "第一答")), dialogue.context());
    }

    @Test void switchingBetweenPausedAccountsKeepsTheEditedDraftAndDoesNotSendIt() throws Exception {
        pause();
        int first = room.chatInputScope();
        room.chatText("不能带到另一账号");
        room.chatText("的草稿");
        room.chatKey(GLFW_KEY_Z, GLFW_MOD_CONTROL);
        assertEquals("不能带到另一账号", room.chat.input.text());
        room.advisor.selectAccount(other);
        room.tick();
        assertFalse(room.chat.dialogue.available(room));
        assertEquals(first, room.chatInputScope());
        assertEquals("不能带到另一账号", room.chat.input.text());
        room.chatKey(GLFW_KEY_ENTER, 0);
        assertFalse(room.chat.busy());
        assertEquals("不能带到另一账号", room.chat.dialogue.draft());

        // The second registration has never had a visible catalog in this session.
        room.chatText("的草稿");
        room.advisor.resumeAfterUsageCheck(other);
        room.tick();
        assertEquals("不能带到另一账号的草稿", room.chat.input.text());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void pauseRevokesAnInFlightTurnEvenIfItsAnswerArrivesAfterRecovery(boolean recoverFirst) throws Exception {
        var dialogue = room.chat.dialogue;
        assertTrue(dialogue.completed(room, dialogue.begin(room, "第一问"), "第一答"));
        int first = dialogue.current();
        int background = dialogue.create();
        var otherTicket = dialogue.begin(room, "另一段对话");
        assertTrue(dialogue.select(first));
        var pending = dialogue.begin(room, "尚未完成的问题");
        room.chatText("下一问草稿");
        pause();
        assertFalse(dialogue.anyRunning());
        if (recoverFirst) room.advisor.resumeAfterUsageCheck(owner);
        assertFalse(dialogue.completed(room, pending, "迟到的答复"));
        assertFalse(dialogue.completed(room, otherTicket, "另一条答复"));
        if (!recoverFirst) room.advisor.resumeAfterUsageCheck(owner);
        room.tick();
        assertFalse(room.chat.busy());
        assertEquals("下一问草稿", room.chat.input.text());
        assertEquals(List.of(new Turn("第一问", "第一答")), dialogue.turns());
        assertEquals(dialogue.turns(), dialogue.context());
        assertTrue(dialogue.select(background));
        assertEquals("另一段对话", dialogue.draft());
        assertTrue(dialogue.turns().isEmpty());
    }

    @Test void aChangedDefaultAfterRecoveryKeepsTheConversation() throws Exception {
        room.chatText("只给原模型");
        pause();
        int paused = room.chatInputScope();
        latest = "gpt-7-astra";
        room.advisor.resumeAfterUsageCheck(owner);
        room.tick();
        assertEquals(latest, room.advisor.model());
        assertEquals(paused, room.chatInputScope());
        assertEquals("只给原模型", room.chat.input.text());
        assertFalse(room.chat.busy());
    }
}
