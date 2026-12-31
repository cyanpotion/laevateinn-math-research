package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Choice;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_SHIFT;

/** Exercise the rendered desktop controls without a native window, using synthetic logins and loopback SSE. */
@Timeout(45)
final class StudioChatPreferencesTest {
    private static final Choice DEFAULT = new Choice("gpt-6-astra", "xhigh");
    private static final Choice ALTERNATE = new Choice("discussion", "medium");
    private record Request(String authorization, JsonNode body) {}
    private final List<Request> calls = new CopyOnWriteArrayList<>();
    private volatile CompletableFuture<Void> finish = CompletableFuture.completedFuture(null);
    private volatile UUID limited;
    private HttpServer server;
    private ResearchSession room;
    private UUID owner, other;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Thread::startVirtualThread);
        server.createContext("/v1/", exchange -> {
            try (exchange) {
                String reply;
                if (exchange.getRequestURI().getPath().endsWith("/models")) {
                    if (("Bearer synthetic-" + limited).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                        exchange.sendResponseHeaders(429, 0);
                        exchange.getResponseBody().write("""
                                {"error":{"code":"subscription_sharing_usage_limit_exceeded"}}
                                """.getBytes(UTF_8));
                        return;
                    }
                    exchange.sendResponseHeaders(200, 0);
                    reply = """
                            {"models":[{"slug":"gpt-6-astra","display_name":"Astra","visibility":"list",
                              "supported_reasoning_levels":["xhigh","high"]},
                              {"slug":"discussion","display_name":"Discussion","visibility":"list",
                              "supported_reasoning_levels":["high","medium"]}]}
                            """;
                } else {
                    calls.add(new Request(exchange.getRequestHeaders().getFirst("Authorization"),
                            JSON.readTree(exchange.getRequestBody())));
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    exchange.sendResponseHeaders(200, 0);
                    exchange.getResponseBody().write("""
                            data: {"type":"response.output_text.delta","delta":"预览"}

                            """.getBytes(UTF_8));
                    exchange.getResponseBody().flush();
                    finish.orTimeout(20, TimeUnit.SECONDS).join();
                    reply = """
                            data: {"type":"response.completed","response":{"status":"completed","output":[
                            data: {"type":"message","role":"assistant","status":"completed","content":[
                            data: {"type":"output_text","text":"答复%d"}]}]}}

                            """.formatted(calls.size());
                }
                exchange.getResponseBody().write(reply.getBytes(UTF_8));
            }
        });
        server.start();
        var profile = home.resolve("profile");
        StudioUsageNotice.remember(profile);
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
        owner = advisor.addAccount("合成账号甲");
        other = advisor.addAccount("合成账号乙");
        advisor.login(owner);
        advisor.login(other);
        awaitAccount(owner);
        click("chat");
    }

    @AfterEach void close() {
        finish.complete(null);
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private void await(BooleanSupplier done) throws InterruptedException {
        while (!done.getAsBoolean()) {
            room.tick();
            Thread.sleep(5);
        }
    }

    private void awaitAccount(UUID id) throws InterruptedException {
        await(() -> !room.accounts.saving() && room.advisor.selectedAccount().filter(id::equals).isPresent()
                && !room.advisor.listModels().isEmpty());
    }

    private JsonNode control(String id) {
        return room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError("Missing control " + id + " on " + room.screen));
    }

    private void click(String id) {
        var button = control(id);
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }

    private void choose(int model, int effort) {
        click("chat_model");
        click("choice_" + model);
        click("chat_effort");
        click("choice_" + effort);
    }

    private void send(String text) throws InterruptedException {
        room.chatText(text);
        click("chat_send");
        assertTrue(room.chat.busy(), () -> room.chat.hint);
        await(() -> !room.chat.busy());
    }

    private void check(int count, UUID account, Choice choice, String... messages) {
        assertEquals(count, calls.size());
        var request = calls.getLast();
        assertEquals("Bearer synthetic-" + account, request.authorization());
        var body = request.body();
        assertEquals(choice.slug(), body.path("model").textValue());
        assertEquals(choice.effort(), body.at("/reasoning/effort").textValue());
        assertEquals(1, body.path("tools").size());
        assertEquals("web_search", body.at("/tools/0/type").textValue());
        assertEquals("auto", body.path("tool_choice").asText("auto"));
        var expected = JSON.createArrayNode();
        for (int i = 0; i < messages.length; i++) {
            expected.addObject().put("role", i % 2 == 0 ? "user" : "assistant").put("content", messages[i]);
        }
        assertEquals(expected, body.get("input"));
    }

    @Test void choicesBelongToOneConversationAndNeverAlterResearchSettings() throws Exception {
        int first = room.chatInputScope();
        var research = room.models.snapshot(room, "synthetic-paper", 1);
        choose(1, 1);
        send("第一段的问题");
        check(1, owner, ALTERNATE, "第一段的问题");
        assertEquals(DEFAULT, room.advisor.resolveChoice(null));
        assertTrue(research.valid(room));

        click("chat_new");
        assertNotEquals(first, room.chatInputScope());
        send("第二段的问题");
        check(2, owner, DEFAULT, "第二段的问题");
        click("chat_history");
        click("chat_pick_" + first);
        send("回到第一段");
        check(3, owner, ALTERNATE, "第一段的问题", "答复1", "回到第一段");

        choose(0, 1);
        send("换个模型继续");
        check(4, owner, new Choice("gpt-6-astra", "high"),
                "第一段的问题", "答复1", "回到第一段", "答复3", "换个模型继续");
        assertEquals(DEFAULT, room.advisor.resolveChoice(null));
        assertTrue(research.valid(room));
    }

    @Test void changingModelDuringAReplyAffectsOnlyTheNextQuestion() throws Exception {
        finish = new CompletableFuture<>();
        room.chatText("正等待答复");
        click("chat_send");
        try {
            await(() -> !room.chat.partial.isEmpty() || !room.chat.busy());
            assertEquals("预览", room.chat.partial.toString());
            choose(1, 1);
            assertTrue(room.chat.busy());
            check(1, owner, DEFAULT, "正等待答复");
        } finally {
            finish.complete(null);
        }
        await(() -> !room.chat.busy());
        send("用新模型继续");
        check(2, owner, ALTERNATE, "正等待答复", "答复1", "用新模型继续");
    }

    @ParameterizedTest @ValueSource(strings = {"输入法提交整句", "\n"})
    void catalogPauseBetweenFramesKeepsLocalEditsAfterChangingEditions(String edit) throws Exception {
        var store = room.notebook.store();
        store.create("paper-a", "测试稿");
        store.saveDraft("paper-a", "初稿", null);
        store.saveDraft("paper-a", "修订稿", null);
        send("原问题");
        int thread = room.chatInputScope();
        finish = new CompletableFuture<>();
        room.chatText("中断的问题");
        click("chat_send");
        try {
            await(() -> !room.chat.partial.isEmpty() || !room.chat.busy());
            assertEquals("预览", room.chat.partial.toString());
            choose(1, 1);
            click("chat_close");
            click("library");
            click("book_0");
            assertEquals(2, room.state().required("edition").asInt());
            click("older");
            click("chat");
            assertEquals(1, room.state().required("edition").asInt());
            assertNotEquals(thread, room.chatInputScope());
            await(() -> !room.chat.attachments().busy());
            click("chat_history");
            click("chat_pick_" + thread);
            room.chatText("新草稿");
            limited = owner;
            room.accounts.refresh.tick(room, System.nanoTime() + 2 * StudioAccountRefresh.PERIOD);
            // The worker has paused the login, but no frame has yet reconciled the pending reply.
            while (!room.advisor.usageLimited()) Thread.sleep(5);
            if ("\n".equals(edit)) room.chatKey(GLFW_KEY_ENTER, GLFW_MOD_SHIFT);
            else room.chatText(edit);
            assertEquals("新草稿" + edit, room.chat.input.text());
            assertFalse(room.chat.busy());
        } finally {
            finish.complete(null);
        }
        awaitAccount(other);
        await(() -> room.progress.isEmpty());
        assertEquals(thread, room.chatInputScope());
        assertEquals(ALTERNATE, room.chat.dialogue.choice());
        assertEquals(1, room.chat.dialogue.turns().size());
        assertEquals("新草稿" + edit, room.chat.dialogue.draft());
        click("chat_send");
        click("approval_cancel");
        assertEquals("新草稿" + edit, room.chat.input.text());
        check(2, owner, DEFAULT, "原问题", "答复1", "中断的问题");
    }

    private void switchAccount() throws InterruptedException {
        int thread = room.chatInputScope();
        click("chat_login");
        click("account_up_1");
        awaitAccount(other);
        click("chat");
        assertEquals(thread, room.chatInputScope());
    }

    @Test void newAccountReceivesHistoryOnlyAfterLocalApproval() throws Exception {
        choose(1, 1);
        send("旧账号的例子");
        check(1, owner, ALTERNATE, "旧账号的例子");
        switchAccount();
        room.chatText("继续原题");
        click("chat_send");
        assertTrue(control("approval_confirm").path("nativeOnly").asBoolean());
        room.chatText("不应写入");
        room.chatKey(GLFW_KEY_ENTER, 0);
        assertEquals("继续原题", room.chat.input.text());
        assertFalse(room.chat.busy());
        assertEquals(1, calls.size());
        assertThrows(IllegalArgumentException.class,
                () -> room.execute("press", JSON.createObjectNode().put("id", "approval_confirm")));
        click("approval_cancel");
        assertEquals("继续原题", room.chat.input.text());
        assertEquals(1, calls.size());

        click("chat_send");
        assertFalse(room.chat.busy());
        assertEquals(1, calls.size());
        click("approval_confirm");
        await(() -> !room.chat.busy());
        check(2, other, ALTERNATE, "旧账号的例子", "答复1", "继续原题");
        send("接着问");
        check(3, other, ALTERNATE, "旧账号的例子", "答复1", "继续原题", "答复2", "接着问");
    }

    @Test void sendingOnlyTheNewQuestionDoesNotAuthorizeEarlierHistory() throws Exception {
        send("仅旧账号见过");
        switchAccount();
        click("chat_context");
        send("只发本条");
        check(2, other, DEFAULT, "只发本条");
        click("chat_context");
        room.chatText("恢复上下文");
        click("chat_send");
        click("approval_cancel");
        assertEquals(2, calls.size());
        assertEquals("恢复上下文", room.chat.input.text());
    }
}
