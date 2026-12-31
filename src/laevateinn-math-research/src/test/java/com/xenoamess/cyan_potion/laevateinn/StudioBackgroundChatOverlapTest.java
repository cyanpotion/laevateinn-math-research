package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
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

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_A;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

/** Return to a live single draw while the same sign-in is still streaming a chat reply. */
@Timeout(60)
final class StudioBackgroundChatOverlapTest {
    private static final String FOCUS = "立方图的独立集";
    private static final String TITLE = "Independent sets in the cube";
    private static final String SOURCE = "https://example.invalid/cube";
    private static final String DRAW = """
            {"cutoff":"2026-01-01","candidates":[{"title":"%s","field":"图论",
             "question":"How many independent sets does the cube graph have?",
             "source":"%s","evidence":"第 2 节","overlap":"clear",
             "confidence":"中","decision":"未入选","reason":"需复核","condition":"核对推广",
             "points":[4,4,4,4,4,4,4,4]}]}
            """.formatted(TITLE, SOURCE);
    private static final String DRAW_PREFIX = DRAW.substring(0, DRAW.indexOf("\"question\""));
    private static final String QUESTION = "五边形有几条边？";
    private static final String PREFIX = "五边形";
    private static final String ANSWER = PREFIX + "有五条边。";
    private static final String DRAFT = "下一问再讨论六边形。";
    private enum First { CHAT, DRAW }
    private record Call(String authorization, JsonNode body) { }

    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Void> startDraw = new CompletableFuture<>();
    private final CompletableFuture<Void> finishDraw = new CompletableFuture<>();
    private final CompletableFuture<Void> finishChat = new CompletableFuture<>();
    private HttpServer server;
    private ResearchSession room;

    @AfterEach void close() {
        startDraw.complete(null);
        finishChat.complete(null);
        finishDraw.complete(null);
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private static void delta(HttpExchange exchange, String text) throws IOException {
        var event = JSON.createObjectNode().put("type", "response.output_text.delta").put("delta", text);
        exchange.getResponseBody().write(("data: " + event + "\n\n").getBytes(UTF_8));
        exchange.getResponseBody().flush();
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            var request = JSON.readTree(exchange.getRequestBody());
            calls.add(new Call(exchange.getRequestHeaders().getFirst("Authorization"), request));
            // Both requests offer web search. Only the draw carries the selected research topic.
            boolean draw = request.at("/input/0/content").asText().contains(FOCUS);
            String text = draw ? DRAW : ANSWER;
            int split = draw ? DRAW_PREFIX.length() : PREFIX.length();
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            if (draw) startDraw.orTimeout(30, TimeUnit.SECONDS).join();
            delta(exchange, text.substring(0, split));
            (draw ? finishDraw : finishChat).orTimeout(30, TimeUnit.SECONDS).join();
            delta(exchange, text.substring(split));
            var done = JSON.createObjectNode().put("type", "response.completed");
            var output = done.putObject("response").put("status", "completed").putArray("output");
            if (draw) output.addObject().put("type", "web_search_call").put("status", "completed")
                    .putObject("action").put("type", "search").putArray("sources")
                    .addObject().put("type", "url").put("url", SOURCE);
            if (draw) output.addObject().put("type", "web_search_call").put("status", "completed")
                    .putObject("action").put("type", "open_page").put("url", SOURCE);
            output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                    .putArray("content").addObject().put("type", "output_text").put("text", text);
            exchange.getResponseBody().write(("data: " + done + "\n\n").getBytes(UTF_8));
        }
    }

    private JsonNode control(String id) {
        return room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElse(null);
    }

