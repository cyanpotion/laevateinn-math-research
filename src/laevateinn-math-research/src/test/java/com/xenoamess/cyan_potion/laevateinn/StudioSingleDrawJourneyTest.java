package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_A;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

/** A single approved search, one streamed candidate and an offline replay of the same card. */
@Timeout(60)
final class StudioSingleDrawJourneyTest {
    private static final String FOCUS = "立方图的独立集";
    private static final String TITLE = "Independent sets in the cube";
    private static final String SOURCE = "https://example.invalid/cube";
    private static final String ANSWER = """
            {"cutoff":"2026-01-01","candidates":[{"title":"%s",
            "question":"How many independent sets does the cube graph have?",
            "field":"图论","source":"%s","overlap":"clear","evidence":"第 2 页给出立方图的定义。",
            "confidence":"中","decision":"未入选","reason":"需复核","condition":"核对推广",
            "points":[4,4,4,4,4,4,4,4]}]}
            """.formatted(TITLE, SOURCE).strip();
    private final List<JsonNode> calls = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Void> first = new CompletableFuture<>();
    private final CompletableFuture<Void> second = new CompletableFuture<>();
    private final CompletableFuture<Boolean> finish = new CompletableFuture<>();
    @TempDir Path home;
    private String answer = ANSWER;
    private ResearchSession room;
    private HttpServer server;

    private void openPool() throws IOException {
        var profile = home.resolve("player");
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        room.nativeEditor();
        press("pool");
    }

