package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpExchange;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.LoopbackAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.SinglePaperSteeringJourneyTest.*;
import static com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest.runLocal;
import static com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest.stream;
import static com.xenoamess.cyan_potion.laevateinn.codex.CodexWebSearchProbeTest.chatResponse;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
class DoctorChatSteeringJourneyTest {
    @Test void enterSteersTheCurrentAnswerAndControlEnterWaitsForTheNextTurn(@TempDir Path home) throws Exception {
        Path installed = install(home);
        Path profile = home.resolve("profile");
        StudioUsageNotice.remember(profile);
        var book = new Notebook(home, profile);
        var accounts = SyntheticAccounts.open(profile);
        var owner = accounts.add("offline");
        accounts.login(owner);
        accounts.select(owner);
        var requests = new LinkedBlockingQueue<HttpExchange>();
        runLocal(home.resolve("native"), accounts.accessToken(owner), requests::add, server -> {
            var binding = new LoopbackAdvisor();
            var advisor = binding.open(accounts, owner, installed, book.rules(), server);
            try (var room = new ResearchSession(home, profile, true, advisor)) {
                room.accounts.refresh.close();
                room.nativeEditor();
                click(room, "chat");
                click(room, "chat_search");
                assertFalse(room.chat.dialogue.autoSearch());
                room.chatText("讲讲树。");
                click(room, "chat_send");
                assertTrue(room.chat.busy(), room.chat.hint);
                try (var first = requests.poll(60, TimeUnit.SECONDS)) {
                    var request = read(first, owner);
                    assertTrue(request.toString().contains("讲讲树。"));
                    stream(first, partial("original", "OLD_PREVIEW"));
                    var active = server.pendingTurn().orElseThrow();
                    room.chatText("只讲一个顶点的情况。");
                    room.chatKey(GLFW_KEY_ENTER, 0);
                    room.chatText("再聊聊环。");
                    room.chatKey(GLFW_KEY_ENTER, GLFW_MOD_CONTROL);
                    assertEquals(1, room.chat.queued(), room.chat.hint);
                    try (var replacement = requests.poll(15, TimeUnit.SECONDS)) {
                        var wire = read(replacement, owner);
                        assertTrue(server.canAwait(active));
                        assertEquals(request.path("prompt_cache_key"), wire.path("prompt_cache_key"));
                        assertTrue(wire.toString().contains("只讲一个顶点的情况。"));
                        assertFalse(wire.toString().contains("再聊聊环。"));
                        stream(replacement, chatResponse("只有一个顶点，没有边。", null, null));
                    }
                }
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                while (requests.isEmpty() && room.chat.busy() && System.nanoTime() < deadline) {
                    room.tick();
                    Thread.sleep(10);
                }
                try (var next = requests.poll()) {
                    assertNotNull(next, room.chat.hint);
                    String body = read(next, owner).toString();
                    assertTrue(body.contains("再聊聊环。") && body.contains("只有一个顶点，没有边。"));
                    assertFalse(body.contains("OLD_PREVIEW"));
                    stream(next, chatResponse("三个顶点可以形成三角形。", null, null));
                }
                deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                while (room.chat.busy() && System.nanoTime() < deadline) {
                    room.tick();
                    Thread.sleep(10);
                }
                assertFalse(room.chat.busy(), room.chat.hint);
                assertEquals(List.of(new Turn("讲讲树。\n\n只讲一个顶点的情况。", "只有一个顶点，没有边。"),
                        new Turn("再聊聊环。", "三个顶点可以形成三角形。")), room.chat.dialogue.turns());
                assertTrue(requests.isEmpty());
            }
        });
    }
}