    private void click(String id) {
        var button = control(id);
        assertNotNull(button, () -> id + " " + room.screen + " " + room.message);
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), () -> id + " " + room.message);
        room.tick();
    }

    private void await(BooleanSupplier ready) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        do {
            room.tick();
            if (ready.getAsBoolean()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < until);
        fail("Calls " + calls.size() + " " + room.drawStatus() + " " + room.chat.hint + " " + room.message);
    }

    private static int[] transcript(BufferedImage frame) {
        // Only the first three lines, clear of the elapsed time and activity indicator.
        return frame.getRGB(98, 261, 708, 90, null, 0, 708);
    }

    private int[] transcript() {
        return transcript(room.render());
    }

    private int[] expectedBody() throws IOException {
        // Replay just the known first delta, independent of the live stream and its service events.
        var replay = new StudioDrawWait(1, System.nanoTime());
        replay.press("draw_live");
        replay.append(DRAW_PREFIX);
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            canvas.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            canvas.g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            replay.paint(canvas, room, System.nanoTime());
            return transcript(canvas.frame);
        } finally {
            canvas.g.dispose();
        }
    }

    private int[] drawBody() {
        click("draw_text");
        var body = transcript();
        click("draw_events");
        return body;
    }

    private UUID openRoom(Path home) throws Exception {
        var profile = home.resolve("player");
        var rules = home.resolve("math_research_public");
        Files.createDirectories(rules.resolve("analysis"));
        var scorer = "analysis/review_topics.py";
        Files.copy(Path.of("math_research_public", scorer), rules.resolve(scorer));
        Files.writeString(rules.resolve("draw.md"), "Check one synthetic graph question.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"0":["draw.md","analysis/review_topics.py"]}}
                """);
        StudioSchedule.INITIAL.save(profile, new StudioSchedule(1, 1).template());
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Thread::startVirtualThread);
        server.createContext("/v1/responses", this::respond);
        server.start();
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.execution.saveAll(StudioExecution.Mode.DIRECT);
        room.accounts.refresh.close();
        room.nativeEditor();
        var owner = advisor.addAccount("合成账号");
        advisor.login(owner);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));

        return owner;
    }

    @ParameterizedTest @EnumSource(First.class)
    void returnToTheLiveDrawBeforeEitherStreamCompletes(First first, @TempDir Path home) throws Exception {
        var owner = openRoom(home);
        click("pool");
        click("deck_draw");
        click("draw_1");
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText(FOCUS);
        click("form_confirm");
        assertTrue(calls.isEmpty());
        assertNull(control("approval_next"));
        click("approval_confirm");
        click("draw_live");
        var waiting = room.drawWait;
        assertNotNull(waiting);
        await(() -> !calls.isEmpty());
        assertNull(control("draw_text"));
        startDraw.complete(null);
        // Service events can repaint the timeline before the first nonblank answer delta.
        await(() -> control("draw_text") != null);
        assertEquals(1, calls.size());
        assertEquals("web_search", calls.getFirst().body().at("/tools/0/type").asText());
        assertTrue(calls.getFirst().body().at("/input/0/content").asText().contains(FOCUS));
        var body = expectedBody();
        assertArrayEquals(body, drawBody());
        var prefix = transcript();
        assertFalse(Arrays.equals(body, prefix));
        click("draw_background");
        click("chat");
        assertTrue(room.state().required("chatAutoSearch").asBoolean());
        room.chatText(QUESTION);
        click("chat_send");
        assertFalse(room.approval.showing());
        await(() -> PREFIX.contentEquals(room.chat.partial));
        assertEquals(2, calls.size());
        for (var call : calls) assertEquals("Bearer synthetic-" + owner, call.authorization());
        assertEquals(QUESTION, calls.getLast().body().at("/input/0/content").asText());
        assertEquals("web_search", calls.getLast().body().at("/tools/0/type").asText());
        assertFalse(calls.getLast().body().toString().contains(FOCUS));
        room.chatText(DRAFT);
        click("chat_close");
        assertFalse(room.chatOpen());
        assertTrue(room.chat.busy());
        click("draw_view");
        assertTrue(room.drawVisible());
        assertSame(waiting, room.drawWait);
        assertTrue(waiting.observing());
        assertArrayEquals(prefix, transcript());
        assertArrayEquals(body, drawBody());
        assertArrayEquals(prefix, transcript());

        var history = List.of(new Turn(QUESTION, ANSWER));
        if (first == First.CHAT) {
            finishChat.complete(null);
            await(() -> !room.chat.busy());
            assertEquals(history, room.chat.dialogue.turns());
            assertTrue(room.drawVisible());
            assertSame(waiting, room.drawWait);
            assertArrayEquals(prefix, transcript());
            finishDraw.complete(null);
        } else {
            finishDraw.complete(null);
            await(() -> !room.drawing());
            assertTrue(room.state().path("revealing").asBoolean(), () -> room.message);
            assertTrue(room.chat.busy());
            assertEquals(PREFIX, room.chat.partial.toString());
            finishChat.complete(null);
        }
        await(() -> !room.drawing() && !room.chat.busy());
        assertFalse(room.chatOpen());
        assertTrue(room.state().path("revealing").asBoolean(), () -> room.message);
        click("reveal_skip");
        var cards = room.notebook.topics().cards();
        assertEquals(1, cards.size());
        assertEquals(TITLE, cards.getFirst().title());
        click("draw_transcript");
        assertTrue(room.report.contains(DRAW.strip()));
        assertEquals(room.report.indexOf(DRAW_PREFIX), room.report.lastIndexOf(DRAW_PREFIX));
        assertFalse(room.report.contains(PREFIX));
        click("report_close");
        click("chat");
        assertEquals(history, room.chat.dialogue.turns());
        assertEquals(history, room.chat.dialogue.context());
        assertFalse(room.chat.dialogue.searched(0));
        assertTrue(room.chat.dialogue.sources(0).isEmpty());
        assertEquals(DRAFT, room.chat.input.text());
        assertEquals(2, calls.size());
    }
}
