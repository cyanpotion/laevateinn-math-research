package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Drive the rendered shelf and chat controls with a reply still in flight. All material is synthetic. */
final class StudioConversationContinuityTest {
    private record Request(String account, JsonNode body) {}
    private final List<Request> sent = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Void> release = new CompletableFuture<>();
    private ResearchSession room;

    private void answer(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (exchange.getRequestURI().getPath().equals("/v1/models")) {
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write("""
                        {"models":[{"slug":"gpt-6-astra","display_name":"Astra","visibility":"list",
                          "supported_reasoning_levels":["xhigh","high"]},
                          {"slug":"discussion","display_name":"Discussion","visibility":"list",
                          "supported_reasoning_levels":["high","medium"]}]}
                        """.getBytes(UTF_8));
                return;
            }
            sent.add(new Request(exchange.getRequestHeaders().getFirst("Authorization"),
                    JSON.readTree(exchange.getRequestBody())));
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            if (sent.size() == 1) {
                exchange.getResponseBody().write("""
                        data: {"type":"response.output_text.delta","delta":"临时预览"}

                        """.getBytes(UTF_8));
                exchange.getResponseBody().flush();
                release.orTimeout(30, TimeUnit.SECONDS).join();
            }
            exchange.getResponseBody().write("""
                    data: {"type":"response.completed","response":{"status":"completed","output":[
                    data: {"type":"message","role":"assistant","status":"completed","content":[
                    data: {"type":"output_text","text":"答复%d"}]}]}}

                    """.formatted(sent.size()).getBytes(UTF_8));
        }
    }

    private void click(String... ids) {
        for (String id : ids) {
            var button = room.state().required("controls").valueStream()
                    .filter(c -> id.equals(c.path("id").asText())).findFirst()
                    .orElseThrow(() -> new AssertionError(id + " on " + room.screen));
            var point = JSON.createObjectNode().put("x", button.required("x").asInt()).put("y", button.required("y").asInt());
            if (id.equals("approval_confirm")) {
                assertTrue(button.required("nativeOnly").asBoolean());
                assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
            }
            assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
        }
    }

    private void await(BooleanSupplier done) throws InterruptedException {
        while (!done.getAsBoolean()) {
            room.tick();
            Thread.sleep(5);
        }
    }

    private void check(int number, UUID account, String model, String effort, String... messages) {
        assertEquals(number, sent.size());
        var call = sent.getLast();
        assertEquals("Bearer synthetic-" + account, call.account());
        assertEquals(model, call.body().required("model").asText());
        assertEquals(effort, call.body().at("/reasoning/effort").asText());
        var expected = JSON.createArrayNode();
        for (int i = 0; i < messages.length; i++) {
            expected.addObject().put("role", i % 2 == 0 ? "user" : "assistant").put("content", messages[i]);
        }
        assertEquals(expected, call.body().required("input"));
        String payload = call.body().toString();
        for (String local : List.of("PRIVATE", "paper-a", "paper-b", "临时预览")) {
            assertFalse(payload.contains(local), local);
        }
    }

    @Test @Timeout(75)
    void switchPapersAndModelsDuringAReplyThenResumeWithAnotherLoginWithoutBlankHistory(@TempDir Path home)
            throws Exception {
        var store = new PaperStore(home.resolve("researches"));
        store.create("paper-a", "PRIVATE first paper");
        store.create("paper-b", "PRIVATE second paper");
        store.saveDraft("paper-a", "PRIVATE first draft", null);
        store.saveDraft("paper-b", "PRIVATE second draft", null);
        store.saveDraft("paper-b", "PRIVATE revised draft", null);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", this::answer);
        server.start();
        var profile = home.resolve("profile");
        try (var session = new ResearchSession(home, profile, false,
                SyntheticAdvisor.open(home, profile, server.getAddress().getPort()))) {
            room = session;
            room.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
            var a = room.advisor.addAccount("账号甲");
            var b = room.advisor.addAccount("账号乙");
            room.advisor.login(a);
            room.advisor.login(b);
            await(() -> !room.advisor.listModels().isEmpty());
            click("library", "book_0", "chat");
            assertEquals("paper-a", room.paper.id());
            int thread = room.chatInputScope();
            room.chatText("原题");
            var files = room.chat.attachments();
            await(() -> !files.busy());
            assertEquals(1, files.count(), files.notice());
            assertEquals("PRIVATE first draft", files.automatic().text(1));
            click("chat_attachments", "chat_attach_0", "chat_attach_done");
            assertTrue(files.documents().isEmpty());
            click("chat_send");
            assertTrue(sent.isEmpty());
            click("approval_confirm");
            assertFalse(room.approval.showing());
            await(() -> !room.chat.partial.isEmpty() || !room.chat.busy());
            assertEquals("临时预览", room.chat.partial.toString());
            room.chatText("切换后继续");
            click("chat_model", "choice_1", "chat_effort", "choice_1", "chat_close", "library", "book_1");
            assertEquals("paper-b", room.paper.id());
            assertEquals(2, room.state().required("edition").asInt());
            click("older", "chat");
            assertEquals(1, room.state().required("edition").asInt());
            assertNotEquals(thread, room.chatInputScope());
            assertFalse(room.chat.busy());
            assertTrue(room.chat.anyBusy());
            assertTrue(room.chat.blankDraft());
            assertTrue(room.chat.partial.isEmpty());
            await(() -> !room.chat.attachments().busy());
            assertEquals(1, room.chat.attachments().count());
            click("chat_history", "chat_pick_" + thread);
            assertEquals(thread, room.chatInputScope());
            assertTrue(room.chat.busy());
            // Returning through history must not attach the newly visited paper.
            assertFalse(room.chat.attachments().busy());
            assertTrue(room.chat.attachments().documents().isEmpty());
            check(1, a, "gpt-6-astra", "xhigh", "原题");
            release.complete(null);
            await(() -> !room.chat.busy());
            assertEquals("切换后继续", room.chat.input.text());
            assertTrue(room.chat.attachments().documents().isEmpty());
            click("chat_send");
            await(() -> !room.chat.busy());
            check(2, a, "discussion", "medium", "原题", "答复1", "切换后继续");

            room.chatText("再问一次");
            click("chat_login", "account_up_1");
            await(() -> !room.accounts.saving() && b.equals(room.advisor.selectedAccount().orElse(null))
                    && !room.advisor.listModels().isEmpty());
            click("chat", "chat_send", "approval_cancel");
            assertEquals(thread, room.chatInputScope());
            assertEquals("再问一次", room.chat.input.text());
            assertEquals(2, sent.size());
            click("chat_send", "approval_confirm");
            await(() -> !room.chat.busy());
            check(3, b, "discussion", "medium", "原题", "答复1", "切换后继续", "答复2", "再问一次");

            for (int i = 0; i < 10; i++) {
                int previous = room.chatInputScope();
                click("chat_new");
                assertNotEquals(previous, room.chatInputScope());
                room.chatText("  ");
            }
            click("chat_history");
            var history = room.state();
            assertEquals(1, history.required("chatSessions").asInt());
            assertEquals(0, history.required("chatTurns").asInt());
            var controls = history.required("controls").valueStream().map(c -> c.path("id").asText()).toList();
            assertEquals(List.of("chat_pick_" + thread), controls.stream().filter(id -> id.startsWith("chat_pick_")).toList());
            assertFalse(controls.contains("chat_delete"));
            click("chat_pick_" + thread);
            assertEquals(3, room.state().required("chatContext").asInt());
            room.chatText("回到原题");
            click("chat_send");
            await(() -> !room.chat.busy());
            check(4, b, "discussion", "medium",
                    "原题", "答复1", "切换后继续", "答复2", "再问一次", "答复3", "回到原题");

            // The new account can send a newly chosen file without replaying the other conversation.
            click("chat_new");
            var note = Files.writeString(home.resolve("notes.txt"), "乙的新笔记");
            var fresh = room.chat.attachments();
            fresh.chooser = reply -> reply.complete(List.of(note), "");
            click("chat_attachments", "chat_files");
            await(() -> !fresh.busy());
            click("chat_attach_done");
            room.chatText("读这份笔记");
            click("chat_send");
            assertFalse(room.approval.showing());
            await(() -> !room.chat.busy());
            assertEquals(5, sent.size());
            assertEquals("Bearer synthetic-" + b, sent.getLast().account());
            var input = sent.getLast().body().required("input");
            assertEquals(1, input.size());
            assertTrue(input.toString().contains("乙的新笔记"));
            assertFalse(input.toString().contains("切换后继续"));
        } finally {
            release.complete(null);
            server.stop(0);
        }
    }
}
