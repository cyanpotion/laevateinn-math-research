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

    private static String ask(boolean async) throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        String args = async ? "{\"questions\":[{\"title\":\"Then?\",\"options\":[\"Walk\",\"Wait\"]}]}"
                : "{\"questions\":[{\"id\":\"color\",\"header\":\"Test\",\"question\":\"Which?\","
                + "\"options\":[{\"label\":\"Mint\",\"description\":\"Green\"},{\"label\":\"Sand\",\"description\":\"Warm\"}]}]}";
        var tool = json.createObjectNode().put("type", "function_call").put("call_id", async ? "later" : "now")
                .put("name", async ? "request_user_input_async" : "request_user_input").put("arguments", args);
        return """
                data: {"type":"response.created","response":{"id":"resp_%1$s","status":"in_progress"}}

                data: {"type":"response.output_item.done","output_index":0,"item":%2$s}

                data: {"type":"response.completed","response":{"id":"resp_%1$s","status":"completed","output":[],"usage":{"input_tokens":11,"input_tokens_details":{"cached_tokens":2},"output_tokens":7,"output_tokens_details":{"reasoning_tokens":3},"total_tokens":18}}}

                """.formatted(async ? "later" : "now", tool);
    }

    private static void answer(ResearchSession room, int choice) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        do {
            room.tick();
            Thread.sleep(5);
        } while (room.questions.count() == 0 && System.nanoTime() < deadline);
        assertEquals(1, room.questions.count(), room.chat.hint);
        click(room, "questions_open");
        click(room, "questions_choice_" + choice);
        click(room, "questions_send");
        while (room.questions.count() > 0 && System.nanoTime() < deadline) {
            room.tick();
            Thread.sleep(5);
        }
        assertEquals(0, room.questions.count(), "unconfirmed reply");
    }

    @Test void bothQuestionRoutesUseTheOriginalLiveConversation(@TempDir Path home) throws Exception {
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
            var advisor = new LoopbackAdvisor().open(accounts, owner, installed, book.rules(), server);
            try (var room = new ResearchSession(home, profile, true, advisor)) {
                room.accounts.refresh.close();
                room.nativeEditor();
                click(room, "chat");
                click(room, "chat_search");
                room.chatText("Ask about the path.");
                click(room, "chat_send");
                try (var first = requests.poll(30, TimeUnit.SECONDS)) {
                    assertTrue(read(first, owner).path("tools").toString().contains("request_user_input_async"));
                    stream(first, ask(false));
                }
                answer(room, 1);
                try (var second = requests.poll(15, TimeUnit.SECONDS)) {
                    assertTrue(read(second, owner).toString().contains("\\\"answers\\\":[\\\"Sand\\\"]"));
                    stream(second, ask(true));
                }
                // Codex must continue before a player has seen or answered the second card.
                try (var third = requests.poll(15, TimeUnit.SECONDS)) {
                    assertTrue(read(third, owner).toString().contains("accepted"));
                    stream(third, partial("waiting", "PREVIEW"));
                    answer(room, 0);
                    try (var fourth = requests.poll(15, TimeUnit.SECONDS)) {
                        var text = read(fourth, owner).toString();
                        assertTrue(text.contains("send_user_message_question_reply") && text.contains("Walk"));
                        stream(fourth, chatResponse("All done.", null, null));
                    }
                }
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                while (room.chat.busy() && System.nanoTime() < deadline) {
                    room.tick();
                    Thread.sleep(5);
                }
                assertFalse(room.chat.busy(), room.chat.hint);
                var saved = room.chat.dialogue.turns().getLast();
                assertTrue(saved.question().contains("Sand") && saved.question().contains("Walk"));
                assertEquals("All done.", saved.answer());
                assertTrue(requests.isEmpty());
            }
        });
    }
}
