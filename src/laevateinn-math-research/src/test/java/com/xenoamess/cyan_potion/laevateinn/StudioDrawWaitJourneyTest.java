package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_A;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

/** Offscreen desktop draw with a synthetic login and a loopback stream held between output events. */
@Timeout(60)
final class StudioDrawWaitJourneyTest {
    private static final String FOCUS = "随机路径的顶点个数";
    private static final String SOURCE = "https://example.invalid/paths";
    private enum Ending {
        COMPLETE, CANCEL, EOF, DONE_ONLY, SERVICE_ERROR, UNKNOWN_FAILURE,
        STATUSLESS_NOTICE, NOTICE_THEN_COMPLETE, ERROR_WITH_STATUS, RATE_LIMIT, CONFLICT
    }
    private enum Stream { NORMAL, TRUNCATED, INTERRUPTED_CALL }
    private enum FinishesFirst { CHAT, DRAW }
    private record Request(String path, String auth, String clientId, JsonNode body) { }
    private record Reply(String text, Stream stream, CompletableFuture<Void> first,
                         CompletableFuture<Void> second, CompletableFuture<Ending> finish) {
        Reply(int from, int to) { this(topics(from, to)); }
        Reply(String text) { this(text, Stream.NORMAL); }
        Reply(String text, Stream stream) {
            this(text, stream, new CompletableFuture<>(), new CompletableFuture<>(), new CompletableFuture<>());
        }
    }

    @TempDir Path home;
    private final List<Request> calls = new CopyOnWriteArrayList<>();
    private final List<Reply> replies = new CopyOnWriteArrayList<>();
    private ResearchSession room;
    private HttpServer server;
    private UUID owner;
    private byte[] mask;

