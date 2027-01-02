package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Distinct grants share a display identity. Only the synthetic loopback service observes outbound chat. */
@Timeout(45)
final class StudioChatSwitchBoundaryTest {
    private record Call(String login, JsonNode body) {}
    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private ResearchSession room;
    private UUID a, b;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                byte[] models = """
                        {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list"},
                        {"slug":"discussion","display_name":"Discussion","visibility":"list"}]}
                        """.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, models.length);
                exchange.getResponseBody().write(models);
            }
        });
        server.createContext("/v1/responses", this::reply);
        server.start();
        Path profile = home.resolve("profile");
        StudioUsageNotice.remember(profile);
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
        a = advisor.addAccount("甲");
        b = advisor.addAccount("乙");
        advisor.login(a);
        advisor.login(b);
        await(() -> a.equals(advisor.selectedAccount().orElse(null)) && !advisor.listModels().isEmpty());
        click("chat");
    }

    @AfterEach void close() {
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            var body = JSON.readTree(exchange.getRequestBody());
            calls.add(new Call(exchange.getRequestHeaders().getFirst("Authorization"), body));
            int index = calls.size();
            var output = JSON.createArrayNode();
            if (StudioDialogueTest.offersSearch(body)) {
                var sources = output.addObject().put("type", "web_search_call").put("id", "ws_" + index)
                        .put("status", "completed").putObject("action").put("type", "search").putArray("sources");
                sources.addObject().put("type", "url").put("url", "https://example.test/page" + index + "?utm_source=test");
                sources.addObject().put("type", "url").put("url", "https://example.test/restricted?private=1");
                sources.addObject().put("type", "url").put("url", "http://localhost/private");
            }
            output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                    .putArray("content").addObject().put("type", "output_text").put("text", "答复" + index);
            String search = StudioDialogueTest.offersSearch(body) ? """
                    data: {"type":"response.web_search_call.searching","item_id":"ws_%1$d"}

                    data: {"type":"response.web_search_call.completed","item_id":"ws_%1$d"}

                    """.formatted(index) : "";
            var events = (search + """
                    data: {"type":"response.output_text.delta","delta":"临时预览%d"}

                    data: {"type":"response.completed","response":{"status":"completed","output":%s}}

                    """.formatted(index, output)).getBytes(UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, events.length);
            exchange.getResponseBody().write(events);
        }
    }

    private void click(String id) {
        var control = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen + " " + room.chat.hint));
        var point = JSON.createObjectNode().put("x", control.path("x").asInt()).put("y", control.path("y").asInt());
        if (id.equals("chat_send") || id.startsWith("approval_") || id.equals("chat_delete")) {
            assertTrue(control.path("nativeOnly").asBoolean());
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
        }
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }

    private void await(BooleanSupplier done) throws InterruptedException {
        while (!done.getAsBoolean()) {
            room.tick();
            Thread.sleep(5);
        }
    }

    private void check(int number, UUID owner, String model, boolean search, String... contents) {
        assertEquals(number, calls.size());
        var call = calls.getLast();
        assertEquals("Bearer synthetic-" + owner, call.login());
        var body = call.body();
        assertEquals(model, body.path("model").asText());
        StudioDialogueTest.assertInteractiveTools(body, search, false);
        var expected = JSON.createArrayNode();
        for (int i = 0; i < contents.length; i++) {
            expected.addObject().put("role", i % 2 == 0 ? "user" : "assistant").put("content", contents[i]);
        }
        assertEquals(expected, body.get("input"));
        for (var hidden : List.of("example.test", "localhost", "临时预览", "previous_response_id", "thread_id")) {
            assertFalse(body.toString().contains(hidden), hidden);
        }
    }

    private int firstTurn() throws Exception {
        room.chatText("甲的问题");
        click("chat_send");
        await(() -> !room.chat.busy());
        check(1, a, "gpt-6-astra", true, "甲的问题");
        assertEquals(List.of("https://example.test/page1"), room.chat.dialogue.sources(0));
        return room.chatInputScope();
    }

    @Test void lateReplyAndPagesCannotLandInAnotherDraftOrEraseTheOriginalOnDeletion() throws Exception {
        int original = firstTurn();
        room.chatText("未接收的旧问题");
        click("chat_send");
        room.chatText("留在原对话的草稿");
        click("chat_close");

        // Stop between the network thread posting its final event and the next game tick reading it.
        var reading = room.chat.currentReader();
        assertNotNull(reading);
        assertTrue(reading.join(Duration.ofSeconds(10)));
        assertTrue(room.chat.busy());
        check(2, a, "gpt-6-astra", true, "甲的问题", "答复1", "未接收的旧问题");
        room.advisor.logout(a);
        room.advisor.selectAccount(b);
        click("chat");
        assertFalse(room.chat.busy());
        assertEquals("留在原对话的草稿", room.chat.input.text());
        click("chat_new");
        assertNotEquals(original, room.chatInputScope());
        room.chatText("乙的本地草稿");
        room.tick();
        assertTrue(room.progress.isEmpty());
        assertEquals("乙的本地草稿", room.chat.input.text());
        assertTrue(room.chat.partial.isEmpty() && room.chat.question.isEmpty());
        assertFalse(room.chat.searching || room.chat.dialogue.searched(0));
        assertTrue(room.chat.dialogue.turns().isEmpty());
        assertTrue(room.chat.dialogue.sources(0).isEmpty());

        click("chat_history");
        click("chat_delete");
        assertEquals(2, room.chat.dialogue.threads().size());
        click("chat_delete");
        assertEquals(original, room.chatInputScope());
        assertEquals("留在原对话的草稿", room.chat.input.text());
        assertEquals(List.of(new Turn("甲的问题", "答复1")), room.chat.dialogue.context());
        assertEquals(List.of("https://example.test/page1"), room.chat.dialogue.sources(0));
        assertTrue(room.chat.dialogue.sources(1).isEmpty());
        click("chat_sources_0");
        assertTrue(room.chat.sources.open());
        assertFalse(room.state().toString().contains("example.test"));
        click("chat_sources_back");
        click("chat_send");
        click("approval_cancel");
        assertEquals(2, calls.size());
        click("chat_context");
        click("chat_search");
        click("chat_send");
        await(() -> !room.chat.busy());
        check(3, b, "gpt-6-astra", false, "留在原对话的草稿");
        assertTrue(room.chat.dialogue.sources(1).isEmpty());
        assertFalse(room.chat.dialogue.searched(1));
    }

    @Test void renewingThePreviewedLoginNeedsFreshApprovalEvenWithTheSameAliasAndModel() throws Exception {
        int original = firstTurn();
        room.chatText("仅给乙");
        click("chat_login");
        click("account_up_1");
        await(() -> !room.accounts.saving() && b.equals(room.advisor.selectedAccount().orElse(null))
                && !room.advisor.listModels().isEmpty());
        click("chat");
        assertEquals(original, room.chatInputScope());
        click("chat_model");
        click("choice_1");
        click("chat_send");
        click("approval_cancel");
        assertEquals(1, calls.size());
        click("chat_context");
        click("chat_send");
        await(() -> !room.chat.busy());
        check(2, b, "discussion", true, "仅给乙");
        click("chat_context");
        room.chatText("合并前文");
        click("chat_send");
        assertTrue(room.approval.showing());
        room.advisor.logout(b);
        room.advisor.login(b);
        room.advisor.selectAccount(b);
        click("approval_confirm");
        assertFalse(room.chat.busy());
        assertEquals(2, calls.size());
        assertEquals("合并前文", room.chat.input.text());
        assertTrue(room.chat.dialogue.needsConsent(room));
        click("chat_send");
        click("approval_confirm");
        await(() -> !room.chat.busy());
        check(3, b, "discussion", true, "甲的问题", "答复1", "仅给乙", "答复2", "合并前文");
        for (int i = 0; i < 3; i++) {
            assertEquals(List.of("https://example.test/page" + (i + 1)), room.chat.dialogue.sources(i));
        }
    }
}
