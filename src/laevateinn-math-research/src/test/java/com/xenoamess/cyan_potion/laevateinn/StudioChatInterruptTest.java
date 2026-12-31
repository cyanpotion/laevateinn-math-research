package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.mcp.AutomationBridge;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

/** Headless rendering with the desktop's click, text and key entry points and local HTTP/SSE. */
@Timeout(60)
class StudioChatInterruptTest {
    private enum Ending {
        EOF, DISCONNECT, SERVER_ERROR, REJECTED, STOP;

        boolean recoverable() { return this == EOF || this == DISCONNECT || this == SERVER_ERROR; }
        String preview() { return recoverable() ? PROGRESS : PARTIAL; }
    }

    private static final String FIRST = "私下讨论一个例子";
    private static final String QUESTION = "这次先问一个引理";
    private static final String NEXT = "下一问从头考虑";
    private static final String PROGRESS = "正在推导引理的第一步";
    private static final String PARTIAL = "只在预览中 partial@example.test";
    private static final String FINAL = "完整答复";
    private static final String FAILURE = "private-service-diagnostic";
    private static final String LATE = "迟到的答复";

    @TempDir Path home;
    private final List<JsonNode> calls = new CopyOnWriteArrayList<>();
    private final List<String> requestIds = new CopyOnWriteArrayList<>();
    private final CountDownLatch release = new CountDownLatch(1);
    private HttpServer server;
    private ResearchSession room;
    private AutomationBridge bridge;

    private void open(Ending ending) throws Exception {
        open(2, ending);
    }