    @BeforeEach void open() throws Exception {
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.createDirectory(rules.resolve("analysis"));
        var scorer = "analysis/review_topics.py";
        Files.copy(Path.of("math_research_public", scorer), rules.resolve(scorer));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],
                 "steps":{"0":["draw.md","analysis/review_topics.py"]}}
                """);
        Files.writeString(rules.resolve("draw.md"), "Check synthetic path questions.");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Thread::startVirtualThread);
        server.createContext("/", this::respond);
        server.start();
        StudioSchedule.INITIAL.save(home.resolve("player"), new StudioSchedule(1, 2).template());
        var routes = new StudioExecution(home.resolve("player"));
        routes.save(StudioExecution.Feature.DRAW, StudioExecution.Mode.DIRECT);
        routes.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
        openRoom();
    }

    private void openRoom() throws Exception {
        var profile = home.resolve("player");
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        room.nativeEditor();
        if (owner == null) owner = advisor.addAccount("合成抽卡账号");
        login(owner);
        room.execute("press", JSON.createObjectNode().put("id", "pool"));
    }

    private void login(UUID id) throws Exception {
        var advisor = room.advisor;
        advisor.login(id);
        assertTrue(advisor.followPriority());
        assertEquals(id, advisor.selectedAccount().orElseThrow());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
        owner = id;
    }

    @AfterEach void close() {
        for (var reply : replies) {
            reply.first.complete(null);
            reply.second.complete(null);
            reply.finish.complete(Ending.CANCEL);
        }
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private static String topics(int from, int to) {
        var answer = JSON.createObjectNode().put("cutoff", "2026-01-01");
        var candidates = answer.putArray("candidates");
        for (int n = from; n <= to; n++) {
            var row = candidates.addObject().put("title", "Paths of length " + n)
                    .put("question", "How many vertices lie on a path of length " + n + "?")
                    .put("field", "图论").put("source", SOURCE).put("overlap", "clear")
                    .put("evidence", "第 1 页只给出路径的定义。").put("confidence", "中")
                    .put("decision", "未入选").put("reason", "需复核").put("condition", "核对推广");
            for (int i = 0; i < 8; i++) row.withArray("points").add(4);
        }
        return answer.toString();
    }

    private static void event(HttpExchange exchange, ObjectNode data) throws IOException {
        var output = exchange.getResponseBody();
        output.write(("data: " + data + "\n\n").getBytes(UTF_8));
        output.flush();
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getRequestHeaders();
            var request = new Request(exchange.getRequestURI().getPath(), headers.getFirst("Authorization"),
                    headers.getFirst("X-Client-Request-Id"), JSON.readTree(exchange.getRequestBody()));
            int index;
            synchronized (calls) {
                index = calls.size();
                calls.add(request);
            }
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            if (index >= replies.size()) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            var reply = replies.get(index);
            // Simulate a socket cut by closing before the advertised content length.
            boolean truncated = reply.stream != Stream.NORMAL;
            if (truncated) exchange.getResponseHeaders().set("Connection", "close");
            exchange.sendResponseHeaders(200, truncated ? 1_000_000 : 0);
            boolean draw = request.body().path("tool_choice").asText().equals("required");
            String text = reply.text;
            if (text.isEmpty()) {
                event(exchange, JSON.createObjectNode().put("type", "response.created")
                        .set("response", JSON.createObjectNode()));
                reply.finish.orTimeout(30, TimeUnit.SECONDS).join();
                return;
            }
            int split = draw ? text.indexOf("How many vertices") : -1;
            if (split < 0) split = text.length() / 2;
            reply.first.orTimeout(30, TimeUnit.SECONDS).join();
            event(exchange, JSON.createObjectNode().put("type", "response.output_text.delta")
                    .put("delta", text.substring(0, split)));
            reply.second.orTimeout(30, TimeUnit.SECONDS).join();
            event(exchange, JSON.createObjectNode().put("type", "response.output_text.delta")
                    .put("delta", text.substring(split)));
            if (reply.stream == Stream.INTERRUPTED_CALL) unfinishedCall(exchange);
            var ending = reply.finish.orTimeout(30, TimeUnit.SECONDS).join();
            switch (ending) {
                case EOF, CANCEL -> { return; }
                case DONE_ONLY -> {
                    exchange.getResponseBody().write("data: [DONE]\n\n".getBytes(UTF_8));
                    exchange.getResponseBody().flush();
                    return;
                }
                case STATUSLESS_NOTICE, NOTICE_THEN_COMPLETE, ERROR_WITH_STATUS -> {
                    var error = JSON.createObjectNode().put("type", "error");
                    if (ending == Ending.ERROR_WITH_STATUS) error.put("status", 500);
                    error.putObject("error").put("code", "server_error").put("message", "fixture_private_failure");
                    event(exchange, error);
                    if (ending != Ending.NOTICE_THEN_COMPLETE) return;
                }
                case SERVICE_ERROR, UNKNOWN_FAILURE, RATE_LIMIT -> {
                    var failed = JSON.createObjectNode().put("type", "response.failed");
                    String code = ending == Ending.SERVICE_ERROR ? "server_error"
                            : ending == Ending.RATE_LIMIT ? "rate_limit_exceeded" : "fixture_new_code";
                    failed.putObject("response").put("status", "failed").putObject("error")
                            .put("code", code).put("message", "fixture_private_failure");
                    event(exchange, failed);
                    return;
                }
                case CONFLICT -> {
                    exchange.getResponseBody().write("event: response.completed\n".getBytes(UTF_8));
                    event(exchange, JSON.createObjectNode().put("type", "response.output_text.delta").put("delta", "!"));
                    return;
                }
                case COMPLETE -> { }
            }
            var done = JSON.createObjectNode().put("type", "response.completed");
            var output = done.putObject("response").put("status", "completed").putArray("output");
            if (draw) output.addObject().put("type", "web_search_call").put("status", "completed")
                    .putObject("action").put("type", "search").putArray("sources")
                    .addObject().put("type", "url").put("url", SOURCE);
            if (draw) output.addObject().put("type", "web_search_call").put("status", "completed")
                    .putObject("action").put("type", "open_page").put("url", SOURCE);
            output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                    .putArray("content").addObject().put("type", "output_text").put("text", text);
            event(exchange, done);
        }
    }

    private static void unfinishedCall(HttpExchange exchange) throws IOException {
        var call = JSON.createObjectNode().put("type", "response.output_item.added").put("output_index", 1);
        call.putObject("item").put("type", "function_call").put("name", "fixture_internal")
                .put("id", "fc_unfinished").put("call_id", "call_hidden");
        event(exchange, call);
        event(exchange, JSON.createObjectNode().put("type", "response.function_call_arguments.delta")
                .put("item_id", "fc_unfinished").put("delta", "{\"private\":\"fixture_arguments"));
        // An output_text label cannot make a known function item part of the public draft.
        event(exchange, JSON.createObjectNode().put("type", "response.output_text.delta")
                .put("item_id", "fc_unfinished").put("output_index", 0).put("delta", "fixture_private_delta"));
        event(exchange, JSON.createObjectNode().put("type", "response.reasoning_summary_text.delta")
                .put("delta", "fixture_reasoning"));
        // Let the game acknowledge all preceding events before the server cuts this first socket.
        event(exchange, JSON.createObjectNode().put("type", "response.web_search_call.in_progress")
                .put("item_id", "ws_in_progress").put("output_index", 2));
    }

    private void await(BooleanSupplier ready) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        do {
            room.tick();
            if (ready.getAsBoolean()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < until);
        fail(room.progress + " " + room.message);
    }

    private JsonNode control(String id) {
        return room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElse(null);
    }

    private void click(String id) {
        var button = control(id);
        assertNotNull(button, () -> id + " " + room.message);
        assertTrue(button.path("nativeOnly").asBoolean(), id);
        var at = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at), id);
        assertTrue(room.input("ui_click", at).path("ok").asBoolean(), id);
    }

    private void localKey(String key) {
        var input = JSON.createObjectNode().put("key", key);
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_key", input), key);
        assertTrue(room.input("ui_key", input).path("ok").asBoolean(), key);
    }

    private void waiting(boolean live) throws IOException {
        assertNotNull(room.drawWait);
        assertEquals(live, room.drawWait.observing());
        assertTrue(room.researchInProgress());
        assertNotNull(control(live ? "draw_animation" : "draw_live"));
        assertNotNull(control("cancel"));
        assertNull(control("draw_10"));
        String state = room.state().toString();
        for (String hidden : List.of(FOCUS, "合成抽卡账号", owner.toString(), "Paths of length", "How many vertices", SOURCE)) {
            assertFalse(state.contains(hidden), hidden);
        }
        assertArrayEquals(mask, room.screenshot());
        assertEquals(1, calls.size());
        assertTrue(room.notebook.topics().cards().isEmpty());
    }

    private int[] transcript() {
        return room.render().getRGB(88, 263, 727, 288, null, 0, 727);
    }

    private int[] streamText(Reply reply, int[] before) throws InterruptedException {
        reply.first.complete(null);
        await(() -> control("draw_text") != null && !Arrays.equals(before, transcript()));
        var prefix = transcript();
        reply.second.complete(null);
        await(() -> !Arrays.equals(prefix, transcript()));
        return transcript();
    }

    private void finish(Reply reply, Ending ending) throws InterruptedException {
        if (ending == Ending.CANCEL) click("cancel");
        else reply.finish.complete(ending);
        await(() -> !room.researchInProgress());
        reply.finish.complete(Ending.CANCEL);
        room.tick();
        assertNull(room.drawWait);
    }

    private void requestDraw(int target) {
        if (!room.drawPoolOpen()) room.execute("press", JSON.createObjectNode().put("id", "deck_draw"));
        click("draw_" + target);
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText(FOCUS);
        click("form_confirm");
    }

    private void assertUsageNotice() {
        assertFalse(StudioUsageNotice.known(room.profile));
        assertTrue(room.approval.showing(), () -> room.message);
        assertNull(room.drawWait);
        assertNotNull(control("approval_confirm"));
        assertNotNull(control("approval_cancel"));
        assertNull(control("approval_next"));
        assertNull(control("approval_back"));
        assertTrue(calls.isEmpty());
    }

    @ParameterizedTest @EnumSource(value = Ending.class, names = {"COMPLETE", "CANCEL", "DONE_ONLY"})
    void switchingViewsNeverResendsAndOnlyCompletionRevealsCards(Ending ending) throws Exception {
        var reply = new Reply(1, 10);
        replies.add(reply);
        requestDraw(10);
        assertUsageNotice();
        room.nativeCapture(() -> fail("A draw must not expose the native framebuffer"));
        mask = room.screenshot();
        assertTrue(mask.length > 0);
        click("approval_confirm");
        await(() -> !calls.isEmpty());
        var request = calls.getFirst();
        assertEquals("/v1/responses", request.path());
        assertEquals("Bearer synthetic-" + owner, request.auth());
        assertEquals("required", request.body().path("tool_choice").textValue());
        assertEquals(1, request.body().path("tools").size());
        assertEquals("web_search", request.body().at("/tools/0/type").textValue());
        assertTrue(request.body().at("/input/0/content").asText().contains(FOCUS));
        waiting(false);
        click("draw_live");
        waiting(true);
        var empty = transcript();
        var complete = streamText(reply, empty);
        waiting(true);
        room.chatWheel(2);
        assertFalse(Arrays.equals(complete, transcript()));
        click("draw_latest");
        assertArrayEquals(complete, transcript());
        click("draw_animation");
        waiting(false);
        click("draw_live");
        waiting(true);
        assertArrayEquals(complete, transcript());
        if (ending == Ending.COMPLETE) {
            localKey("HOME");
            var beginning = transcript();
            assertFalse(Arrays.equals(complete, beginning));
            assertNotNull(control("draw_latest"));
            localKey("PAGE_DOWN");
            var next = transcript();
            assertFalse(Arrays.equals(beginning, next));
            localKey("PAGE_UP");
            assertArrayEquals(beginning, transcript());
            localKey("DOWN");
            var scrolled = transcript();
            assertFalse(Arrays.equals(scrolled, beginning) || Arrays.equals(scrolled, next));
            localKey("UP");
            assertArrayEquals(beginning, transcript());
            localKey("END");
            assertArrayEquals(complete, transcript());
            assertNull(control("draw_latest"));
            waiting(true);
        }
        finish(reply, ending);
        assertNull(control("draw_live"));
        assertNull(control("draw_animation"));
        assertNull(control("cancel"));
        assertEquals(1, calls.size());
        boolean revealed = ending == Ending.COMPLETE;
        assertEquals(revealed, room.state().path("revealing").asBoolean(), () -> room.message);
        if (revealed) room.execute("press", JSON.createObjectNode().put("id", "reveal_skip"));
        else assertNotNull(control("draw_10"));
        assertEquals(revealed ? 10 : 0, room.notebook.topics().cards().size(), () -> room.message);
    }

    @ParameterizedTest @EnumSource(FinishesFirst.class)
    void backgroundDrawAndChatCompleteIndependentlyWithoutTakingOverTheScreen(FinishesFirst first) throws Exception {
        var draw = new Reply(1, 10);
        var chat = new Reply("三角形有三条边。");
        String question = "三角形有几条边？";
        String draft = "下一问先讨论正方形。";
        var history = List.of(new Turn(question, chat.text));
        replies.addAll(List.of(draw, chat));

        requestDraw(10);
        assertUsageNotice();
        var privateScreen = room.screenshot();
        click("approval_confirm");
        await(() -> calls.size() == 1);
        var waiting = room.drawWait;
        assertNotNull(waiting);
        click("draw_background");
        assertEquals(ResearchSession.Screen.POOL, room.screen);
        assertSame(waiting, room.drawWait);
        assertNotNull(control("draw_view"));
        assertNull(control("draw_10"));
        click("chat");
        assertTrue(room.chatOpen());
        room.chatText(question);
        click("chat_send");
        assertFalse(room.approval.showing());
        assertTrue(room.chat.busy(), () -> room.chat.hint);
        await(() -> calls.size() == 2);
        var request = calls.getLast();
        assertEquals("/v1/responses", request.path());
        assertEquals("Bearer synthetic-" + owner, request.auth());
        assertEquals(question, request.body().at("/input/0/content").textValue());
        StudioDialogueTest.assertInteractiveTools(request.body(), true, false);
        assertEquals("auto", request.body().path("tool_choice").asText("auto"));
        assertFalse(request.body().toString().contains(FOCUS));

        // Hold both completion events while the two requests stream over independent connections.
        draw.first.complete(null);
        chat.first.complete(null);
        await(() -> !room.chat.partial.isEmpty());
        room.chatText(draft);
        draw.second.complete(null);
        chat.second.complete(null);
        await(() -> room.chat.partial.toString().equals(chat.text));
        assertSame(waiting, room.drawWait);
        assertArrayEquals(privateScreen, room.screenshot());
        if (first == FinishesFirst.CHAT) {
            chat.finish.complete(Ending.COMPLETE);
            await(() -> !room.chat.busy());
            assertEquals(history, room.chat.dialogue.turns());
            assertSame(waiting, room.drawWait);
            assertTrue(room.notebook.topics().cards().isEmpty());
            draw.finish.complete(Ending.COMPLETE);
        } else {
            draw.finish.complete(Ending.COMPLETE);
            await(() -> room.drawWait == null);
            assertTrue(room.chatOpen());
            assertTrue(room.chat.busy());
            assertEquals(chat.text, room.chat.partial.toString());
            assertEquals(draft, room.chat.input.text());
            assertNotNull(control("chat_stop"));
            chat.finish.complete(Ending.COMPLETE);
        }
        await(() -> room.drawWait == null && !room.chat.busy());
        assertTrue(room.chatOpen());
        assertFalse(room.state().path("revealing").asBoolean());
        assertEquals(history, room.chat.dialogue.turns());
        assertEquals(history, room.chat.dialogue.context());
        assertEquals(draft, room.chat.input.text());
        assertEquals(draft, room.chat.dialogue.draft());
        assertArrayEquals(privateScreen, room.screenshot());
        click("chat_close");
        assertEquals(ResearchSession.Screen.POOL, room.screen);
        assertEquals(10, room.notebook.topics().latestReveal().orElseThrow().cards().size());
        click("draw_view");
        assertTrue(room.state().path("revealing").asBoolean(), () -> room.message);
        room.execute("press", JSON.createObjectNode().put("id", "reveal_skip"));
        assertEquals(10, room.state().path("cards").asInt());
        assertNotNull(control("draw_10"));
        assertEquals(2, calls.size());
    }

    private String confirmDraw(int target, Reply reply) throws Exception {
        int previous = replies.size();
        replies.add(reply);
        assertEquals(previous, calls.size());
        requestDraw(target);
        if (previous == 0) {
            assertUsageNotice();
            click("approval_confirm");
        }
        assertTrue(StudioUsageNotice.known(room.profile));
        assertFalse(room.approval.showing(), () -> room.message);
        assertNotNull(room.drawWait);
        await(() -> calls.size() > previous);
        assertEquals(previous + 1, calls.size());
        var request = calls.getLast();
        assertEquals("Bearer synthetic-" + owner, request.auth());
        assertEquals("required", request.body().path("tool_choice").asText());
        var input = request.body().at("/input/0/content").asText();
        var context = JSON.readTree(input.lines().toList().getLast());
        assertEquals(target, context.path("count").asInt());
        assertEquals(FOCUS, context.path("focus").textValue());
        assertFalse(context.has("taken"));
        var id = UUID.fromString(context.path("requestId").asText()).toString();
        assertEquals(id, request.clientId());
        return id;
    }

    private void completeDraw(int target, Reply reply) throws Exception {
        var requestId = confirmDraw(target, reply);
        reply.first.complete(null);
        reply.second.complete(null);
        finish(reply, Ending.COMPLETE);
        assertEquals(replies.size(), calls.size());
        assertEquals(requestId, room.notebook.topics().latestReveal().orElseThrow().id());
        assertTrue(room.state().path("revealing").asBoolean(), () -> room.message);
        room.execute("press", JSON.createObjectNode().put("id", "reveal_skip"));
    }

    @Test void cancelLeavesTheNoticePendingAndContinueCoversConsecutiveDrawsAcrossRestart() throws Exception {
        requestDraw(1);
        assertUsageNotice();
        click("approval_cancel");
        assertFalse(room.approval.showing());
        assertFalse(StudioUsageNotice.known(room.profile));
        assertNull(room.drawWait);
        assertTrue(calls.isEmpty());
        assertTrue(room.notebook.topics().batches().isEmpty());
        room.close();

        openRoom();
        completeDraw(1, new Reply(1, 1));
        completeDraw(10, new Reply(2, 3));
        assertEquals(2, calls.size());
        assertEquals(3, room.notebook.topics().cards().size());
        room.close();

        openRoom();
        assertTrue(StudioUsageNotice.known(room.profile));
        completeDraw(1, new Reply(4, 4));
        assertEquals(3, calls.size());
        assertEquals(3, calls.stream().map(Request::clientId).distinct().count());
        assertEquals(3, room.notebook.topics().batches().size());
        assertEquals(4, room.notebook.topics().cards().size());
    }

    @Test void changingAccountsRequiresOnlyTheSeparateTopicHistoryDecision() throws Exception {
        completeDraw(1, new Reply(1, 1));
        var bindings = room.profile.resolve("send-accounts.json");
        assertEquals(owner.toString(), JSON.readTree(Files.readString(bindings)).required("topics").textValue());

        var next = room.advisor.addAccount("第二个合成抽卡账号");
        room.advisor.moveAccount(next, 0);
        login(next);
        var reply = new Reply(2, 2);
        replies.add(reply);
        requestDraw(1);
        assertTrue(StudioUsageNotice.known(room.profile));
        assertTrue(room.approval.showing());
        assertNull(room.drawWait);
        assertEquals(1, calls.size());
        click("approval_confirm");
        assertFalse(room.approval.showing());
        await(() -> calls.size() == 2);
        assertNotEquals(calls.getFirst().auth(), calls.getLast().auth());
        assertEquals("Bearer synthetic-" + next, calls.getLast().auth());
        assertEquals(next.toString(), JSON.readTree(Files.readString(bindings)).required("topics").textValue());
        reply.first.complete(null);
        reply.second.complete(null);
        finish(reply, Ending.COMPLETE);
        assertEquals(2, room.notebook.topics().cards().size());
        assertEquals(2, calls.size());
    }

    @ParameterizedTest
    @CsvSource({"1, 2, 2", "1, 3, 3", "10, 8, 8", "10, 12, 12"})
    void oneSearchRevealsTheActualReviewAndRestartOnlyReplaysIt(int target, int candidates, int accepted)
            throws Exception {
        completeDraw(target, new Reply(1, candidates));
        var batch = room.notebook.topics().latestReveal().orElseThrow();
        assertEquals(target, batch.target());
        assertEquals(candidates, batch.registered());
        assertEquals(accepted, batch.cards().size());
        assertEquals(IntStream.rangeClosed(1, accepted).mapToObj(n -> "Paths of length " + n).toList(),
                batch.cards().stream().map(Card::title).toList());
        assertEquals(Math.max(0, target - accepted), batch.deficit());
        assertEquals(accepted, room.state().path("cards").asInt());
        assertEquals(1, calls.size());
        room.close();

        openRoom();
        var pool = room.notebook.topics();
        assertNull(room.drawWait);
        assertFalse(room.state().path("revealing").asBoolean());
        assertEquals(batch, pool.latestReveal().orElseThrow());
        assertEquals(batch.cards(), pool.cards());
        assertEquals(1, pool.batches().size());
        room.execute("press", JSON.createObjectNode().put("id", "reveal_replay"));
        assertTrue(room.state().path("revealing").asBoolean());
        room.execute("press", JSON.createObjectNode().put("id", "reveal_skip"));
        assertEquals(1, calls.size());
    }

    @Test void emptySingleDrawStopsWithoutRetryingOrRevealingThePreviousCards() throws Exception {
        completeDraw(1, new Reply(1, 2));
        var previous = room.notebook.topics().latestReveal().orElseThrow();
        var empty = new Reply(1, 0);
        var requestId = confirmDraw(1, empty);
        empty.first.complete(null);
        empty.second.complete(null);
        finish(empty, Ending.COMPLETE);
        assertEquals(2, calls.size());
        assertTrue(room.message.contains("收录 0 张"), () -> room.message);
        assertFalse(room.state().path("revealing").asBoolean());
        var latest = room.notebook.topics().batches().getLast();
        assertEquals(requestId, latest.id());
        assertNotEquals(previous.id(), latest.id());
        assertEquals(1, latest.target());
        assertEquals(0, latest.registered());
        assertTrue(latest.cards().isEmpty());
        room.close();

        openRoom();
        var pool = room.notebook.topics();
        assertEquals(List.of(previous, latest), pool.batches());
        assertEquals(previous.cards(), pool.cards());
        assertTrue(pool.latestReveal().isEmpty());
        room.execute("press", JSON.createObjectNode().put("id", "reveal_replay"));
        assertFalse(room.state().path("revealing").asBoolean());
        assertNull(room.drawWait);
        assertEquals(2, calls.size());
    }

    private Batch confirmRecheck(Reply reply) throws Exception {
        // Import the old, unreserved format. A fresh search no longer creates pending cards.
        var original = room.notebook.topics().accept(1, FOCUS, List.of(),
                topics(1, 1).replace("\"clear\"", "\"uncertain\""));
        room.close();
        openRoom();
        assertEquals(1, original.pendingCount());
        room.execute("press", JSON.createObjectNode().put("id", "deck_tab_pending"));
        room.execute("press", JSON.createObjectNode().put("id", "deck_row_0"));
        assertNull(control("discard_rescue"));
        click("topic_recheck");
        assertUsageNotice();
        replies.add(reply);
        click("approval_confirm");
        assertTrue(room.drawWait.rechecking());
        await(() -> calls.size() == 1);
        assertNotEquals(original.id(), calls.getLast().clientId());
        assertTrue(room.drawStatus().contains("复核原题"), room::drawStatus);
        return original;
    }

    @ParameterizedTest @EnumSource(value = Ending.class, names = {"COMPLETE", "CANCEL", "DONE_ONLY"})
    void emptyOrInterruptedRecheckKeepsTheOriginalPendingAcrossRestart(Ending ending) throws Exception {
        var reply = new Reply(1, 0);
        var original = confirmRecheck(reply);
        click("draw_background");
        reply.first.complete(null);
        await(() -> room.drawStatus().contains("接收公开正文"));
        String status = room.drawStatus();
        assertTrue(status.endsWith(" · 请求 " + calls.getLast().clientId()), status);
        click("draw_view");
        reply.second.complete(null);
        finish(reply, ending);
        String message = room.message;
        assertFalse(room.state().path("revealing").asBoolean(), message);
        room.close();

        openRoom();
        assertEquals(List.of(original), room.notebook.topics().batches());
        assertEquals(original.discards(), room.notebook.topics().discards());
        room.execute("press", JSON.createObjectNode().put("id", "deck_tab_pending"));
        room.execute("press", JSON.createObjectNode().put("id", "deck_row_0"));
        assertEquals("待核", room.state().path("badge").asText());
        assertNotNull(control("topic_recheck"));
        assertNull(control("discard_rescue"));
        assertEquals(1, calls.size());
        assertTrue(status.contains("复核原题"), status);
        assertTrue(message.contains("待核"), message);
    }

    @Test void verifiedDuplicateOffersOnlyLocalRecoveryAndPreservesThePendingReveal() throws Exception {
        var reply = new Reply(topics(1, 1).replace("\"clear\"", "\"duplicate\"")
                .replace("第 1 页只给出路径的定义。", "第 2 页定理一已给出顶点数公式。")
                .replace("需复核", "前作已覆盖原题。"));
        var original = confirmRecheck(reply);
        click("draw_background");
        reply.first.complete(null);
        reply.second.complete(null);
        finish(reply, Ending.COMPLETE);
        assertTrue(room.drawStatus().contains("原题复核完成"), room::drawStatus);
        click("draw_view");
        room.execute("press", JSON.createObjectNode().put("id", "reveal_skip"));
        room.close();

        openRoom();
        var pool = room.notebook.topics();
        var verified = pool.latestReveal().orElseThrow();
        assertEquals(List.of(original, verified), pool.batches());
        assertEquals(1, verified.rejectedCount());
        assertEquals(original.discards().getFirst().id(), verified.discards().getFirst().id());
        room.execute("press", JSON.createObjectNode().put("id", "deck_tab_f"));
        room.execute("press", JSON.createObjectNode().put("id", "deck_row_0"));
        assertEquals("F", room.state().path("badge").asText());
        assertNull(control("topic_recheck"));
        room.execute("press", JSON.createObjectNode().put("id", "card_detail"));
        assertNull(control("topic_recheck"));
        room.execute("press", JSON.createObjectNode().put("id", "discard_rescue"));
        assertEquals(verified.discards(), pool.cards());
        assertEquals(List.of(original, verified), pool.batches());
        assertEquals(1, calls.size());
    }

    private void reconnect(Reply lost, Reply resumed, int[] empty) throws InterruptedException {
        reconnect(lost, resumed, empty, Ending.EOF);
    }

    private void reconnect(Reply lost, Reply resumed, int[] empty, Ending ending) throws InterruptedException {
        var original = calls.getLast();
        var panel = room.drawWait;
        replies.add(resumed);
        lost.finish.complete(ending);
        await(() -> calls.size() >= replies.size() || !room.researchInProgress());
        assertEquals(replies.size(), calls.size(), () -> room.message);
        assertSame(panel, room.drawWait);
        assertTrue(panel.observing());
        await(() -> control("draw_text") == null && !Arrays.equals(empty, transcript()));
        assertNull(control("draw_events"), "Only the timeline is available while awaiting a new answer");
        var next = calls.getLast();
        assertEquals(original.clientId(), next.clientId());
        assertEquals(original.auth(), next.auth());
        assertEquals(original.path(), next.path());
        assertEquals(original.body().required("model"), next.body().required("model"));
        assertEquals(original.body().required("reasoning"), next.body().required("reasoning"));
        assertEquals(original.body().required("tools"), next.body().required("tools"));
        assertEquals("required", next.body().path("tool_choice").textValue());
        var input = next.body().path("input");
        assertEquals(original.body().at("/input/0"), input.get(0));
        if (lost.text.isEmpty()) {
            assertEquals(original.body().path("input"), input);
        } else {
            assertEquals(3, input.size());
            assertEquals("assistant", input.at("/1/role").textValue());
            assertEquals(lost.text, input.at("/1/content").textValue());
            assertEquals("user", input.at("/2/role").textValue());
            assertTrue(input.at("/2/content").asText().contains("继续"));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void oneDrawRecoversBeforeOrAfterPreviewAndSettlesOnlyTheCompleteAnswer(boolean preview) throws Exception {
        var lost = preview ? new Reply(101, 102) : new Reply("", Stream.TRUNCATED);
        recoverSingleDraw(lost, Ending.EOF);
    }

    @ParameterizedTest @EnumSource(value = Ending.class, names = {"SERVICE_ERROR", "UNKNOWN_FAILURE", "STATUSLESS_NOTICE"})
    void singleDrawContinuesAfterAnInStreamFailureAndReopensWithOnlyTheFinalBatch(Ending ending) throws Exception {
        var lost = new Reply(topics(101, 102), ending == Ending.UNKNOWN_FAILURE ? Stream.NORMAL : Stream.TRUNCATED);
        recoverSingleDraw(lost, ending);
        assertFalse(calls.getLast().body().toString().contains("fixture_private_failure"));
        assertFalse(room.state().toString().contains("fixture_private_failure"));
        var batch = room.notebook.topics().latestReveal().orElseThrow();
        room.close();
        openRoom();
        assertEquals(List.of(batch), room.notebook.topics().batches());
        assertEquals(batch.cards(), room.notebook.topics().cards());
        assertEquals(2, calls.size());
    }

    private void recoverSingleDraw(Reply lost, Ending ending) throws Exception {
        var id = confirmDraw(1, lost);
        click("draw_live");
        var empty = transcript();
        if (!lost.text.isEmpty()) streamText(lost, empty);
        var resumed = new Reply(1, 1);
        reconnect(lost, resumed, empty, ending);
        assertFalse(room.approval.showing());
        var pool = room.notebook.topics();
        assertTrue(pool.batches().isEmpty());
        assertTrue(pool.cards().isEmpty());
        resumed.first.complete(null);
        await(() -> control("draw_text") != null);
        resumed.second.complete(null);
        finish(resumed, Ending.COMPLETE);
        assertTrue(room.state().path("revealing").asBoolean(), () -> room.message);
        room.execute("press", JSON.createObjectNode().put("id", "reveal_skip"));
        assertEquals(2, calls.size());
        var batch = pool.latestReveal().orElseThrow();
        assertEquals(List.of(batch), pool.batches());
        assertEquals(id, batch.id());
        assertEquals(1, batch.target());
        assertEquals(1, batch.registered());
        assertEquals(List.of("Paths of length 1"), pool.cards().stream().map(Card::title).toList());
    }

    @Test void aLongInterruptedDraftAndUnfinishedCallGiveWayToExactlyOneCorrectedReplay() throws Exception {
        String rows = String.join("\n", IntStream.range(1, 17).mapToObj(i -> "断点前的公开行 " + i).toList()) + "\n";
        String prefix = topics(101, 101).split("How many vertices")[0];
        var lost = new Reply(prefix + "\n" + rows + "How many vertices?\n" + "未完成的公开草稿\n".repeat(10_000)
                + rows, Stream.INTERRUPTED_CALL);
        var id = confirmDraw(1, lost);
        click("draw_live");
        var empty = transcript();
        byte[] privateScreen = room.screenshot();
        lost.first.complete(null);
        await(() -> control("draw_text") != null);
        click("draw_text");
        var reference = transcript();
        lost.second.complete(null);
        // The numbered rows occur at both ends. The search event belongs to the timeline only.
        await(() -> room.drawWait.stage().equals("网页检索工具正在工作") && Arrays.equals(reference, transcript()));
        click("draw_events");
        assertFalse(Arrays.equals(reference, transcript()));
        assertFalse(room.state().toString().contains("fixture_"));
        assertArrayEquals(privateScreen, room.screenshot());
        room.chatWheel(1);
        var anchor = transcript();
        assertFalse(Arrays.equals(reference, anchor));
        click("draw_background");
        click("chat");
        click("chat_close");
        click("draw_view");
        assertArrayEquals(anchor, transcript());
        assertNotNull(control("draw_latest"));

        // Significant JSON stays short. Whitespace alone makes the final replay span many UI ticks.
        String corrected = topics(1, 1).replace(",\"field\":", ",\n" + " \n".repeat(36_000) + "\"field\":");
        var resumed = new Reply(corrected);
        reconnect(lost, resumed, empty);
        assertNotNull(control("draw_latest"));
        var interrupted = transcript();
        assertFalse(Arrays.equals(anchor, interrupted), "Interrupted paragraphs are marked in a different color");
        assertFalse(calls.getLast().body().toString().contains("fixture_"));
        assertTrue(room.notebook.topics().batches().isEmpty());
        resumed.first.complete(null);
        await(() -> control("draw_text") != null);
        assertArrayEquals(interrupted, transcript(), "New text must not move the earlier reading position");
        click("draw_latest");
        assertFalse(Arrays.equals(interrupted, transcript()));
        assertNull(control("draw_latest"));
        resumed.second.complete(null);
        finish(resumed, Ending.COMPLETE);
        var batch = room.notebook.topics().latestReveal().orElseThrow();
        assertEquals(id, batch.id());
        assertEquals(List.of("Paths of length 1"), batch.cards().stream().map(Card::title).toList());
        room.execute("press", JSON.createObjectNode().put("id", "reveal_skip"));
        click("draw_transcript");
        assertNotNull(control("report_next"));
        String separator = "\n\n模型公开输出\n";
        int body = room.report.indexOf(separator);
        assertTrue(body > 0);
        var replay = room.report.substring(body + separator.length());
        int previous = replay.indexOf(lost.text);
        int boundary = replay.indexOf("【重连");
        int complete = replay.indexOf(corrected);
        assertTrue(replay.startsWith("【已中断") && previous > 0 && boundary >= previous + lost.text.length());
        assertTrue(complete > boundary);
        assertEquals(complete, replay.lastIndexOf(corrected));
        assertFalse(room.state().toString().contains("Paths of length 101"));
        for (String hidden : List.of("fixture_", "fc_unfinished", "call_hidden")) {
            assertFalse(room.report.contains(hidden));
            assertFalse(room.state().toString().contains(hidden));
        }
        assertArrayEquals(privateScreen, room.screenshot());
        assertEquals(2, calls.size());
    }

    @ParameterizedTest @EnumSource(value = Ending.class,
            names = {"ERROR_WITH_STATUS", "RATE_LIMIT", "CONFLICT", "COMPLETE", "NOTICE_THEN_COMPLETE", "DONE_ONLY"})
    void aLaterSocketCutCannotReopenAnErrorOrATerminalFrame(Ending ending) throws Exception {
        var reply = new Reply(topics(1, 1), Stream.TRUNCATED);
        var id = confirmDraw(1, reply);
        reply.first.complete(null);
        reply.second.complete(null);
        finish(reply, ending);
        assertEquals(1, calls.size());
        var pool = room.notebook.topics();
        boolean completed = ending == Ending.COMPLETE || ending == Ending.NOTICE_THEN_COMPLETE;
        assertEquals(completed, room.state().path("revealing").asBoolean(), () -> room.message);
        if (completed) {
            assertEquals(1, pool.batches().size());
            assertEquals(id, pool.latestReveal().orElseThrow().id());
            assertEquals(1, pool.cards().size());
        } else {
            assertTrue(pool.batches().isEmpty());
            assertTrue(pool.cards().isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void cancellingTheInitialOrResumedStreamLeavesTheNextTenIndependent(boolean afterDisconnect) throws Exception {
        completeDraw(10, new Reply(1, 8));
        var first = room.notebook.topics().latestReveal().orElseThrow();
        assertEquals(8, first.cards().size());

        // The next ten starts from scratch, even with the same focus and two missing from the last draw.
        var interrupted = new Reply(101, 110);
        var interruptedId = confirmDraw(10, interrupted);
        assertNotEquals(first.id(), interruptedId);
        click("draw_live");
        var empty = transcript();
        streamText(interrupted, empty);
        if (afterDisconnect) {
            var resumed = new Reply(121, 130);
            reconnect(interrupted, resumed, empty);
            streamText(resumed, empty);
            interrupted = resumed;
        }
        finish(interrupted, Ending.CANCEL);
        assertFalse(room.state().path("revealing").asBoolean(), () -> room.message);
        int sent = afterDisconnect ? 3 : 2;
        assertEquals(sent, calls.size());
        room.close();

        openRoom();
        var pool = room.notebook.topics();
        assertNull(room.drawWait);
        assertEquals(first, pool.latestReveal().orElseThrow());
        assertEquals(first.cards(), pool.cards());
        assertEquals(1, pool.batches().size());
        room.execute("press", JSON.createObjectNode().put("id", "deck_draw"));
        click("draw_10");
        assertTrue(room.formOpen());
        click("form_cancel");
        assertFalse(room.formOpen());
        assertFalse(room.approval.showing());
        assertNull(room.drawWait);
        assertEquals(sent, calls.size());

        var fresh = new Reply(11, 20);
        var freshId = confirmDraw(10, fresh);
        assertNotEquals(interruptedId, freshId);
        assertEquals(1, calls.getLast().body().path("input").size());
        var input = calls.getLast().body().at("/input/0/content").asText();
        assertTrue(input.contains("可能已送达"));
        assertFalse(input.contains("Paths of length 101"));
        assertFalse(input.contains("Paths of length 121"));
        click("draw_live");
        assertNull(control("draw_text"));
        assertNull(control("draw_latest"));
        streamText(fresh, empty);
        finish(fresh, Ending.COMPLETE);
        assertTrue(room.state().path("revealing").asBoolean(), () -> room.message);
        room.execute("press", JSON.createObjectNode().put("id", "reveal_skip"));
        assertEquals(sent + 1, calls.size());
        assertEquals(2, pool.batches().size());
        var latest = pool.latestReveal().orElseThrow();
        assertEquals(freshId, latest.id());
        assertNotEquals(first.id(), latest.id());
        assertEquals(10, latest.target());
        assertEquals(IntStream.rangeClosed(11, 20).mapToObj(n -> "Paths of length " + n).toList(),
                latest.cards().stream().map(Card::title).toList());
        assertEquals(18, pool.cards().size());
        assertEquals(18, pool.cards().stream().map(Card::id).distinct().count());
    }
}
