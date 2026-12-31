package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** One live draw, two synthetic logins and a previously saved PDF unrelated to the search. */
@Timeout(70)
final class StudioSingleDrawPriorityTest {
    private static final String SOURCE = "https://example.invalid/parity";
    private static final String ANSWER = """
            {"cutoff":"2026-01-01","candidates":[{"title":"Path parity",
              "question":"When does a path have odd order?","field":"图论","source":"%s",
              "evidence":"第 2 节","overlap":"clear","points":[4,4,4,4,4,4,4,4],"confidence":"中",
              "decision":"未入选","reason":"需复核","condition":"核对推广"},
             {"title":"Tree leaves","question":"Which trees have exactly three leaves?","field":"图论","source":"%s",
              "evidence":"第 3 节","overlap":"clear","points":[4,4,4,4,4,4,4,4],"confidence":"中",
              "decision":"未入选","reason":"需复核","condition":"核对推广"}]}
            """.formatted(SOURCE, SOURCE).strip();
    private record Request(String id, JsonNode body) { }
    private final CompletableFuture<Request> requested = new CompletableFuture<>();
    private final CompletableFuture<Boolean> release = new CompletableFuture<>();
    private final AtomicInteger calls = new AtomicInteger();
    private ResearchSession room;
    private HttpServer server;

