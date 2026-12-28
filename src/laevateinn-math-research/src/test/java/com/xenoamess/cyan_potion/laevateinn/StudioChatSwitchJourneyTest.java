package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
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
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER;

/** One conversation visits two logins in both directions, using local desktop events and loopback SSE. */
final class StudioChatSwitchJourneyTest {
    private static final String LONG_REPLY = IntStream.rangeClosed(1, 26)
            .mapToObj(i -> "第 " + i + " 步，取一个顶点。").collect(Collectors.joining("\n"));
    private record Request(String authorization, JsonNode body) {}
    private final List<Request> sent = new CopyOnWriteArrayList<>();
    private ResearchSession room;

    private void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            String payload;
            if (exchange.getRequestURI().getPath().equals("/v1/models")) {
                payload = """
                        {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list"}]}
                        """;
            } else {
                sent.add(new Request(exchange.getRequestHeaders().getFirst("Authorization"),
                        JSON.readTree(exchange.getRequestBody())));
                String answer = sent.size() == 1 ? LONG_REPLY : "回答" + sent.size();
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                payload = """
                        data: {"type":"response.completed","response":{"status":"completed","output":[
                        data: {"type":"message","role":"assistant","status":"completed","content":[
                        data: {"type":"output_text","text":%s}]}]}}

                        """.formatted(JSON.writeValueAsString(answer));
            }
            var bytes = payload.getBytes(UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private void click(String id) {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen));
        var point = JSON.createObjectNode().put("x", button.get("x").asInt()).put("y", button.get("y").asInt());
        if (id.equals("approval_confirm")) {
            assertTrue(button.path("nativeOnly").asBoolean());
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

    private int[] viewport() {
        return room.render().getRGB(60, 145, 768, 493, null, 0, 768);
    }

    private void switchAndDecline(UUID next, String draft, int count) throws InterruptedException {
        int thread = room.chatInputScope();
        room.chatText(draft);
        room.render();
        room.chatWheel(2);
        var before = viewport();
        assertTrue(room.chat.transcript.reading() > 0);
        click("chat_login");
        click("account_up_1");
        await(() -> !room.accounts.saving() && next.equals(room.advisor.selectedAccount().orElse(null))
                && !room.advisor.listModels().isEmpty());
        click("chat");
        assertEquals(thread, room.chatInputScope());
        assertEquals(draft, room.chat.input.text());
        assertArrayEquals(before, viewport());

        room.chatKey(GLFW_KEY_ENTER, 0);
        assertTrue(room.approval.showing());
        assertFalse(room.chat.busy());
        assertEquals(count, sent.size());
        click("approval_next");
        room.chatWheel(-100);
        assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE")).path("ok").asBoolean());
        assertFalse(room.approval.showing());
        assertArrayEquals(before, viewport());
        assertEquals(draft, room.chat.dialogue.draft());
        assertEquals(count, sent.size());
    }

    private void received(int count, UUID owner, String... contents) throws InterruptedException {
        await(() -> !room.chat.busy());
        assertEquals(count, sent.size());
        var request = sent.getLast();
        assertEquals("Bearer synthetic-" + owner, request.authorization());
        var expected = JSON.createArrayNode();
        for (int i = 0; i < contents.length; i++) {
            expected.addObject().put("role", i % 2 == 0 ? "user" : "assistant").put("content", contents[i]);
        }
        assertEquals(expected, request.body().get("input"));
        assertEquals(1, request.body().path("tools").size());
        assertEquals("web_search", request.body().at("/tools/0/type").textValue());
        assertEquals("auto", request.body().path("tool_choice").asText("auto"));
        for (String key : List.of("previous_response_id", "conversation", "thread_id")) {
            assertFalse(request.body().has(key), key);
        }
    }

    @Test @Timeout(45)
    void restoringHistoryRequiresApprovalAndSharingWithBDoesNotAuthorizeSharingBackWithA(@TempDir Path home)
            throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", this::reply);
        server.createContext("/v1/responses", this::reply);
        server.start();
        Path profile = home.resolve("profile");
        try (var session = new ResearchSession(home, profile, false,
                SyntheticAdvisor.open(home, profile, server.getAddress().getPort()))) {
            room = session;
            room.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
            var a = room.advisor.addAccount("账号甲");
            var b = room.advisor.addAccount("账号乙");
            room.advisor.login(a);
            room.advisor.login(b);
            await(() -> !room.advisor.listModels().isEmpty());
            click("chat");
            room.chatText("甲的原题");
            click("chat_send");
            received(1, a, "甲的原题");

            switchAndDecline(b, "只给乙的新问题", 1);
            click("chat_context");
            click("chat_send");
            received(2, b, "只给乙的新问题");
            assertFalse(sent.getLast().body().toString().contains("甲的原题"));

            click("chat_context");
            room.chatText("请合起来解释");
            click("chat_send");
            assertTrue(room.approval.showing());
            assertFalse(room.chat.busy());
            assertEquals(2, sent.size());
            click("approval_confirm");
            received(3, b, "甲的原题", LONG_REPLY, "只给乙的新问题", "回答2", "请合起来解释");

            switchAndDecline(a, "回到甲后只发本条", 3);
            click("chat_context");
            click("chat_send");
            received(4, a, "回到甲后只发本条");
            assertFalse(sent.getLast().body().toString().contains("只给乙的新问题"));
        } finally {
            server.stop(0);
        }
    }
}
