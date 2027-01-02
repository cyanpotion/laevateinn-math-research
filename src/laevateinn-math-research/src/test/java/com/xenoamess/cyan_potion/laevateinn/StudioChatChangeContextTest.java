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
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class StudioChatChangeContextTest {
    private record Request(String account, JsonNode body) {}
    private final List<Request> sent = new CopyOnWriteArrayList<>();
    private ResearchSession room;
    private volatile UUID second;

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            String account = exchange.getRequestHeaders().getFirst("Authorization");
            if (exchange.getRequestURI().getPath().equals("/v1/models")) {
                // Both accounts list the same models, but only the first offers medium on discussion.
                String levels = ("Bearer synthetic-" + second).equals(account) ? "\"high\"" : "\"high\",\"medium\"";
                byte[] catalog = """
                        {"models":[{"slug":"gpt-6-astra","display_name":"Astra","visibility":"list",
                          "supported_reasoning_levels":["xhigh","high"]},
                          {"slug":"discussion","display_name":"Discussion","visibility":"list",
                          "supported_reasoning_levels":[%s]}]}
                        """.formatted(levels).getBytes(UTF_8);
                exchange.sendResponseHeaders(200, catalog.length);
                exchange.getResponseBody().write(catalog);
                return;
            }
            var body = JSON.readTree(exchange.getRequestBody());
            sent.add(new Request(account, body));
            var output = JSON.createArrayNode();
            if (StudioDialogueTest.offersSearch(body)) {
                output.addObject().put("type", "web_search_call").put("status", "completed")
                        .putObject("action").put("type", "search").putArray("sources")
                        .addObject().put("type", "url").put("url", "https://example.test/source" + sent.size());
            }
            output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                    .putArray("content").addObject().put("type", "output_text").put("text", "答复" + sent.size());
            byte[] events = """
                    data: {"type":"response.completed","response":{"status":"completed","output":%s}}

                    """.formatted(output).getBytes(UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, events.length);
            exchange.getResponseBody().write(events);
        }
    }

    private void click(String... ids) {
        for (String id : ids) {
            var control = room.state().required("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                    .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen + " " + room.chat.hint));
            var point = JSON.createObjectNode()
                    .put("x", control.required("x").asInt()).put("y", control.required("y").asInt());
            assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
        }
    }

    private void await(BooleanSupplier done) throws InterruptedException {
        while (!done.getAsBoolean()) {
            room.tick();
            Thread.sleep(5);
        }
    }

    private void assertAttachedEdition(String expected) throws IOException, InterruptedException {
        var files = room.chat.attachments();
        await(() -> !files.busy());
        assertEquals(1, files.count(), files.notice());
        assertEquals(expected, files.automatic().text(1));
    }

    private void removeEdition() {
        click("chat_attachments", "chat_attach_0", "chat_attach_done");
        assertTrue(room.chat.attachments().documents().isEmpty());
    }

    private void received(UUID account, String model, String effort, boolean search, String... text) throws Exception {
        await(() -> !room.chat.busy());
        assertEquals((text.length + 1) / 2, sent.size(), room.chat.hint);
        var request = sent.getLast();
        assertEquals("Bearer synthetic-" + account, request.account());
        var body = request.body();
        assertEquals(model, body.required("model").asText());
        assertEquals(effort, body.at("/reasoning/effort").asText());
        StudioDialogueTest.assertInteractiveTools(body, search, false);
        var messages = JSON.createArrayNode();
        for (int i = 0; i < text.length; i++) {
            messages.addObject().put("role", i % 2 == 0 ? "user" : "assistant").put("content", text[i]);
        }
        assertEquals(messages, body.required("input"));
        for (String local : List.of("PRIVATE", "paper-a", "paper-b", "example.test")) {
            assertFalse(body.toString().contains(local), local);
        }
    }

    @Test @Timeout(60)
    void unsupportedEffortCannotSendOrApproveHistoryAfterChangingPapers(@TempDir Path home) throws Exception {
        var store = new PaperStore(home.resolve("researches"));
        store.create("paper-a", "PRIVATE first paper");
        store.create("paper-b", "PRIVATE second paper");
        store.saveDraft("paper-a", "PRIVATE first draft", null);
        store.saveDraft("paper-b", "PRIVATE original", null);
        store.saveDraft("paper-b", "PRIVATE revision", null);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", this::respond);
        server.start();
        var profile = home.resolve("profile");
        StudioUsageNotice.remember(profile);
        try (var session = new ResearchSession(home, profile, false,
                SyntheticAdvisor.open(home, profile, server.getAddress().getPort()))) {
            room = session;
            room.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
            var first = room.advisor.addAccount("账号甲");
            second = room.advisor.addAccount("账号乙");
            room.advisor.login(first);
            room.advisor.login(second);
            await(() -> !room.advisor.listModels().isEmpty());
            click("library", "book_0", "chat", "chat_model", "choice_1", "chat_effort", "choice_1");
            assertEquals("paper-a", room.paper.id());
            int thread = room.chatInputScope();
            room.chatText("原题");
            assertAttachedEdition("PRIVATE first draft");
            removeEdition();
            click("chat_send");
            received(first, "discussion", "medium", true, "原题");
            assertEquals(List.of("https://example.test/source1"), room.chat.dialogue.sources(0));

            click("chat_search");
            room.chatText("沿用前文");
            click("chat_close", "library", "book_1", "older", "chat");
            assertAttachedEdition("PRIVATE original");
            assertNotEquals(thread, room.chatInputScope());
            assertTrue(room.chat.dialogue.turns().isEmpty());
            assertTrue(room.chat.dialogue.context().isEmpty());
            assertTrue(room.chat.blankDraft());
            click("chat_history", "chat_pick_" + thread, "chat_login", "account_up_1");
            await(() -> !room.accounts.saving() && second.equals(room.advisor.selectedAccount().orElse(null))
                    && !room.advisor.listModels().isEmpty());
            var discussion = room.advisor.listModels().stream().filter(m -> m.slug().equals("discussion"))
                    .findFirst().orElseThrow();
            assertEquals(List.of("high"), discussion.efforts());
            click("chat", "chat_send");
            assertEquals("paper-b", room.paper.id());
            assertEquals(1, room.edition);
            assertEquals(thread, room.chatInputScope());
            assertTrue(room.chat.hint.contains("重新选择"), room.chat.hint);
            assertFalse(room.approval.showing() || room.chat.busy());
            assertEquals("沿用前文", room.chat.input.text());
            assertEquals(1, sent.size());

            click("chat_model", "choice_0", "chat_effort", "choice_1", "chat_send", "approval_cancel");
            assertTrue(room.chat.attachments().documents().isEmpty());
            click("chat_close", "desk", "newer", "chat");
            assertAttachedEdition("PRIVATE revision");
            assertNotEquals(thread, room.chatInputScope());
            assertTrue(room.chat.blankDraft());
            click("chat_history", "chat_pick_" + thread);
            assertTrue(room.chat.attachments().documents().isEmpty());
            assertEquals(2, room.edition);
            assertEquals(thread, room.chatInputScope());
            assertEquals("沿用前文", room.chat.input.text());
            assertFalse(room.chat.dialogue.autoSearch());
            assertEquals(1, sent.size());
            click("chat_send", "approval_confirm");
            received(second, "gpt-6-astra", "high", false, "原题", "答复1", "沿用前文");
            assertTrue(room.chat.dialogue.sources(1).isEmpty());

            click("chat_search");
            room.chatText("再查资料");
            click("chat_send");
            received(second, "gpt-6-astra", "high", true, "原题", "答复1", "沿用前文", "答复2", "再查资料");
            assertEquals(List.of("https://example.test/source1"), room.chat.dialogue.sources(0));
            assertEquals(List.of("https://example.test/source3"), room.chat.dialogue.sources(2));
        } finally {
            server.stop(0);
        }
    }
}