    @AfterEach void close() {
        first.complete(null);
        second.complete(null);
        finish.complete(false);
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private static void event(HttpExchange exchange, ObjectNode data) throws IOException {
        var output = exchange.getResponseBody();
        output.write(("data: " + data + "\n\n").getBytes(UTF_8));
        output.flush();
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            var request = JSON.readTree(exchange.getRequestBody());
            calls.add(request);
            String input = request.at("/input/0/content").asText();
            if (calls.size() != 1 || !"POST".equals(exchange.getRequestMethod())
                    || !exchange.getRequestURI().getPath().equals("/v1/responses")
                    || !input.contains("目标 1 张") || !input.contains("缺额 1 张")) {
                exchange.sendResponseHeaders(409, -1);
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            int split = answer.indexOf("\"question\"");
            first.orTimeout(30, TimeUnit.SECONDS).join();
            event(exchange, JSON.createObjectNode().put("type", "response.output_text.delta")
                    .put("delta", answer.substring(0, split)));
            second.orTimeout(30, TimeUnit.SECONDS).join();
            event(exchange, JSON.createObjectNode().put("type", "response.output_text.delta")
                    .put("delta", answer.substring(split)));
            if (!finish.orTimeout(30, TimeUnit.SECONDS).join()) return;
            var done = JSON.createObjectNode().put("type", "response.completed");
            var output = done.putObject("response").put("status", "completed").putArray("output");
            output.addObject().put("type", "web_search_call").put("status", "completed")
                    .putObject("action").put("type", "search").putArray("sources")
                    .addObject().put("type", "url").put("url", SOURCE);
            output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                    .putArray("content").addObject().put("type", "output_text").put("text", answer);
            event(exchange, done);
        }
    }

    private void await(BooleanSupplier ready) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        do {
            room.tick();
            if (ready.getAsBoolean()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        fail(room.drawStatus() + " " + room.message);
    }

    private void press(String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private void click(String id) {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " " + room.message));
        assertTrue(button.path("nativeOnly").asBoolean(), id);
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), () -> id + " " + room.message);
    }

    private int[] transcript(int height) {
        return room.render().getRGB(98, 261, 708, height, null, 0, 708);
    }

    @Test void anUncertainCandidateShowsTheLocalReasonBeforeTheModelText() throws Exception {
        answer = ANSWER.replace("\"clear\"", "\"uncertain\"");
        byte[] mask = drawOnce();
        assertFalse(room.state().path("revealing").asBoolean());
        assertTrue(room.notebook.topics().cards().isEmpty());
        click("draw_transcript");
        assertTrue(room.report.startsWith("本机审核  ·  本批登记 1 题，收录 0 张，缺额 1 张。"));
        assertTrue(room.report.contains("T1 与前作的重合情况待核\n\n模型公开输出"));
        assertTrue(room.report.contains(answer));
        assertArrayEquals(mask, room.screenshot());
        assertFalse(room.state().toString().contains(TITLE));
        press("report_close");
        assertEquals(1, calls.size());
    }

    private byte[] drawOnce() throws Exception {
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.createDirectory(rules.resolve("analysis"));
        var scorer = "analysis/review_topics.py";
        Files.copy(Path.of("math_research_public", scorer), rules.resolve(scorer));
        Files.writeString(rules.resolve("draw.md"), "Review one synthetic graph question.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"0":["draw.md","analysis/review_topics.py"]}}
                """);
        StudioSchedule.INITIAL.save(home.resolve("player"), new StudioSchedule(1, 1).template());
        new StudioExecution(home.resolve("player")).save(StudioExecution.Feature.DRAW, StudioExecution.Mode.DIRECT);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::respond);
        server.start();
        openPool();
        var advisor = room.advisor;
        var owner = advisor.addAccount("合成单抽账号");
        advisor.login(owner);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));

        String preview = StudioDraw.prepare(room, room.profile, 1, FOCUS, 1).preview();
        click("draw_1");
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText(FOCUS);
        click("form_confirm");
        assertTrue(room.approval.showing(), () -> room.message);
        assertFalse(room.drawing());
        assertTrue(calls.isEmpty());
        byte[] mask = room.screenshot();
        click("approval_confirm");
        await(() -> !calls.isEmpty());
        var request = calls.getFirst();
        assertEquals("required", request.path("tool_choice").textValue());
        assertEquals(1, request.path("tools").size());
        assertEquals("web_search", request.at("/tools/0/type").textValue());
        String input = request.at("/input/0/content").asText();
        assertEquals(preview, input);
        assertFalse(input.contains("Responses 直连"));
        assertTrue(input.contains(FOCUS));
        assertTrue(input.contains("目标 1 张，已收录 0 张，缺额 1 张"));
        assertTrue(input.contains("检索，目标 1 张"));
        assertTrue(room.drawVisible());
        click("draw_live");
        assertTrue(room.drawWait.observing());
        // Ignore the changing connection hint until public text reaches the top three lines.
        var empty = transcript(90);
        first.complete(null);
        await(() -> !Arrays.equals(empty, transcript(90)));
        var prefix = transcript(286);
        second.complete(null);
        await(() -> !Arrays.equals(prefix, transcript(286)));
        assertTrue(room.notebook.topics().cards().isEmpty());
        assertArrayEquals(mask, room.screenshot());
        for (String hidden : List.of(FOCUS, TITLE, SOURCE)) assertFalse(room.state().toString().contains(hidden));

        finish.complete(true);
        await(() -> !room.drawing());
        return mask;
    }

    @Test void oneConsentStreamsAndRevealsOneCardThatCanBeReplayedAfterRestart() throws Exception {
        byte[] mask = drawOnce();
        assertTrue(room.state().path("revealing").asBoolean(), () -> room.message);
        press("reveal_skip");
        var batch = room.notebook.topics().latestReveal().orElseThrow();
        assertEquals(1, batch.target());
        assertEquals(1, batch.registered());
        assertEquals(0, batch.deficit());
        assertEquals(TITLE, batch.cards().getFirst().title());
        assertEquals(batch.cards(), room.notebook.topics().cards());
        assertEquals(1, room.state().path("cards").asInt());
        assertEquals(1, calls.size());
        assertTrue(room.canReadDrawTranscript());
        click("draw_transcript");
        assertEquals(ResearchSession.Screen.REPORT, room.screen);
        assertTrue(room.report.startsWith("本机审核  ·  本批登记 1 题，收录 1 张，缺额 0 张。"));
        assertTrue(room.report.contains(ANSWER));
        assertArrayEquals(mask, room.screenshot());
        assertFalse(room.state().toString().contains(TITLE));
        press("report_close");
        assertEquals(ResearchSession.Screen.POOL, room.screen);
        assertEquals(1, calls.size());
        var file = room.profile.resolve("topics/pool.json");
        byte[] saved = Files.readAllBytes(file);
        room.close();

        openPool();
        assertFalse(room.canReadDrawTranscript());
        assertFalse(room.drawing());
        assertFalse(room.state().path("revealing").asBoolean());
        assertEquals(batch, room.notebook.topics().latestReveal().orElseThrow());
        assertEquals(batch.cards(), room.notebook.topics().cards());
        press("reveal_replay");
        assertTrue(room.state().path("revealing").asBoolean());
        press("reveal_skip");
        assertEquals(1, room.state().path("cards").asInt());
        assertArrayEquals(saved, Files.readAllBytes(file));
        assertEquals(1, calls.size());
    }
}