    private void open(int interruptedCall, Ending... endings) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            try (exchange) {
                if (exchange.getRequestURI().getPath().endsWith("/models")) {
                    byte[] body = """
                            {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list"}]}
                            """.getBytes(UTF_8);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                    return;
                }
                requestIds.add(exchange.getRequestHeaders().getFirst("X-Client-Request-Id"));
                calls.add(JSON.readTree(exchange.getRequestBody()));
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                // A short fixed-length body breaks HTTP itself. EOF ends HTTP cleanly but omits
                // response.completed. Both must leave the assistant's preview out of history.
                int index = calls.size() - interruptedCall;
                Ending ending = index >= 0 && index < endings.length ? endings[index] : null;
                exchange.sendResponseHeaders(200, ending == Ending.DISCONNECT ? 4096 : 0);
                if (ending != null) interrupt(exchange, ending);
                else complete(exchange, FINAL);
            }
        });
        server.start();
        var profile = home.resolve("profile");
        // Enter must reach the interrupted stream without an extra click in the recorded events.
        StudioUsageNotice.remember(profile);
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, true, advisor);
        room.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
        advisor.login();
        bridge = new AutomationBridge(room, home.resolve("bridge.json"), 0);
        assertEquals("ROOM", room.state().path("screen").asText());
        click("chat");
        assertTrue(room.chatOpen());
    }

    private void interrupt(HttpExchange exchange, Ending ending) throws IOException {
        var body = exchange.getResponseBody();
        body.write(("data: {\"type\":\"response.output_text.delta\",\"delta\":\"" + ending.preview() + "\"}\n\n")
                .getBytes(UTF_8));
        body.flush();
        try {
            if (!release.await(20, TimeUnit.SECONDS)) throw new IOException("Missing test signal");
        } catch (InterruptedException interrupted) {
            throw new IOException(interrupted);
        }
        // The player can stop before the server attempts to deliver a late completion.
        if (ending == Ending.STOP) {
            body.write(("data: {\"type\":\"response.output_text.delta\",\"delta\":\"" + LATE + "\"}\n\n").getBytes(UTF_8));
            complete(exchange, LATE);
        }
        if (ending == Ending.SERVER_ERROR || ending == Ending.REJECTED) {
            String code = ending == Ending.SERVER_ERROR ? "server_error" : "subscription_sharing_unsupported_capability";
            body.write("""
                    data: {"type":"response.failed","response":{"error":{"code":"%s","message":"%s"}}}

                    """.formatted(code, FAILURE).getBytes(UTF_8));
        }
    }

    private static void complete(HttpExchange exchange, String answer) throws IOException {
        exchange.getResponseBody().write(("""
                data: {"type":"response.completed","response":{"status":"completed","output":[
                data: {"type":"message","role":"assistant","status":"completed","content":[
                data: {"type":"output_text","text":"%s"}]}]}}

                """).formatted(answer).getBytes(UTF_8));
    }

    @AfterEach void close() {
        release.countDown();
        if (bridge != null) bridge.close();
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private void click(String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow();
        if (id.equals("chat_stop")) assertTrue(button.path("nativeOnly").asBoolean());
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        var result = room.input("ui_click", point);
        bridge.record("ui_click", point, result);
        assertTrue(result.path("ok").asBoolean(), id);
    }

    private void type(String text) {
        text.codePoints().forEach(room::chatCodePoint);
        assertEquals(text, room.chat.input.text());
    }

    private void await(BooleanSupplier done) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!done.getAsBoolean() && System.nanoTime() < deadline) {
            room.tick();
            bridge.drain();
            Thread.sleep(5);
        }
        assertTrue(done.getAsBoolean());
    }

    private void assertPrivate(JsonNode data) {
        String json = data.toString();
        for (String hidden : List.of(FIRST, QUESTION, NEXT, PROGRESS, PARTIAL, "partial@example.test", FINAL, FAILURE, LATE)) {
            assertFalse(json.contains(hidden), "Chat content escaped to automation");
        }
    }

    private void verifyEvents(int clicks) throws Exception {
        var descriptor = JSON.readTree(home.resolve("bridge.json").toFile());
        var request = HttpRequest.newBuilder(URI.create(descriptor.path("url").asText()))
                .header("Authorization", "Bearer " + descriptor.path("token").asText())
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.ofString("{\"operation\":\"events\"}")).build();
        try (var http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            var reply = http.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
            await(reply::isDone);
            assertEquals(200, reply.get().statusCode());
            var events = JSON.readTree(reply.get().body());
            assertEquals(clicks, events.size());
            assertPrivate(events);
        }
    }

    private void assertContinuation(int original) {
        var id = requestIds.get(original);
        assertNotNull(id);
        assertEquals(id, requestIds.get(original + 1));
        var before = calls.get(original).path("input");
        var after = calls.get(original + 1).path("input");
        assertEquals(QUESTION, before.get(before.size() - 1).path("content").asText());
        assertEquals(before.size() + 2, after.size());
        for (int i = 0; i < before.size(); i++) assertEquals(before.get(i), after.get(i));
        assertEquals("assistant", after.get(before.size()).path("role").asText());
        assertEquals(PROGRESS, after.get(before.size()).path("content").asText());
        assertEquals("user", after.get(before.size() + 1).path("role").asText());
        assertFalse(after.get(before.size() + 1).path("content").asText().isBlank());
        assertFalse(after.toString().contains(NEXT));
        assertFalse(calls.get(original + 1).toString().contains(FAILURE));
    }

    @ParameterizedTest @EnumSource(value = Ending.class, names = {"EOF", "DISCONNECT", "SERVER_ERROR"})
    void recoverableFailureResumesTheSameTurnAndPreservesTheNextDraft(Ending ending) throws Exception {
        open(ending);
        type(FIRST);
        room.chatKey(GLFW_KEY_ENTER, 0);
        await(() -> !room.chat.busy());
        type(QUESTION);
        room.chatKey(GLFW_KEY_ENTER, 0);
        await(() -> room.chat.partial.toString().equals(PROGRESS));
        type(NEXT);
        assertEquals(List.of(new Turn(FIRST, FINAL)), room.chat.dialogue.context());
        assertPrivate(room.state());
        release.countDown();
        await(() -> !room.chat.busy());

        assertEquals(3, calls.size());
        assertContinuation(1);
        assertTrue(room.progress.isEmpty());
        assertTrue(room.chat.partial.isEmpty());
        assertTrue(room.chat.question.isEmpty());
        assertEquals(NEXT, room.chat.input.text());
        assertEquals(NEXT, room.chat.dialogue.draft());
        var completed = List.of(new Turn(FIRST, FINAL), new Turn(QUESTION, FINAL));
        assertEquals(completed, room.chat.dialogue.turns());
        assertEquals(completed, room.chat.dialogue.context());
        assertPrivate(room.state());
        verifyEvents(1);

        room.chatKey(GLFW_KEY_ENTER, 0);
        await(() -> !room.chat.busy());
        assertEquals(4, calls.size());
        assertNotEquals(requestIds.get(2), requestIds.get(3));
        assertEquals(List.of(FIRST, FINAL, QUESTION, FINAL, NEXT), calls.getLast().path("input")
                .valueStream().map(row -> row.path("content").asText()).toList());
        assertFalse(calls.getLast().toString().contains(PROGRESS));
        assertEquals(3, room.chat.dialogue.turns().size());
        assertPrivate(room.state());
    }

    @Test void explicitRejection() throws Exception { verifyInterruptedReply(Ending.REJECTED); }
    @Test void explicitStop() throws Exception { verifyInterruptedReply(Ending.STOP); }

    @ParameterizedTest @EnumSource(Ending.class)
    void interruptedFirstQuestionSurvivesWhitespaceAndAConversationSwitch(Ending ending) throws Exception {
        // End any recovered request with a definitive rejection. It must stop just like a player cancellation.
        open(1, ending, Ending.REJECTED);
        int first = room.chatInputScope();
        type(QUESTION);
        room.chatKey(GLFW_KEY_ENTER, 0);
        await(() -> room.chat.partial.toString().equals(ending.preview()));
        type(" \u3000\u00a0");
        room.chatKey(GLFW_KEY_ENTER, GLFW_MOD_SHIFT);
        assertEquals(" \u3000\u00a0\n", room.chat.input.text());
        if (ending == Ending.STOP) click("chat_stop");
        release.countDown();
        await(() -> !room.chat.busy());

        assertEquals(ending.recoverable() ? 2 : 1, calls.size());
        if (ending.recoverable()) assertContinuation(0);
        assertTrue(room.progress.isEmpty());
        assertEquals(PARTIAL, room.chat.partial.toString());
        assertFalse(room.chat.hint.contains(FAILURE));
        assertTrue(room.chat.dialogue.turns().isEmpty());
        assertEquals(QUESTION, room.chat.input.text());
        assertEquals(QUESTION, room.chat.dialogue.draft());
        click("chat_new");
        assertTrue(room.chat.input.text().isEmpty());
        click("chat_history");
        click("chat_pick_" + first);
        assertEquals(QUESTION, room.chat.input.text());
        assertTrue(room.chat.dialogue.turns().isEmpty());
        assertTrue(room.chat.dialogue.context().isEmpty());
        assertPrivate(room.state());
        assertEquals(ending.recoverable() ? 2 : 1, calls.size());
    }

    @Test void stopKeepsNextDraftAndOffersRetryWhenOnlyANewlineRemains() throws Exception {
        open(1, Ending.STOP);
        type(QUESTION);
        room.chatKey(GLFW_KEY_ENTER, 0);
        await(() -> room.chat.partial.toString().equals(PARTIAL));
        type(NEXT);
        click("chat_stop");
        release.countDown();
        await(() -> !room.chat.busy());
        assertEquals(NEXT, room.chat.input.text());
        assertTrue(room.state().path("controls").valueStream()
                .noneMatch(c -> "chat_retry".equals(c.path("id").asText())));
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatKey(GLFW_KEY_ENTER, GLFW_MOD_SHIFT);
        assertEquals("\n", room.chat.input.text());
        click("chat_retry");
        assertEquals(QUESTION, room.chat.input.text());
        assertEquals(QUESTION, room.chat.dialogue.draft());
        assertTrue(room.chat.dialogue.context().isEmpty());
        assertEquals(1, calls.size());
    }

    @Test void retryClearsOnlyTheLivePreviewAndStaleCallbacksCannotTouchTheNextTurn() throws Exception {
        foldWithPendingReply();
        // Hold a real ticket open on loopback while delivering the callbacks in game-thread order.
        var ticket = StudioChat.class.getDeclaredField("ticket");
        ticket.setAccessible(true);
        var queue = new ArrayDeque<Runnable>();
        var refreshes = new AtomicInteger();
        var chat = room.chat;
        var preview = chat.preview(ticket.get(chat), queue::add, refreshes::incrementAndGet);
        preview.activity(Phase.HEARTBEAT);
        preview.accept("旧结尾");
        preview.activity(Phase.RETRYING);
        preview.accept("重新生成");
        assertEquals(PARTIAL, chat.partial.toString());
        assertEquals(0, refreshes.get());
        queue.remove().run();
        assertEquals(PARTIAL + "旧结尾", chat.partial.toString());
        queue.remove().run();
        assertTrue(chat.partial.isEmpty());
        assertTrue(chat.busy());
        assertEquals(QUESTION, chat.question);
        assertEquals(NEXT, chat.input.text());
        assertEquals(NEXT, chat.dialogue.draft());
        assertEquals(List.of(new Turn(FIRST, FINAL)), chat.dialogue.context());
        queue.remove().run();
        assertEquals("重新生成", chat.partial.toString());
        assertEquals(3, refreshes.get());
        assertTrue(queue.isEmpty());

        preview.activity(Phase.RETRYING);
        preview.accept(LATE);
        click("cancel");
        queue.remove().run();
        queue.remove().run();
        assertEquals("重新生成", chat.partial.toString());
        assertEquals(3, refreshes.get());
        release.countDown();
        await(() -> !chat.busy());
        click("chat");
        room.chatKey(GLFW_KEY_ENTER, 0);
        assertTrue(chat.busy());
        var next = chat.preview(ticket.get(chat), queue::add, refreshes::incrementAndGet);
        next.accept("下一轮预览");
        preview.activity(Phase.RETRYING);
        preview.accept(LATE);
        while (!queue.isEmpty()) queue.remove().run();
        assertEquals("下一轮预览", chat.partial.toString());
        assertEquals(4, refreshes.get());
        await(() -> !chat.busy());
        assertEquals(List.of(new Turn(FIRST, FINAL), new Turn(NEXT, FINAL)), chat.dialogue.context());
        assertEquals(3, calls.size());
    }

    @Test void stopInChatRejectsAnAlreadyQueuedCompletionAndRestoresTheQuestion() throws Exception {
        open(Ending.STOP);
        type(FIRST);
        room.chatKey(GLFW_KEY_ENTER, 0);
        await(() -> !room.chat.busy());
        type(QUESTION);
        room.chatKey(GLFW_KEY_ENTER, 0);
        await(() -> room.chat.partial.toString().equals(PARTIAL));
        finishBeforeNextTick();
        click("chat_stop");
        click("chat_stop");
        room.tick();

        assertFalse(room.chat.busy());
        assertTrue(room.progress.isEmpty());
        assertEquals(List.of(new Turn(FIRST, FINAL)), room.chat.dialogue.context());
        assertEquals(QUESTION, room.chat.input.text());
        assertEquals(PARTIAL, room.chat.partial.toString());
        assertTrue(room.chat.hint.contains("已停止"));
        assertEquals(2, calls.size());
    }

    @Test void cancelAfterFoldingChatAlsoRejectsAnAlreadyQueuedCompletion() throws Exception {
        foldWithPendingReply();
        finishBeforeNextTick();
        click("cancel");
        click("cancel");
        room.tick();

        assertFalse(room.chat.busy());
        assertTrue(room.progress.isEmpty());
        assertEquals(ResearchSession.Screen.RESOURCES, room.screen);
        assertPrivate(room.state());
        click("chat");
        assertEquals(List.of(new Turn(FIRST, FINAL)), room.chat.dialogue.turns());
        assertEquals(NEXT, room.chat.input.text());
        assertTrue(room.chat.hint.contains("已停止"));
        assertFalse(room.chat.partial.toString().contains(LATE));
        room.chatKey(GLFW_KEY_ENTER, 0);
        await(() -> !room.chat.busy());
        assertEquals(3, calls.size());
        assertEquals(List.of(new Turn(FIRST, FINAL), new Turn(NEXT, FINAL)), room.chat.dialogue.context());
        for (String omitted : List.of(QUESTION, PARTIAL, LATE)) assertFalse(calls.getLast().toString().contains(omitted));
    }

    @Test void cancelAfterFoldingChatInterruptsTheActiveReaderWithoutWaitingForAnotherChunk() throws Exception {
        foldWithPendingReply();
        click("cancel");
        await(() -> !room.chat.busy());
        assertTrue(room.progress.isEmpty());
        release.countDown();
        click("chat");
        assertEquals(NEXT, room.chat.input.text());
        assertTrue(room.chat.hint.contains("已停止"));
        assertEquals(PARTIAL, room.chat.partial.toString());
        assertEquals(List.of(new Turn(FIRST, FINAL)), room.chat.dialogue.context());
        assertEquals(2, calls.size());
    }

    @Test void switchingPagesWithoutCancellingKeepsTheAnswerAndDraftInTheirChat() throws Exception {
        foldWithPendingReply();
        finishBeforeNextTick();
        room.tick();
        assertEquals(ResearchSession.Screen.RESOURCES, room.screen);
        assertFalse(room.chat.busy());
        assertPrivate(room.state());
        click("chat");
        assertEquals(List.of(new Turn(FIRST, FINAL), new Turn(QUESTION, LATE)), room.chat.dialogue.context());
        assertEquals(NEXT, room.chat.input.text());
        assertTrue(room.chat.partial.isEmpty());
        assertEquals(2, calls.size());
    }

    private void foldWithPendingReply() throws Exception {
        open(Ending.STOP);
        type(FIRST);
        room.chatKey(GLFW_KEY_ENTER, 0);
        await(() -> !room.chat.busy());
        type(QUESTION);
        room.chatKey(GLFW_KEY_ENTER, 0);
        await(() -> room.chat.partial.toString().equals(PARTIAL));
        type(NEXT);
        click("chat_close");
        click("more");
        click("resources");
        assertEquals(ResearchSession.Screen.RESOURCES, room.screen);
        assertTrue(room.chat.busy());
        assertPrivate(room.state());
    }

    private void finishBeforeNextTick() throws Exception {
        // Wait for the actual HTTP reader to enqueue its result, without draining the UI queue.
        var reading = room.chat.currentReader();
        assertNotNull(reading);
        release.countDown();
        assertTrue(reading.join(Duration.ofSeconds(10)));
        assertTrue(room.chat.busy());
    }

    private void verifyInterruptedReply(Ending ending) throws Exception {
        open(ending);
        type(FIRST);
        room.chatKey(GLFW_KEY_ENTER, 0);
        await(() -> !room.chat.busy());
        var prior = List.of(new Turn(FIRST, FINAL));
        assertEquals(prior, room.chat.dialogue.context());

        type(QUESTION);
        room.chatKey(GLFW_KEY_ENTER, 0);
        await(() -> room.chat.partial.toString().equals(PARTIAL));
        assertTrue(room.chat.busy());
        assertEquals(2, calls.size());
        if (ending == Ending.STOP) {
            type(NEXT);
            room.chatKey(GLFW_KEY_ENTER, 0);
        }
        assertPrivate(room.state());
        if (ending == Ending.STOP) click("chat_stop");
        else release.countDown();
        await(() -> !room.chat.busy());
        release.countDown();

        assertTrue(room.progress.isEmpty());
        assertFalse(room.chat.hint.contains(FAILURE));
        assertEquals(prior, room.chat.dialogue.turns());
        assertEquals(prior, room.chat.dialogue.context());
        String draft = ending == Ending.STOP ? NEXT : QUESTION;
        assertEquals(draft, room.chat.input.text());
        assertEquals(draft, room.chat.dialogue.draft());
        assertPrivate(room.state());
        click("chat_close");
        click("chat");
        assertEquals(draft, room.chat.input.text());
        verifyEvents(ending == Ending.STOP ? 4 : 3);
        assertEquals(2, calls.size());

        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        type(NEXT);
        room.chatKey(GLFW_KEY_ENTER, 0);
        await(() -> !room.chat.busy());
        assertEquals(3, calls.size());
        for (String omitted : List.of(QUESTION, PARTIAL, FAILURE, LATE)) {
            assertFalse(calls.getLast().toString().contains(omitted));
        }
        var input = calls.getLast().path("input");
        assertEquals(3, input.size());
        assertEquals(FIRST, input.get(0).path("content").asText());
        assertEquals(FINAL, input.get(1).path("content").asText());
        assertEquals(NEXT, input.get(2).path("content").asText());
        assertEquals(List.of(prior.getFirst(), new Turn(NEXT, FINAL)), room.chat.dialogue.context());
        assertPrivate(room.state());
    }
}
