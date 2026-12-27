package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.base.GameManager;
import com.xenoamess.cyan_potion.base.GameWindow;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_A;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

/** Desktop controls, two synthetic registrations with the same identity label and a loopback-only service. */
class StudioDualAccountJourneyTest {
    private static final String CATALOG = """
            {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list"}]}
            """;
    private static final String LIMITED = """
            data: {"type":"error","code":"subscription_sharing_usage_limit_exceeded"}

            """;
    private static final String COMPLETED = """
            data: {"type":"response.completed","response":{"status":"completed","output":[
            data: {"type":"message","role":"assistant","status":"completed","content":[
            data: {"type":"output_text","text":"%s"}]}]}}

            """;
    private record Request(String authorization, JsonNode body) {}
    private final List<Request> turns = new CopyOnWriteArrayList<>();
    private final List<String> catalogs = new CopyOnWriteArrayList<>();

    private void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            var auth = exchange.getRequestHeaders().getFirst("Authorization");
            String payload;
            if (exchange.getRequestURI().getPath().equals("/v1/models")) {
                catalogs.add(auth);
                payload = CATALOG;
            } else {
                turns.add(new Request(auth, JSON.readTree(exchange.getRequestBody())));
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                payload = turns.size() == 3 ? LIMITED : COMPLETED.formatted("answer-" + turns.size());
            }
            byte[] bytes = payload.getBytes(UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private static void click(ResearchSession room, String id) throws InterruptedException {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").textValue()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen));
        var point = JSON.createObjectNode().put("x", button.path("x").intValue()).put("y", button.path("y").intValue());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!room.progress.isEmpty() && System.nanoTime() < deadline) {
            room.tick();
            Thread.sleep(5);
        }
        assertTrue(room.progress.isEmpty(), id);
    }

    private static void login(ResearchSession room, int row) throws InterruptedException {
        click(room, "account_login_" + row);
        assertTrue(room.advisor.profiles().get(row).identity().isEmpty());
        click(room, "account_login_default");
    }

    private static UUID register(ResearchSession room, String alias, int row) throws InterruptedException {
        click(room, "account_add");
        assertTrue(room.accounts.alias.active());
        room.chatText(alias);
        room.chatKey(GLFW_KEY_ENTER, 0);
        assertFalse(room.accounts.alias.active());
        login(room, row);
        var profile = room.advisor.profiles().get(row);
        assertEquals(alias, profile.alias());
        assertTrue(profile.availableForNewTask());
        assertFalse(profile.selected());
        return profile.id();
    }

    private void firstMessage(ResearchSession room, String text, String auth, int count) throws InterruptedException {
        assertTrue(room.chat.input.text().isEmpty());
        assertTrue(room.chat.dialogue.turns().isEmpty());
        room.chatText(text);
        click(room, "chat_send");
        assertEquals(count, turns.size());
        var request = turns.getLast();
        assertEquals(auth, request.authorization());
        assertEquals(1, request.body().path("input").size());
        assertEquals(text, request.body().at("/input/0/content").textValue());
        assertFalse(request.body().has("previous_response_id"));
        assertEquals(List.of(new Turn(text, "answer-" + count)), room.chat.dialogue.context());
    }

    @Test @Timeout(120)
    void priorityNeverMovesAChatAndALimitedTurnCannotFollowAnotherLogin(@TempDir Path home) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", this::reply);
        server.createContext("/v1/responses", this::reply);
        server.start();
        var profile = home.resolve("profile");
        try (var manager = new GameManager();
             var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
             var room = new ResearchSession(home, profile, true, advisor)) {
            room.nativeAccountInput(new GameWindow(manager));
            room.editor = (title, initial, submit) -> fail("Account controls must stay in the game");
            click(room, "settings");
            click(room, "accounts");
            UUID a = register(room, "个人", 0);
            click(room, "account_select_0");
            UUID b = register(room, "实验室", 1);
            assertNotEquals(a, b);
            assertEquals(advisor.profiles().getFirst().identity(), advisor.profiles().getLast().identity());
            String first = "Bearer synthetic-" + a;
            String second = "Bearer synthetic-" + b;
            click(room, "account_up_1");
            assertEquals(List.of(b, a), advisor.profiles().stream().map(Profile::id).toList());
            assertEquals(a, advisor.selectedAccount().orElseThrow());
            click(room, "chat");
            click(room, "chat_new");
            firstMessage(room, "A only", first, 1);
            click(room, "chat_close");
            click(room, "account_select_0");
            assertEquals(b, advisor.selectedAccount().orElseThrow());
            try (var approval = new StudioChannel(room, "trees", profile, 70, 1)) {
                assertTrue(approval.valid());
                click(room, "account_rename_0");
                assertEquals("实验室", room.accounts.alias.text());
                room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
                room.chatText("联合实验室");
                click(room, "account_alias_save");
                assertEquals(List.of("联合实验室", "个人"), advisor.profiles().stream().map(Profile::alias).toList());
                assertEquals(b, advisor.selectedAccount().orElseThrow());
                assertTrue(approval.valid());
                click(room, "chat");
                firstMessage(room, "B only", second, 2);
                room.chatText("B follow-up");
                click(room, "chat_send");
                assertEquals(3, turns.size());
                var limited = turns.getLast();
                assertEquals(second, limited.authorization());
                assertEquals(List.of("B only", "answer-2", "B follow-up"), limited.body().path("input")
                        .valueStream().map(row -> row.path("content").textValue()).toList());
                assertTrue(advisor.usageLimited());
                assertEquals(b, advisor.selectedAccount().orElseThrow());
                assertFalse(approval.valid());
                assertEquals("B follow-up", room.chat.input.text());
                room.chatKey(GLFW_KEY_ENTER, 0);
                assertFalse(room.chat.busy());
                click(room, "chat_login");
                click(room, "account_select_1");
                assertEquals(a, advisor.selectedAccount().orElseThrow());
                assertFalse(advisor.usageLimited());
                assertTrue(advisor.profiles().getFirst().usageLimited());
                assertEquals(3, turns.size());
                click(room, "chat");
                assertEquals(1, room.state().path("chatSessions").intValue());
                firstMessage(room, "A again", first, 4);
                var sent = turns.getLast().body().toString();
                for (var privateText : List.of("B only", "answer-2", "B follow-up")) {
                    assertFalse(sent.contains(privateText));
                }

                // Even a fresh login for the original registration needs explicit recovery and a new approval.
                click(room, "chat_close");
                click(room, "account_logout_0");
                room.chatText("退出");
                click(room, "account_alias_save");
                assertEquals("联合实验室", advisor.profiles().getFirst().alias());
                assertEquals(a, advisor.selectedAccount().orElseThrow());
                login(room, 0);
                click(room, "account_select_0");
                assertTrue(advisor.usageLimited());
                assertEquals(List.of(first, second, first), catalogs);
                click(room, "account_resume_0");
                assertEquals(List.of(first, second, first, second), catalogs);
                assertFalse(advisor.usageLimited());
                assertFalse(approval.valid());
                try (var renewed = new StudioChannel(room, "trees", profile, 70, 1)) {
                    assertTrue(renewed.valid());
                }
                assertEquals(4, turns.size());
            }
        } finally {
            server.stop(0);
        }
    }
}