    @AfterEach void close() {
        release.complete(false);
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private void respond(HttpExchange exchange, UUID owner) throws IOException {
        try (exchange) {
            if (calls.incrementAndGet() != 1 || !"/v1/responses".equals(exchange.getRequestURI().getPath())
                    || !"POST".equals(exchange.getRequestMethod())
                    || !("Bearer synthetic-" + owner).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                requested.completeExceptionally(new AssertionError("Unexpected request or account"));
                exchange.sendResponseHeaders(409, -1);
                return;
            }
            var input = new Request(exchange.getRequestHeaders().getFirst("X-Client-Request-Id"),
                    JSON.readTree(exchange.getRequestBody()));
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            requested.complete(input);
            if (!release.orTimeout(35, TimeUnit.SECONDS).join()) return;
            var done = JSON.createObjectNode().put("type", "response.completed");
            var output = done.putObject("response").put("status", "completed").putArray("output");
            output.addObject().put("type", "web_search_call").put("status", "completed")
                    .putObject("action").put("type", "search").putArray("sources")
                    .addObject().put("type", "url").put("url", SOURCE);
            output.addObject().put("type", "web_search_call").put("status", "completed")
                    .putObject("action").put("type", "open_page").put("url", SOURCE);
            output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                    .putArray("content").addObject().put("type", "output_text").put("text", ANSWER);
            exchange.getResponseBody().write(("data: " + done + "\n\n").getBytes(UTF_8));
        }
    }

    @Test void disableOnlyAffectsTheNextTaskAndCannotTransferTheApprovedDraw(@TempDir Path home) throws Exception {
        Path profile = home.resolve("player");
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.createDirectory(rules.resolve("analysis"));
        String scorer = "analysis/review_topics.py";
        Files.copy(Path.of("math_research_public", scorer), rules.resolve(scorer));
        Files.writeString(rules.resolve("draw.md"), "Review one synthetic graph question.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"0":["draw.md","analysis/review_topics.py"]}}
                """);
        StudioSchedule.INITIAL.save(profile, new StudioSchedule(1, 1).template());
        new StudioExecution(profile).save(StudioExecution.Feature.DRAW, StudioExecution.Mode.DIRECT);
        var file = Files.write(home.resolve("Sums.pdf"), PaperPdf.draft("Sums", "The empty sum is zero."));
        var paper = new Notebook(home, profile).importPdf(file);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.nativeEditor();
        UUID owner = advisor.addAccount("单抽");
        UUID next = advisor.addAccount("后备");
        advisor.login(owner);
        advisor.login(next);
        assertTrue(advisor.followPriority());
        var catalog = List.of(new Model("gpt-6-astra", "Test", List.of("xhigh")));
        for (var row : advisor.profiles()) room.accounts.refresh.manualFinished(row, catalog);
        advisor.seedModels(advisor.profiles().getFirst(), catalog);
        server.createContext("/", exchange -> respond(exchange, owner));
        server.start();

        click("settings");
        click("accounts");
        var oldUp = point("account_up_1");
        click("pool");
        click("deck_draw");
        click("draw_1");
        click("form_confirm");
        click("approval_confirm");
        await(requested::isDone);
        var sent = requested.join();
        assertEquals("required", sent.body().path("tool_choice").textValue());
        assertEquals("web_search", sent.body().at("/tools/0/type").textValue());
        var context = JSON.readTree(sent.body().at("/input/0/content").asText().lines().toList().getLast());
        assertEquals(UUID.fromString(sent.id()).toString(), context.path("requestId").textValue());
        assertEquals(1, context.path("count").asInt());
        click("draw_background");
        click("library");
        click("book_0");
        assertEquals(paper.id(), room.paper.id());
        assertTrue(room.drawBackground);

        click("settings");
        click("accounts");
        for (String id : List.of("account_up_1", "account_down_0", "account_drag_0", "account_logout_0")) {
            assertNull(control(id), id);
        }
        assertTrue(room.input("ui_click", oldUp).path("ok").asBoolean());
        assertFalse(room.accounts.saving());
        assertEquals(owner, advisor.profiles().getFirst().id());
        click("account_toggle_0");
        await(() -> !room.accounts.saving());
        assertFalse(advisor.profiles().getFirst().enabled());
        assertEquals(owner, advisor.selectedAccount().orElseThrow());
        assertTrue(room.drawing());
        assertEquals(1, calls.get());
        click("library");
        click("book_0");
        click("reader");

        release.complete(true);
        await(() -> !room.drawing());
        assertEquals(ResearchSession.Screen.READER, room.screen);
        assertEquals(paper.id(), room.paper.id());
        assertEquals(next, advisor.selectedAccount().orElseThrow());
        assertEquals(owner.toString(), JSON.readTree(profile.resolve("send-accounts.json").toFile()).path("topics").asText());
        assertNull(room.consent.binding(paper.id()));
        assertTrue(room.hasDrawResult(), room::drawStatus);
        var batch = room.notebook.topics().latestReveal().orElseThrow(() -> new AssertionError(room.drawStatus()));
        assertEquals(context.path("requestId").textValue(), batch.id());
        assertEquals(1, batch.target());
        assertEquals(2, batch.registered());
        assertEquals(List.of("Path parity", "Tree leaves"), batch.cards().stream().map(card -> card.title()).toList());
        assertTrue(batch.cards().stream().allMatch(card -> sent.id().equals(card.batchId())));

        click("reader_close");
        click("settings");
        click("accounts");
        click("account_up_1");
        await(() -> !room.accounts.saving());
        assertEquals(next, advisor.profiles().getFirst().id());
        click("pool");
        click("draw_view");
        click("reveal_skip");
        assertEquals(batch.cards(), room.notebook.topics().cards());
        assertEquals(1, calls.get());
    }

    private JsonNode control(String id) {
        return room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElse(null);
    }

    private ObjectNode point(String id) {
        var c = control(id);
        assertNotNull(c, () -> id + " " + room.screen + " " + room.message);
        return JSON.createObjectNode().put("x", c.path("x").asInt()).put("y", c.path("y").asInt());
    }

    private void click(String id) {
        assertTrue(room.input("ui_click", point(id)).path("ok").asBoolean(), () -> id + " " + room.message);
    }

    private void await(BooleanSupplier ready) throws InterruptedException {
        long start = System.nanoTime();
        do {
            room.tick();
            if (ready.getAsBoolean()) return;
            Thread.sleep(10);
        } while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(20));
        fail(room.message + " " + room.drawStatus());
    }
}
