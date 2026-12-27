package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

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
    private enum Ending { COMPLETE, CANCEL, EOF }
    private enum FinishesFirst { CHAT, DRAW }
    private record Request(String path, String auth, JsonNode body) { }
    private record Reply(String text, CompletableFuture<Void> first, CompletableFuture<Void> second,
                         CompletableFuture<Boolean> finish) {
        Reply(int from, int to) { this(topics(from, to)); }
        Reply(String text) {
            this(text, new CompletableFuture<>(), new CompletableFuture<>(), new CompletableFuture<>());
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
        advisor.login(owner);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
        room.execute("press", JSON.createObjectNode().put("id", "pool"));
    }

    @AfterEach void close() {
        for (var reply : replies) {
            reply.first.complete(null);
            reply.second.complete(null);
            reply.finish.complete(false);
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
            var request = new Request(exchange.getRequestURI().getPath(), exchange.getRequestHeaders().getFirst("Authorization"),
                    JSON.readTree(exchange.getRequestBody()));
            int index;
            synchronized (calls) {
                index = calls.size();
                calls.add(request);
            }
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            if (index >= replies.size()) return;
            var reply = replies.get(index);
            boolean draw = request.body().path("tool_choice").asText().equals("required");
            String text = reply.text;
            int split = draw ? text.indexOf("How many vertices") : -1;
            if (split < 0) split = text.length() / 2;
            reply.first.orTimeout(30, TimeUnit.SECONDS).join();
            event(exchange, JSON.createObjectNode().put("type", "response.output_text.delta")
                    .put("delta", text.substring(0, split)));
            reply.second.orTimeout(30, TimeUnit.SECONDS).join();
            event(exchange, JSON.createObjectNode().put("type", "response.output_text.delta")
                    .put("delta", text.substring(split)));
            if (!reply.finish.orTimeout(30, TimeUnit.SECONDS).join()) return;
            var done = JSON.createObjectNode().put("type", "response.completed");
            var output = done.putObject("response").put("status", "completed").putArray("output");
            if (draw) output.addObject().put("type", "web_search_call").put("status", "completed")
                    .putObject("action").put("type", "search").putArray("sources")
                    .addObject().put("type", "url").put("url", SOURCE);
            output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                    .putArray("content").addObject().put("type", "output_text").put("text", text);
            event(exchange, done);
        }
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
        // The first three lines exclude both the timer and the changing connection hint in the middle.
        return room.render().getRGB(98, 261, 708, 90, null, 0, 708);
    }

    private int[] streamText(Reply reply, int[] before) throws InterruptedException {
        reply.first.complete(null);
        await(() -> !Arrays.equals(before, transcript()));
        var prefix = transcript();
        reply.second.complete(null);
        await(() -> !Arrays.equals(prefix, transcript()));
        return transcript();
    }

    private void finish(Reply reply, Ending ending) throws InterruptedException {
        if (ending == Ending.CANCEL) click("cancel");
        else reply.finish.complete(ending == Ending.COMPLETE);
        await(() -> !room.researchInProgress());
        reply.finish.complete(false);
        room.tick();
        assertNull(room.drawWait);
    }

    private void preview(int target) {
        click("draw_" + target);
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText(FOCUS);
        click("form_confirm");
        assertTrue(room.approval.showing(), () -> room.message);
        assertNull(room.drawWait);
    }

    @ParameterizedTest @EnumSource(Ending.class)
    void switchingViewsNeverResendsAndOnlyCompletionRevealsCards(Ending ending) throws Exception {
        var reply = new Reply(1, 10);
        replies.add(reply);
        preview(10);
        assertTrue(calls.isEmpty());
        room.nativeCapture(() -> fail("A draw must not expose the native framebuffer"));
        mask = room.screenshot();
        assertTrue(mask.length > 0);
        click("approval_confirm");
        await(() -> !calls.isEmpty());
        var request = calls.getFirst();
        assertEquals("/v1/responses", request.path());
        assertEquals("Bearer synthetic-" + owner, request.auth());
        assertEquals("required", request.body().path("tool_choice").textValue());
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

        preview(10);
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
        assertTrue(room.chat.busy(), () -> room.chat.hint);
        await(() -> calls.size() == 2);
        var request = calls.getLast();
        assertEquals("/v1/responses", request.path());
        assertEquals("Bearer synthetic-" + owner, request.auth());
        assertEquals(question, request.body().at("/input/0/content").textValue());
        assertFalse(request.body().has("tools"));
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
            chat.finish.complete(true);
            await(() -> !room.chat.busy());
            assertEquals(history, room.chat.dialogue.turns());
            assertSame(waiting, room.drawWait);
            assertTrue(room.notebook.topics().cards().isEmpty());
            draw.finish.complete(true);
        } else {
            draw.finish.complete(true);
            await(() -> room.drawWait == null);
            assertTrue(room.chatOpen());
            assertTrue(room.chat.busy());
            assertEquals(chat.text, room.chat.partial.toString());
            assertEquals(draft, room.chat.input.text());
            assertNotNull(control("chat_stop"));
            chat.finish.complete(true);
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
        preview(target);
        assertEquals(previous, calls.size());
        click("approval_confirm");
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
        return UUID.fromString(context.path("requestId").asText()).toString();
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

    @ParameterizedTest @EnumSource(value = Ending.class, names = { "CANCEL", "EOF" })
    void interruptedTenNeverResendsAndTheNextApprovalStartsAFreshTen(Ending ending) throws Exception {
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
        finish(interrupted, ending);
        assertFalse(room.state().path("revealing").asBoolean(), () -> room.message);
        assertEquals(2, calls.size());
        room.close();

        openRoom();
        var pool = room.notebook.topics();
        assertNull(room.drawWait);
        assertEquals(first, pool.latestReveal().orElseThrow());
        assertEquals(first.cards(), pool.cards());
        assertEquals(1, pool.batches().size());
        preview(10);
        click("approval_cancel");
        assertEquals(2, calls.size());

        var fresh = new Reply(11, 20);
        var freshId = confirmDraw(10, fresh);
        assertNotEquals(interruptedId, freshId);
        var input = calls.getLast().body().at("/input/0/content").asText();
        assertTrue(input.contains("可能已送达"));
        assertFalse(input.contains("Paths of length 101"));
        click("draw_live");
        assertArrayEquals(empty, transcript());
        streamText(fresh, empty);
        finish(fresh, Ending.COMPLETE);
        assertTrue(room.state().path("revealing").asBoolean(), () -> room.message);
        room.execute("press", JSON.createObjectNode().put("id", "reveal_skip"));
        assertEquals(3, calls.size());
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
