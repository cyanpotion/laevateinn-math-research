package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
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

/** One registration can start an existing paper while a topic request is still in flight. */
@Timeout(75)
final class StudioDrawResearchOverlapTest {
    private static final String QUESTION = "How many edges does a tree have?";
    private static final String DRAFT = "A singleton tree has no edges.";
    private static final String FOCUS = "立方图中的独立集";
    private static final String TITLE = "Independent sets in the cube";
    private static final String DRAW = """
            {"cutoff":"2026-01-01","candidates":[{"title":"%s","field":"图论",
             "question":"How many independent sets does the cube graph have?",
             "source":"https://example.invalid/cube","evidence":"第 2 节","overlap":"clear",
             "confidence":"中","decision":"未入选","reason":"需复核","condition":"核对推广",
             "points":[4,4,4,4,4,4,4,4]}]}
            """.formatted(TITLE);
    private static final String OPENING = """
            {"status":"BLOCKED","summary":"原文尚待核对。","quote":"原文尚待核对。","gaps":["复查树的原始定义"],"data":{"playerDecision":"TARGET"}}
            """;
    private enum First { DRAW, RESEARCH }
    private record Call(String authorization, JsonNode body) {
        String input() { return body.at("/input/0/content").asText(); }
    }

    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Void> releaseDraw = new CompletableFuture<>();
    private final CompletableFuture<Void> releaseResearch = new CompletableFuture<>();
    private HttpServer server;
    private ResearchSession room;
    private UUID owner;
    private String paper;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        var profile = home.resolve("player");
        var rules = home.resolve("math_research_public");
        Files.createDirectories(rules.resolve("analysis"));
        var scorer = "analysis/review_topics.py";
        Files.copy(Path.of("math_research_public", scorer), rules.resolve(scorer));
        Files.writeString(rules.resolve("draw.md"), "Check cube candidates.");
        Files.writeString(rules.resolve("opening.md"), "Check the existing tree draft.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],
                 "steps":{"0":["draw.md","analysis/review_topics.py"],"1":["opening.md"]}}
                """);
        StudioSchedule.INITIAL.save(profile, new StudioSchedule(1, 2).template());
        new StudioExecution(profile).save(StudioExecution.Feature.DRAW, StudioExecution.Mode.DIRECT);
        var book = new Notebook(home, profile);
        var card = book.topics().add("Finite trees", QUESTION);
        paper = book.startReviewed(card, "stable", 2, Notebook.Harness.DIRECT).id();
        book.saveDraft(paper, "Finite trees", DRAFT);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Thread::startVirtualThread);
        server.createContext("/v1/responses", this::respond);
        server.start();
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        room.nativeEditor();
        owner = advisor.addAccount("合成账号");
        advisor.login(owner);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
    }

    @AfterEach void close() {
        releaseDraw.complete(null);
        releaseResearch.complete(null);
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            var call = new Call(exchange.getRequestHeaders().getFirst("Authorization"),
                    JSON.readTree(exchange.getRequestBody()));
            boolean draw = call.input().contains(FOCUS);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            calls.add(call);
            (draw ? releaseDraw : releaseResearch).orTimeout(40, TimeUnit.SECONDS).join();
            var text = draw ? DRAW : OPENING;
            var delta = JSON.createObjectNode().put("type", "response.output_text.delta").put("delta", text);
            var done = JSON.createObjectNode().put("type", "response.completed");
            var output = done.putObject("response").put("status", "completed").putArray("output");
            output.addObject().put("type", "web_search_call").put("status", "completed")
                    .putObject("action").put("type", "search").putArray("sources")
                    .addObject().put("type", "url").put("url", "https://example.invalid/" + (draw ? "cube" : "tree"));
            if (draw) output.addObject().put("type", "web_search_call").put("status", "completed")
                    .putObject("action").put("type", "open_page").put("url", "https://example.invalid/cube");
            output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                    .putArray("content").addObject().put("type", "output_text").put("text", text);
            exchange.getResponseBody().write(("data: " + delta + "\n\ndata: " + done + "\n\n").getBytes(UTF_8));
        }
    }

    private void click(String id) {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen + " " + room.message));
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), () -> id + " " + room.message);
        room.tick();
    }

    private void await(BooleanSupplier ready) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        do {
            room.tick();
            if (ready.getAsBoolean()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < end);
        fail("Calls " + calls.size() + " " + room.drawStatus() + " " + room.message + " " + room.automationLine());
    }

    @ParameterizedTest @EnumSource(First.class)
    void approvedDrawAndOpeningSettleSeparately(First first) throws Exception {
        click("pool");
        click("deck_draw");
        click("draw_1");
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText(FOCUS);
        click("form_confirm");
        assertFalse(StudioUsageNotice.known(room.profile));
        assertTrue(room.approval.showing());
        assertTrue(calls.isEmpty());
        click("approval_confirm");
        assertTrue(StudioUsageNotice.known(room.profile));
        await(() -> calls.size() == 1);
        var waiting = room.drawWait;
        assertNotNull(waiting);
        click("draw_background");
        click("library");
        click("book_0");
        assertEquals(paper, room.paper.id());
        assertTrue(StudioConversationDesk.active(room));
        assertEquals(1, calls.size());
        click("auto_start");
        assertFalse(room.approval.showing());
        assertEquals(owner, room.consent.binding(paper));

        // Both streams must be open before either response can finish.
        await(() -> calls.size() == 2 && room.run.status() == ResearchRun.Status.PENDING);
        for (var call : calls) {
            assertEquals("Bearer synthetic-" + owner, call.authorization());
            assertEquals("required", call.body().path("tool_choice").asText());
        }
        assertTrue(calls.getFirst().input().contains(FOCUS));
        assertFalse(calls.getFirst().input().contains(DRAFT));
        assertTrue(calls.getLast().input().contains(QUESTION));
        assertTrue(calls.getLast().input().contains(DRAFT));
        assertFalse(calls.getLast().input().contains(FOCUS));
        assertSame(waiting, room.drawWait);
        assertTrue(room.automating());
        var pending = room.run.pending();
        if (first == First.DRAW) {
            releaseDraw.complete(null);
            await(room::hasDrawResult);
            assertTrue(room.automating());
            assertEquals(pending, room.notebook.run(paper).orElseThrow().pending());
            assertEquals(pending, room.run.pending());
            releaseResearch.complete(null);
        } else {
            releaseResearch.complete(null);
            await(() -> !room.automating() && room.run.status() == ResearchRun.Status.BLOCKED);
            assertSame(waiting, room.drawWait);
            assertTrue(room.state().path("drawBackground").asBoolean());
            assertFalse(room.hasDrawResult());
            releaseDraw.complete(null);
        }
        await(() -> room.hasDrawResult() && !room.automating() && room.run.status() == ResearchRun.Status.BLOCKED);
        assertTrue(StudioConversationDesk.active(room));
        assertEquals(paper, room.paper.id());
        assertEquals(1, room.run.used());
        assertEquals(1, room.run.step());
        assertEquals(ResearchRun.Action.BLOCK, room.run.history().getLast().action());
        assertTrue(room.run.gaps().contains("复查树的原始定义"));
        assertEquals(room.run, room.notebook.run(paper).orElseThrow());
        assertEquals(DRAFT, room.notebook.draft(paper).orElseThrow().body());
        assertTrue(room.lastDrawTranscript.contains(TITLE));
        assertFalse(room.lastDrawTranscript.contains("复查树的原始定义"));
        assertFalse(room.state().path("revealing").asBoolean());
        var batch = room.notebook.topics().latestReveal().orElseThrow();
        assertEquals(1, batch.cards().size());
        assertEquals(TITLE, batch.cards().getFirst().title());
        click("pool");
        click("draw_view");
        assertTrue(room.state().path("revealing").asBoolean());
        assertFalse(room.hasDrawResult());
        assertEquals(2, calls.size());
    }
}
