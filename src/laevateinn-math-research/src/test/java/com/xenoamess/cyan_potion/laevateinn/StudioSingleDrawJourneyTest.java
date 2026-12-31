package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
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
    private record Request(String id, JsonNode body) { }
    private final List<Request> calls = new CopyOnWriteArrayList<>();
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
            calls.add(new Request(exchange.getRequestHeaders().getFirst("X-Client-Request-Id"),
                    JSON.readTree(exchange.getRequestBody())));
            boolean supplement = calls.size() == 2 && answer.contains("\"uncertain\"");
            if (calls.size() > 1 && !supplement || !"POST".equals(exchange.getRequestMethod())
                    || !exchange.getRequestURI().getPath().equals("/v1/responses")) {
                exchange.sendResponseHeaders(409, -1);
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.getResponseHeaders().set("X-Request-Id", supplement ? "req_check" : "req_single");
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
            var output = done.putObject("response").put("id", supplement ? "resp_check" : "resp_single")
                    .put("status", "completed").putArray("output");
            output.addObject().put("type", "web_search_call").put("status", "completed")
                    .putObject("action").put("type", "search").putArray("sources")
                    .addObject().put("type", "url").put("url", SOURCE);
            output.addObject().put("type", "web_search_call").put("status", "completed")
                    .putObject("action").put("type", "open_page").put("url", SOURCE);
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

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aFreshUnresolvedSearchIsUnscoredAndCreatesNoPendingCard(boolean background) throws Exception {
        answer = ANSWER.replace("\"clear\"", "\"uncertain\"");
        byte[] mask = drawOnce(background);
        if (background) {
            assertTrue(room.hasDrawResult());
            click("draw_view");
            assertFalse(room.hasDrawResult());
        }
        var pool = room.notebook.topics();
        var batch = pool.batches().getFirst();
        assertEquals(1, batch.registered());
        assertEquals(1, batch.failedSearchCount());
        assertEquals(List.of("T1 检索失败，未评分"), batch.issues());
        assertTrue(batch.faces().isEmpty());
        assertTrue(pool.cards().isEmpty());
        assertTrue(pool.discards().isEmpty());
        assertFalse(room.state().required("revealing").asBoolean());
        assertFalse(hasRecheck());
        assertTrue(room.message.contains("检索失败"), () -> room.message);
        click("draw_transcript");
        assertTrue(room.report.contains("T1 检索失败，未评分"));
        assertTrue(room.report.contains(answer));
        assertArrayEquals(mask, room.screenshot());
        assertFalse(room.state().toString().contains(TITLE));
        press("report_close");
        room.close();
        openPool();
        assertEquals(List.of(batch), room.notebook.topics().batches());
        assertTrue(room.notebook.topics().latestReveal().isEmpty());
        assertFalse(room.canReadDrawTranscript());
        assertEquals(2, calls.size());
        var retry = calls.getLast();
        assertNotEquals(calls.getFirst().id(), retry.id());
        assertTrue(retry.body().at("/input/0/content").asText().contains(TITLE));
        var receipt = ProfileFiles.read(room.profile, "draw-requests", retry.id(), 4096).orElseThrow();
        assertEquals(List.of(retry.id(), "DIRECT", "1", "req_check", "resp_check", "-1", "", ""),
                List.of(new String(receipt, UTF_8).split("\t", -1)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anImportedPendingCandidateKeepsItsReasonAndCanRequestASeparateReview(boolean background) throws Exception {
        answer = ANSWER.replace("\"clear\"", "\"uncertain\"");
        prepareRoom();
        // Replay an old local reply through the presentation path without a new search.
        var output = new StudioDraw.Output();
        room.startDraw(1, output, ignored -> {
            output.accept(answer);
            var imported = room.notebook.topics().accept(1, FOCUS, List.of(), answer);
            return new TopicDraw.Result(imported, "实际收录 0 张。");
        });
        byte[] mask = room.screenshot();
        if (background) click("draw_background");
        await(() -> !room.drawing());
        if (background) {
            assertTrue(room.hasDrawResult());
            press("pool");
            press("deck_tab_pending");
            press("deck_row_0");
            assertFalse(hasRecheck());
            press("card_detail");
            assertFalse(hasRecheck());
            press("card_close");
            press("discard_view");
            click("draw_view");
            assertFalse(room.hasDrawResult());
            assertTrue(calls.isEmpty());
        }
        assertTrue(room.state().path("revealing").asBoolean(), () -> room.message);
        assertTrue(room.notebook.topics().cards().isEmpty());
        var batch = room.notebook.topics().batches().getFirst();
        assertEquals(1, batch.target());
        assertEquals(1, batch.registered());
        assertTrue(batch.cards().isEmpty());
        assertEquals(1, batch.discards().size());
        assertEquals("待核", batch.discards().getFirst().badge());
        assertEquals(TITLE, batch.discards().getFirst().title());
        assertEquals(batch.discards(), batch.faces());
        press("reveal_skip");
        assertFalse(room.state().path("revealing").asBoolean());
        assertTrue(room.canReadDrawTranscript());
        assertTrue(room.message.contains("登记 1 题，点「回看实录」查看未收录原因。"), () -> room.message);
        assertTrue(room.message.contains("待核 1 张"), () -> room.message);
        assertFalse(room.message.contains("F 废牌"));
        if (room.deckOpen()) press("deck_draw");
        click("draw_transcript");
        assertTrue(room.report.contains("请求编号 " + batch.id() + "  ·  目标 1 张"));
        assertTrue(room.report.startsWith("本机审核  ·  本批登记 1 题，实际收录 0 张。待核 1 张，可继续核查。"));
        assertTrue(room.report.contains("T1 与前作的重合情况待核\n\n模型公开输出"));
        assertTrue(room.report.contains(answer));
        assertArrayEquals(mask, room.screenshot());
        assertFalse(room.state().toString().contains(TITLE));
        press("report_close");
        press("pool");
        press("deck_tab_pending");
        press("deck_row_0");
        assertTrue(hasRecheck());
        if (background) press("card_detail");
        click("topic_recheck");
        assertTrue(room.approval.showing(), () -> room.message);
        assertTrue(calls.isEmpty());
        click("approval_cancel");
        assertFalse(room.approval.showing());
        assertTrue(calls.isEmpty());
        room.close();

        openPool();
        assertFalse(room.canReadDrawTranscript());
        assertEquals(batch, room.notebook.topics().latestReveal().orElseThrow());
        press("reveal_replay");
        assertTrue(room.state().path("revealing").asBoolean());
        press("reveal_skip");
        assertTrue(room.notebook.topics().cards().isEmpty());
        assertTrue(calls.isEmpty());
    }

    private boolean hasRecheck() {
        return room.state().path("controls").valueStream().anyMatch(c -> c.path("id").asText().equals("topic_recheck"));
    }

    private void prepareRoom() throws Exception {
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
    }

    private byte[] drawOnce(boolean background) throws Exception {
        prepareRoom();
        String preview = StudioDraw.prepare(room, room.profile, 1, FOCUS, TopicDraw.RETRY_FAILED_TOPICS).preview();
        press("deck_draw");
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
        var request = calls.getFirst().body();
        assertEquals("required", request.path("tool_choice").textValue());
        assertEquals(1, request.path("tools").size());
        assertEquals("web_search", request.at("/tools/0/type").textValue());
        String input = request.at("/input/0/content").asText();
        var context = JSON.readTree(input.lines().toList().getLast());
        assertEquals(1, context.path("count").asInt());
        assertEquals(FOCUS, context.path("focus").textValue());
        String requestId = UUID.fromString(context.path("requestId").asText()).toString();
        assertEquals(requestId, calls.getFirst().id());
        // The independent preview and the approved draw differ only in their request IDs.
        String previewId = JSON.readTree(preview.lines().toList().getLast()).path("requestId").asText();
        assertNotEquals(previewId, requestId);
        assertEquals(preview.replace(previewId, requestId), input);
        assertFalse(input.contains("Responses 直连"));
        assertTrue(input.contains("单抽也可收录 0 张或多张"));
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

        if (background) click("draw_background");
        finish.complete(true);
        await(() -> !room.drawing());
        assertEquals(answer.contains("\"uncertain\"") ? 2 : 1, calls.size(), () -> room.message);
        var batches = room.notebook.topics().batches();
        assertEquals(1, batches.size());
        assertEquals(requestId, batches.getFirst().id());
        var receipt = ProfileFiles.read(room.profile, "draw-requests", requestId, 4096).orElseThrow();
        assertEquals(List.of(requestId, "DIRECT", "1", "req_single", "resp_single", "-1", "", ""),
                List.of(new String(receipt, UTF_8).split("\t", -1)));
        return mask;
    }

    @Test void oneConsentStreamsAndRevealsOneCardThatCanBeReplayedAfterRestart() throws Exception {
        byte[] mask = drawOnce(false);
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
        assertTrue(room.report.startsWith("本机审核  ·  本批登记 1 题，实际收录 1 张。"));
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
