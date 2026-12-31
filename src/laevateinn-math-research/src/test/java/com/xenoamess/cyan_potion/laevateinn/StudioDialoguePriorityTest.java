package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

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
import static org.lwjgl.glfw.GLFW.*;

@Timeout(30)
final class StudioDialoguePriorityTest {
    private record Request(String authorization, JsonNode body) {}
    private final List<Request> calls = new CopyOnWriteArrayList<>();
    private volatile CompletableFuture<String> previewEnd =
            CompletableFuture.completedFuture("subscription_sharing_unsupported_capability");
    private HttpServer server;
    private ResearchSession room;
    private UUID owner, other;
    @TempDir Path home;

    @BeforeEach void open() throws Exception {
        Path rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        Files.writeString(rules.resolve("opening.md"), "Check the synthetic question.");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            try (exchange) {
                String payload;
                boolean preview = false;
                if (exchange.getRequestURI().getPath().endsWith("/models")) {
                    payload = """
                            {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list"}]}
                            """;
                } else {
                    calls.add(new Request(exchange.getRequestHeaders().getFirst("Authorization"),
                            JSON.readTree(exchange.getRequestBody())));
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    preview = calls.size() == 2;
                    payload = preview ? """
                            data: {"type":"response.output_text.delta","delta":"半段预览"}

                            """ : """
                            data: {"type":"response.completed","response":{"status":"completed","output":[
                            data: {"type":"message","role":"assistant","status":"completed","content":[
                            data: {"type":"output_text","text":"完整回答"}]}]}}

                            """;
                }
                var bytes = payload.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, preview ? 0 : bytes.length);
                exchange.getResponseBody().write(bytes);
                if (preview) {
                    exchange.getResponseBody().flush();
                    // A definitive rejection leaves the preview for a player-initiated retry.
                    String failureCode = previewEnd.orTimeout(20, TimeUnit.SECONDS).join();
                    exchange.getResponseBody().write("""
                            data: {"type":"response.failed","response":{"error":{"code":"%s"}}}

                            """.formatted(failureCode).getBytes(UTF_8));
                }
            }
        });
        server.start();
        Path profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.execution.saveAll(StudioExecution.Mode.DIRECT);
        owner = advisor.addAccount("账号甲");
        other = advisor.addAccount("账号乙");
        advisor.login(owner);
        advisor.login(other);
        await(() -> !advisor.listModels().isEmpty());
        assertEquals(owner, advisor.selectedAccount().orElseThrow());
        room.chat.open(room);
    }

    @AfterEach void close() {
        previewEnd.complete("subscription_sharing_unsupported_capability");
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private void await(BooleanSupplier ready) throws InterruptedException {
        while (!ready.getAsBoolean()) {
            room.tick();
            Thread.sleep(5);
        }
    }

    private void send(String text) throws InterruptedException {
        boolean first = calls.isEmpty();
        room.chatText(text);
        room.chatKey(GLFW_KEY_ENTER, 0);
        if (first) {
            assertFalse(room.chat.busy());
            assertTrue(calls.isEmpty());
            click("approval_confirm");
        }
        assertFalse(room.approval.showing());
        assertTrue(room.chat.busy(), () -> room.chat.hint);
        await(() -> !room.chat.busy());
    }

    private void click(String id) {
        var control = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").textValue()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " " + room.chat.hint));
        assertTrue(control.path("nativeOnly").asBoolean());
        var point = JSON.createObjectNode().put("x", control.get("x").asInt()).put("y", control.get("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> room.execute("press", JSON.createObjectNode().put("id", id)));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }

    private enum Change { DISABLE_OWNER, MOVE_OTHER_FIRST, ENABLE_EARLIER }

    @ParameterizedTest @EnumSource(Change.class)
    void retryWaitsForThePreferredAccountWhileTheQueueKeepsItsOwner(Change change) throws Exception {
        if (change == Change.ENABLE_EARLIER) {
            room.advisor.enableAccount(other, false);
            room.advisor.moveAccount(other, 0);
        }
        send("上次的问题");
        send("待重试的问题");
        assertEquals("半段预览", room.chat.partial.toString());
        assertEquals("待重试的问题", room.chat.input.text());
        int original = room.chatInputScope();
        room.chatKey(GLFW_KEY_ESCAPE, 0);

        // Pin one card to the current login without ticking the queue or sending a paper.
        room.execute("press", JSON.createObjectNode().put("id", "pool"));
        room.execute("add_topic", JSON.createObjectNode().put("title", "Trees").put("question", "Count leaves."));
        room.execute("press", JSON.createObjectNode().put("id", "queue_open"));
        room.execute("press", JSON.createObjectNode().put("id", "queue_add_all"));
        click("queue_start");
        assertFalse(room.approval.showing());
        assertTrue(room.queue.active(), () -> room.message);
        switch (change) {
            case DISABLE_OWNER -> room.advisor.enableAccount(owner, false);
            case MOVE_OTHER_FIRST -> room.advisor.moveAccount(other, 0);
            case ENABLE_EARLIER -> room.advisor.enableAccount(other, true);
        }
        room.accounts.refresh.tick(room, System.nanoTime());
        assertEquals(owner, room.advisor.selectedAccount().orElseThrow());
        room.chat.open(room);
        room.chatKey(GLFW_KEY_ENTER, 0);
        assertFalse(room.chat.busy());
        assertTrue(room.chat.hint.contains("首选"), () -> room.chat.hint);
        assertEquals("待重试的问题", room.chat.dialogue.draft());
        assertEquals("半段预览", room.chat.partial.toString());
        assertEquals(original, room.chatInputScope());
        assertFalse(room.state().path("controls").valueStream().anyMatch(c -> c.path("id").asText().equals("chat_send")));
        assertTrue(room.queue.active());

        room.chatKey(GLFW_KEY_ESCAPE, 0);
        room.execute("press", JSON.createObjectNode().put("id", "queue_pause"));
        await(() -> other.equals(room.advisor.selectedAccount().orElse(null)) && !room.advisor.listModels().isEmpty());
        room.chat.open(room);
        assertEquals(original, room.chatInputScope());
        assertEquals("待重试的问题", room.chat.input.text());
        assertTrue(room.chat.partial.isEmpty());
        assertTrue(room.chat.question.isEmpty());
        assertEquals(1, room.chat.dialogue.turns().size());
        assertTrue(room.chat.dialogue.needsConsent(room));
        room.chatKey(GLFW_KEY_ENTER, 0);
        assertFalse(room.chat.busy());
        click("approval_cancel");
        assertEquals("待重试的问题", room.chat.input.text());
        assertEquals(2, calls.size());
        click("chat_context");
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        send("新账号的新问题");
        assertEquals(3, calls.size());
        assertEquals("Bearer synthetic-" + other, calls.getLast().authorization());
        assertEquals(1, calls.getLast().body().path("input").size());
        assertEquals("新账号的新问题", calls.getLast().body().at("/input/0/content").textValue());
    }

    @Test void disablingDuringStreamingLeavesTheReaderAloneAndNeverReplaysTheDraft() throws Exception {
        send("上次的问题");
        previewEnd = new CompletableFuture<>();
        room.chatText("已经发出");
        room.chatKey(GLFW_KEY_ENTER, 0);
        await(() -> !room.chat.partial.isEmpty());
        room.chatText("尚未发出");
        room.chat.press(room, "chat_close");
        room.accounts.press(room, "account_toggle_0");
        await(() -> !room.accounts.saving());
        assertFalse(room.advisor.profiles().getFirst().enabled());
        assertEquals(owner, room.advisor.selectedAccount().orElseThrow());
        assertTrue(room.chat.busy());
        assertEquals("半段预览", room.chat.partial.toString());
        assertEquals("尚未发出", room.chat.dialogue.draft());

        // Even a normally recoverable failure cannot send another request after the account is disabled.
        previewEnd.complete("server_error");
        await(() -> other.equals(room.advisor.selectedAccount().orElse(null)));
        room.chat.open(room);
        assertFalse(room.chat.busy());
        assertTrue(room.chat.partial.isEmpty());
        assertTrue(room.chat.question.isEmpty());
        assertEquals("尚未发出", room.chat.input.text());
        assertEquals(1, room.chat.dialogue.turns().size());
        assertTrue(room.chat.dialogue.needsConsent(room));
        assertEquals(2, calls.size());
        assertEquals("Bearer synthetic-" + owner, calls.getLast().authorization());
    }

    @Test void newConversationSendsNoHistoryOrPreviewAndKeepsTheOriginalRetryDraft() throws Exception {
        send("上次的问题");
        send("待重试的问题");
        int original = room.chatInputScope();
        room.chat.press(room, "chat_new");
        assertTrue(room.chat.partial.isEmpty());
        assertTrue(room.chat.input.text().isEmpty());
        send("换个话题");
        assertEquals(1, calls.getLast().body().path("input").size());
        assertEquals("换个话题", calls.getLast().body().at("/input/0/content").textValue());
        room.chat.press(room, "chat_history");
        room.chat.press(room, "chat_pick_" + original);
        assertEquals("待重试的问题", room.chat.input.text());
        room.chatKey(GLFW_KEY_ENTER, 0);
        await(() -> !room.chat.busy());
        assertEquals(4, calls.size());
        assertEquals(List.of("上次的问题", "完整回答", "待重试的问题"), calls.getLast().body().path("input")
                .valueStream().map(row -> row.path("content").textValue()).toList());
    }

    @Test void disablingInAnotherWindowBlocksTheNextDraftBeforeDispatch() throws Exception {
        room.chatText("只给原账号");
        SyntheticAccounts.open(home.resolve("profile")).setEnabled(owner, false);
        room.chatKey(GLFW_KEY_ENTER, 0);
        assertFalse(room.chat.busy());
        assertEquals("只给原账号", room.chat.dialogue.draft());
        await(() -> other.equals(room.advisor.selectedAccount().orElse(null)));
        assertEquals("只给原账号", room.chat.input.text());
        assertFalse(room.chat.busy());
        assertTrue(calls.isEmpty());
    }
}
