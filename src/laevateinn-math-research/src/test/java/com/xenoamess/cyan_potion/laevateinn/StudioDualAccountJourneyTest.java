package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.base.GameManager;
import com.xenoamess.cyan_potion.base.GameWindow;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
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
    private final CompletableFuture<Void> releaseCatalog = new CompletableFuture<>();

    private void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            var auth = exchange.getRequestHeaders().getFirst("Authorization");
            String payload;
            if (exchange.getRequestURI().getPath().equals("/v1/models")) {
                catalogs.add(auth);
                if (catalogs.size() == 1) releaseCatalog.orTimeout(30, TimeUnit.SECONDS).join();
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

    private static void press(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").textValue()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen));
        var point = JSON.createObjectNode().put("x", button.path("x").intValue()).put("y", button.path("y").intValue());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }

    private static void click(ResearchSession room, String id) throws InterruptedException {
        press(room, id);
        // A send or its approval can start a stream without occupying the room's progress indicator.
        await(room, id, () -> room.progress.isEmpty() && !room.chat.busy());
    }

    private static void saveAccountChange(ResearchSession room, String id) throws InterruptedException {
        press(room, id);
        assertTrue(room.accounts.saving(), id);
        assertTrue(room.progress.isEmpty(), id);
        await(room, id, () -> !room.accounts.saving());
    }

    private static void await(ResearchSession room, String action, BooleanSupplier done) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        do {
            room.tick();
            if (done.getAsBoolean()) return;
            Thread.sleep(5);
        } while (System.nanoTime() < deadline);
        fail(action + " on " + room.screen + " " + room.message);
    }

    private static void ready(ResearchSession room, UUID owner) throws InterruptedException {
        await(room, "model catalog", () -> room.advisor.selectedAccount().filter(owner::equals).isPresent()
                && !room.advisor.listModels().isEmpty());
    }

    private static void login(ResearchSession room, int row) throws InterruptedException {
        click(room, "account_login_" + row);
        assertTrue(room.advisor.profiles().get(row).identity().isEmpty());
        click(room, "account_login_default");
    }

    private static UUID register(ResearchSession room, int row) throws InterruptedException {
        click(room, "account_add");
        assertTrue(room.accounts.login.active());
        assertFalse(room.accounts.alias.active());
        assertEquals(row, room.advisor.profiles().size());
        click(room, "account_login_default");
        assertFalse(room.accounts.login.active());
        assertEquals(row + 1, room.advisor.profiles().size());
        var profile = room.advisor.profiles().get(row);
        assertTrue(profile.automaticName());
        assertTrue(profile.enabled());
        assertTrue(profile.availableForNewTask());
        assertEquals(row == 0, profile.selected());
        return profile.id();
    }

    private static void rename(ResearchSession room, int row, String alias) throws InterruptedException {
        var owner = room.advisor.profiles().get(row);
        click(room, "account_rename_" + row);
        assertTrue(room.accounts.alias.active());
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText(alias);
        room.chatKey(GLFW_KEY_ENTER, 0);
        assertFalse(room.accounts.alias.active());
        var renamed = room.advisor.profiles().get(row);
        assertEquals(owner.id(), renamed.id());
        assertSame(owner.identity().orElseThrow(), renamed.identity().orElseThrow());
        assertFalse(renamed.automaticName());
        assertEquals(alias, renamed.alias());
        assertEquals(alias, renamed.displayName());
    }

    private void firstMessage(ResearchSession room, String text, String auth, int count) throws InterruptedException {
        assertTrue(room.chat.input.text().isEmpty());
        assertTrue(room.chat.dialogue.turns().isEmpty());
        assertEquals(count > 1, StudioUsageNotice.known(room.profile));
        room.chatText(text);
        click(room, "chat_send");
        // The notice belongs to the profile. A new account still needs consent to see prior turns.
        if (count == 1) {
            assertTrue(room.approval.showing());
            assertFalse(StudioUsageNotice.known(room.profile));
            assertTrue(turns.isEmpty());
            assertEquals(text, room.chat.input.text());
            click(room, "approval_confirm");
        }
        assertTrue(StudioUsageNotice.known(room.profile));
        assertFalse(room.approval.showing());
        assertEquals(count, turns.size());
        var request = turns.getLast();
        assertEquals(auth, request.authorization());
        assertEquals(1, request.body().path("input").size());
        assertEquals(text, request.body().at("/input/0/content").textValue());
        assertFalse(request.body().has("previous_response_id"));
        assertFalse(request.body().has("thread_id") || request.body().has("conversation"));
        assertEquals(List.of(new Turn(text, "answer-" + count)), room.chat.dialogue.context());
    }

    @ParameterizedTest @ValueSource(booleans = {true, false}) @Timeout(120)
    void priorityChangesKeepDraftsButNeverSilentlyReplayOtherAccountsOrALimitedTurn(boolean backupEnabled, @TempDir Path home) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", this::reply);
        server.createContext("/v1/responses", this::reply);
        server.start();
        var profile = home.resolve("profile");
        try (var manager = new GameManager();
             var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
             var room = new ResearchSession(home, profile, true, advisor)) {
            room.execution.saveAll(StudioExecution.Mode.DIRECT);
            room.nativeAccountInput(new GameWindow(manager));
            click(room, "settings");
            click(room, "accounts");
            UUID a = register(room, 0);
            String first = "Bearer synthetic-" + a;
            await(room, "first catalog request", () -> !catalogs.isEmpty());
            assertEquals(List.of(first), catalogs);
            assertEquals(a, advisor.selectedAccount().orElseThrow());
            assertTrue(advisor.listModels().isEmpty());
            assertFalse(room.state().path("busy").asBoolean());
            assertFalse(room.researchInProgress());
            releaseCatalog.complete(null);
            ready(room, a);
            UUID b = register(room, 1);
            assertNotEquals(a, b);
            assertEquals(advisor.profiles().getFirst().identity(), advisor.profiles().getLast().identity());
            assertEquals(List.of("same@example.test", "same@example.test (2)"),
                    advisor.profiles().stream().map(Profile::displayName).toList());
            assertFalse(room.state().toString().contains("same@example.test"));
            rename(room, 0, "个人");
            rename(room, 1, "实验室");
            String second = "Bearer synthetic-" + b;
            assertEquals(a, advisor.selectedAccount().orElseThrow());
            click(room, "chat");
            click(room, "chat_new");
            assertEquals(0, room.state().path("chatSessions").asInt(-1));
            int personal = room.chat.dialogue.current();
            firstMessage(room, "A only", first, 1);
            room.chatText("A draft");
            click(room, "chat_close");
            saveAccountChange(room, "account_up_1");
            assertEquals(List.of(b, a), advisor.profiles().stream().map(Profile::id).toList());
            ready(room, b);
            assertEquals(List.of(first, second), catalogs);
            if (!backupEnabled) {
                saveAccountChange(room, "account_toggle_1");
                assertFalse(advisor.profiles().getLast().enabled());
            }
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
                assertEquals(1, room.state().path("chatSessions").intValue());
                assertEquals(personal, room.chat.dialogue.current());
                assertEquals("A draft", room.chat.input.text());
                assertEquals(List.of(new Turn("A only", "answer-1")), room.chat.dialogue.context());
                assertTrue(room.chat.dialogue.needsConsent(room));
                click(room, "chat_new");
                int lab = room.chat.dialogue.current();
                assertEquals(1, room.state().path("chatSessions").intValue());
                firstMessage(room, "B only", second, 2);
                for (var privateText : List.of("A only", "answer-1", "A draft")) {
                    assertFalse(turns.getLast().body().toString().contains(privateText));
                }
                room.chatText("B follow-up");
                click(room, "chat_send");
                assertEquals(3, turns.size());
                var limited = turns.getLast();
                assertEquals(second, limited.authorization());
                assertEquals(List.of("B only", "answer-2", "B follow-up"), limited.body().path("input")
                        .valueStream().map(row -> row.path("content").textValue()).toList());
                assertTrue(advisor.profiles().getFirst().usageLimited());
                assertFalse(approval.valid());
                if (!backupEnabled) {
                    assertTrue(advisor.usageLimited());
                    assertEquals(b, advisor.selectedAccount().orElseThrow());
                    assertEquals("B follow-up", room.chat.input.text());
                    room.chatKey(GLFW_KEY_ENTER, 0);
                    assertFalse(room.chat.busy());
                    click(room, "chat_login");
                    saveAccountChange(room, "account_toggle_0");
                    assertTrue(advisor.selectedAccount().isEmpty());
                    assertTrue(advisor.profiles().getFirst().usageLimited());
                    saveAccountChange(room, "account_toggle_0");
                    saveAccountChange(room, "account_toggle_1");
                }
                ready(room, a);
                if (!backupEnabled) click(room, "chat");
                assertEquals(lab, room.chat.dialogue.current());
                assertEquals("B follow-up", room.chat.input.text());
                assertTrue(room.chat.question.isEmpty());
                assertTrue(room.chat.partial.isEmpty());
                room.chatKey(GLFW_KEY_ENTER, 0);
                assertFalse(room.chat.busy());
                assertFalse(advisor.usageLimited());
                assertTrue(advisor.profiles().getFirst().usageLimited());
                assertEquals(3, turns.size());
                assertTrue(room.approval.showing());
                click(room, "approval_cancel");
                assertEquals("B follow-up", room.chat.input.text());
                assertEquals(2, room.state().path("chatSessions").intValue());
                click(room, "chat_history");
                click(room, "chat_pick_" + personal);
                assertEquals("A draft", room.chat.input.text());
                assertFalse(room.chat.dialogue.needsConsent(room));
                room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
                room.chatText("A again");
                click(room, "chat_send");
                assertEquals(4, turns.size());
                assertEquals(first, turns.getLast().authorization());
                assertEquals(List.of("A only", "answer-1", "A again"), turns.getLast().body().path("input")
                        .valueStream().map(row -> row.path("content").textValue()).toList());
                var sent = turns.getLast().body().toString();
                for (var privateText : List.of("B only", "answer-2", "B follow-up")) {
                    assertFalse(sent.contains(privateText));
                }

                // Even a fresh login for the original registration needs explicit recovery and a new approval.
                click(room, "chat_close");
                var beforeLogin = backupEnabled ? List.of(first, second) : List.of(first, second, first);
                assertEquals(beforeLogin, catalogs);
                click(room, "account_logout_0");
                room.chatText("退出");
                click(room, "account_alias_save");
                assertEquals("联合实验室", advisor.profiles().getFirst().alias());
                assertEquals(a, advisor.selectedAccount().orElseThrow());
                login(room, 0);
                assertEquals("联合实验室", advisor.profiles().getFirst().displayName());
                assertFalse(advisor.profiles().getFirst().automaticName());
                assertTrue(advisor.profiles().getFirst().usageLimited());
                assertEquals(a, advisor.selectedAccount().orElseThrow());
                assertEquals(beforeLogin, catalogs);
                saveAccountChange(room, "account_resume_0");
                ready(room, b);
                assertEquals(beforeLogin.size() + 1, catalogs.size());
                assertEquals(second, catalogs.getLast());
                assertFalse(advisor.usageLimited());
                assertFalse(approval.valid());
                try (var renewed = new StudioChannel(room, "trees", profile, 70, 1)) {
                    assertTrue(renewed.valid());
                }
                assertEquals(4, turns.size());
                click(room, "chat");
                click(room, "chat_history");
                click(room, "chat_pick_" + lab);
                assertEquals("B follow-up", room.chat.input.text());
                assertTrue(room.chat.dialogue.needsConsent(room));
                room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
                room.chatText("B after recovery");
                click(room, "chat_send");
                assertTrue(room.approval.showing());
                assertEquals(4, turns.size());
                click(room, "approval_confirm");
                assertEquals(5, turns.size());
                assertEquals(second, turns.getLast().authorization());
                assertEquals(List.of("B only", "answer-2", "B after recovery"), turns.getLast().body().path("input")
                        .valueStream().map(row -> row.path("content").textValue()).toList());
                assertFalse(room.chat.dialogue.needsConsent(room));

                // A blank composer stays out of the picker. Continuing A's conversation on B
                // still needs approval and must not include B's own conversation.
                click(room, "chat_new");
                click(room, "chat_history");
                assertEquals(2, room.state().path("chatSessions").intValue());
                assertEquals(List.of("chat_pick_" + lab, "chat_pick_" + personal),
                        room.state().path("controls").valueStream().map(c -> c.path("id").asText())
                                .filter(id -> id.startsWith("chat_pick_")).toList());
                click(room, "chat_pick_" + personal);
                assertTrue(room.chat.dialogue.needsConsent(room));
                room.chatText("Continue on B");
                click(room, "chat_send");
                assertTrue(room.approval.showing());
                assertEquals(5, turns.size());
                click(room, "approval_confirm");
                assertEquals(6, turns.size());
                assertEquals(second, turns.getLast().authorization());
                assertEquals(List.of("A only", "answer-1", "A again", "answer-4", "Continue on B"),
                        turns.getLast().body().path("input").valueStream()
                                .map(row -> row.path("content").textValue()).toList());
                assertEquals(personal, room.chat.dialogue.current());
                assertFalse(room.chat.dialogue.needsConsent(room));

                // Removing B locally keeps the draft and history private when A takes over.
                room.chatText("Unsent B draft");
                click(room, "chat_close");
                click(room, "account_delete_0");
                assertEquals(b, advisor.selectedAccount().orElseThrow());
                saveAccountChange(room, "account_delete_confirm");
                ready(room, a);
                assertEquals(List.of(a), advisor.profiles().stream().map(Profile::id).toList());
                click(room, "chat");
                assertEquals(personal, room.chat.dialogue.current());
                assertEquals("Unsent B draft", room.chat.input.text());
                assertTrue(room.chat.dialogue.needsConsent(room));
                click(room, "chat_send");
                assertTrue(room.approval.showing());
                assertEquals(6, turns.size());
                click(room, "approval_cancel");
                assertEquals("Unsent B draft", room.chat.input.text());
            }
        } finally {
            releaseCatalog.complete(null);
            server.stop(0);
        }
    }
}
