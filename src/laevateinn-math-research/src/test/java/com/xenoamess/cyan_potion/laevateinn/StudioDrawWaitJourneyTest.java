package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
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
    private record Request(String path, String auth, JsonNode body) { }
    private record Reply(String text, CompletableFuture<Void> first, CompletableFuture<Void> second,
                         CompletableFuture<Boolean> finish) {
        Reply(int from, int to) {
            this(topics(from, to), new CompletableFuture<>(), new CompletableFuture<>(), new CompletableFuture<>());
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
        Files.writeString(rules.resolve("draw.md"), "Check ten synthetic path questions.");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::respond);
        server.start();
        StudioSchedule.INITIAL.save(home.resolve("player"), new StudioSchedule(1, 2).template());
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
            calls.add(new Request(exchange.getRequestURI().getPath(), exchange.getRequestHeaders().getFirst("Authorization"),
                    JSON.readTree(exchange.getRequestBody())));
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            if (calls.size() > replies.size()) return;
            var reply = replies.get(calls.size() - 1);
            String text = reply.text;
            int split = text.indexOf("How many vertices");
            reply.first.orTimeout(30, TimeUnit.SECONDS).join();
            event(exchange, JSON.createObjectNode().put("type", "response.output_text.delta")
                    .put("delta", text.substring(0, split)));
            reply.second.orTimeout(30, TimeUnit.SECONDS).join();
            event(exchange, JSON.createObjectNode().put("type", "response.output_text.delta")
                    .put("delta", text.substring(split)));
            if (!reply.finish.orTimeout(30, TimeUnit.SECONDS).join()) return;
            var done = JSON.createObjectNode().put("type", "response.completed");
            var output = done.putObject("response").put("status", "completed").putArray("output");
            output.addObject().put("type", "web_search_call").put("status", "completed")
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
        // Only the streamed text region, away from the timer, the controls and the animation.
        return room.render().getRGB(98, 261, 708, 286, null, 0, 708);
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

    private void preview() {
        click("draw_10");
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
        preview();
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

    private static void assertDeficitOnly(Request request, List<Card> reviewed) throws IOException {
        var text = request.body().at("/input/0/content").asText();
        assertTrue(text.contains("已收录 6 张，缺额 4 张"));
        assertTrue(text.contains("检索，目标 4 张"));
        var context = JSON.readTree(text.lines().toList().getLast());
        assertEquals(FOCUS, context.path("focus").textValue());
        assertEquals(reviewed.stream().map(Card::title).toList(),
                context.path("taken").valueStream().map(JsonNode::textValue).toList());
    }

    @ParameterizedTest @EnumSource(value = Ending.class, names = { "CANCEL", "EOF" })
    void restartingAfterAnInterruptedRefillRequiresConsentForOnlyTheMissingCards(Ending ending) throws Exception {
        var initial = new Reply(1, 6);
        var interrupted = new Reply(101, 104);
        var resumed = new Reply(7, 10);
        replies.addAll(List.of(initial, interrupted, resumed));
        preview();
        assertTrue(calls.isEmpty());
        click("approval_confirm");
        await(() -> calls.size() == 1);
        click("draw_live");
        var empty = transcript();
        var reviewed = streamText(initial, empty);
        initial.finish.complete(true);
        await(() -> calls.size() == 2);
        var partial = room.notebook.topics().latestReveal().orElseThrow();
        assertEquals(6, partial.cards().size());
        assertEquals(4, partial.deficit());
        assertDeficitOnly(calls.getLast(), partial.cards());

        // Even well-formed text from the interrupted search is not a completed review.
        streamText(interrupted, reviewed);
        finish(interrupted, ending);
        assertTrue(room.state().path("revealing").asBoolean(), () -> room.message);
        assertEquals(2, calls.size());
        room.close();

        openRoom();
        var pool = room.notebook.topics();
        assertEquals(partial, pool.latestReveal().orElseThrow());
        assertEquals(6, pool.cards().size());
        assertEquals(1, pool.batches().size());
        assertNull(room.drawWait);
        preview();
        click("approval_cancel");
        assertEquals(2, calls.size());
        preview();
        assertEquals(2, calls.size());
        click("approval_confirm");
        await(() -> calls.size() == 3);
        var request = calls.getLast();
        assertEquals("Bearer synthetic-" + owner, request.auth());
        assertDeficitOnly(request, partial.cards());
        var text = request.body().at("/input/0/content").asText();
        assertTrue(text.contains("第 2 组，第 1 次"));
        assertTrue(text.contains("上次请求未取得完整审核记录"));
        assertFalse(request.body().toString().contains("Paths of length 101"));
        click("draw_live");
        assertArrayEquals(empty, transcript());
        streamText(resumed, empty);
        finish(resumed, Ending.COMPLETE);

        assertTrue(room.state().path("revealing").asBoolean(), () -> room.message);
        room.execute("press", JSON.createObjectNode().put("id", "reveal_skip"));
        assertEquals(3, calls.size());
        assertEquals(2, pool.batches().size());
        assertEquals(4, pool.batches().getLast().target());
        var complete = pool.latestReveal().orElseThrow();
        assertEquals(partial.id(), complete.id());
        assertEquals(0, complete.deficit());
        assertEquals(partial.cards(), complete.cards().subList(0, 6));
        assertEquals(IntStream.rangeClosed(1, 10).mapToObj(n -> "Paths of length " + n).toList(),
                complete.cards().stream().map(Card::title).toList());
        assertEquals(10, pool.cards().size());
        assertEquals(10, pool.cards().stream().map(Card::id).distinct().count());
    }
}
