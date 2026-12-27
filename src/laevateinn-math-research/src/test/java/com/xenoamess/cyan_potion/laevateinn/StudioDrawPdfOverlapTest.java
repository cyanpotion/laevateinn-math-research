package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Start both operations from the desktop controls. Only the OS picker and remote service are synthetic. */
@Timeout(70)
final class StudioDrawPdfOverlapTest {
    private enum First { PAGE_TURN, DRAW }
    private static final String ANSWER = """
            {"cutoff":"2026-01-01","candidates":[{"title":"Cycle parity",
             "question":"Which cycles have odd length?","field":"图论",
             "source":"https://example.invalid/cycles","evidence":"第 2 节","overlap":"clear",
             "points":[4,4,4,4,4,4,4,4],"confidence":"中","decision":"未入选",
             "reason":"需复核","condition":"核对推广"}]}
            """;
    private final CompletableFuture<JsonNode> request = new CompletableFuture<>();
    private final CompletableFuture<Void> release = new CompletableFuture<>();
    private final AtomicInteger posts = new AtomicInteger();
    private ResearchSession room;
    private HttpServer server;
    private Path pdf;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        var profile = home.resolve("player");
        var rules = home.resolve("math_research_public");
        Files.createDirectories(rules.resolve("analysis"));
        String scorer = "analysis/review_topics.py";
        Files.copy(Path.of("math_research_public", scorer), rules.resolve(scorer));
        Files.writeString(rules.resolve("draw.md"), "Check one synthetic cycle question.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"0":["draw.md","analysis/review_topics.py"]}}
                """);
        StudioSchedule.INITIAL.save(profile, new StudioSchedule(1, 1).template());
        new StudioExecution(profile).save(StudioExecution.Feature.DRAW, StudioExecution.Mode.DIRECT);
        String body = IntStream.rangeClosed(1, 120).mapToObj(i -> "Integral example " + i + ".")
                .collect(Collectors.joining("\n"));
        pdf = Files.write(home.resolve("Integrals.pdf"), PaperPdf.draft("Integrals", body));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", this::respond);
        server.start();
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        room.nativeEditor();
        room.pdfChooser = picked -> picked.accept(pdf);
        advisor.login(advisor.addAccount("合成单抽账号"));
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
    }

    @AfterEach void close() {
        release.complete(null);
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (posts.incrementAndGet() != 1 || !"POST".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(409, -1);
                return;
            }
            var body = JSON.readTree(exchange.getRequestBody());
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            request.complete(body);
            release.orTimeout(40, TimeUnit.SECONDS).join();
            var done = JSON.createObjectNode().put("type", "response.completed");
            var output = done.putObject("response").put("status", "completed").putArray("output");
            output.addObject().put("type", "web_search_call").put("status", "completed");
            output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                    .putArray("content").addObject().put("type", "output_text").put("text", ANSWER);
            exchange.getResponseBody().write(("data: " + done + "\n\n").getBytes(UTF_8));
        }
    }

    private void click(String... ids) {
        for (String id : ids) {
            var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                    .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen + " " + room.message));
            int x = button.path("x").asInt(), y = button.path("y").asInt();
            assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y)).path("ok").asBoolean(),
                    () -> id + " " + room.message);
            room.nativeRelease(x, y);
            room.tick();
        }
    }

    private void await(BooleanSupplier ready) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        do {
            room.tick();
            if (ready.getAsBoolean()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        fail(room.drawStatus() + " " + room.message);
    }

    private String importPdf() throws IOException {
        click("library", "import", "form_choose_pdf", "form_confirm");
        assertEquals(ResearchSession.Screen.DESK, room.screen, () -> room.message);
        assertEquals(Notebook.Kind.IMPORTED, room.kind);
        assertTrue(room.pages > 1);
        var id = room.paper.id();
        var archived = room.notebook.store().pdf(id, 1).orElseThrow();
        assertArrayEquals(Files.readAllBytes(pdf), Files.readAllBytes(archived));
        return id;
    }

    @ParameterizedTest @EnumSource(First.class)
    void backgroundResultWaitsForTheReaderToReturnToThePool(First first) throws Exception {
        String existing = first == First.DRAW ? importPdf() : null;
        click("pool", "draw_1", "form_confirm");
        assertTrue(room.approval.showing());
        assertEquals(0, posts.get());
        click("approval_confirm");
        await(request::isDone);
        assertTrue(request.join().at("/input/0/content").asText().contains("目标 1 张，已收录 0 张，缺额 1 张"));
        click("draw_background");
        if (existing == null) existing = importPdf();
        else click("library", "book_0");
        click("reader");
        assertEquals(existing, room.paper.id());
        assertEquals(1, room.state().path("page").asInt());
        if (first == First.PAGE_TURN) click("next");
        click("scroll_down");
        assertTrue(room.drawing() && room.drawBackground);
        int page = first == First.PAGE_TURN ? 2 : 1;
        int offset = room.readOffset;
        assertTrue(offset > 0);
        assertEquals(page, room.state().path("page").asInt());
        int[] visible = room.render().getRGB(180, 109, 1080, 620, null, 0, 1080);

        release.complete(null);
        await(() -> !room.drawing());
        assertTrue(room.hasDrawResult(), room::drawStatus);
        assertFalse(room.state().path("revealing").asBoolean());
        assertEquals(ResearchSession.Screen.READER, room.screen);
        assertEquals(existing, room.paper.id());
        assertEquals(page, room.state().path("page").asInt());
        assertEquals(offset, room.readOffset);
        assertArrayEquals(visible, room.render().getRGB(180, 109, 1080, 620, null, 0, 1080));
        assertEquals(new StudioLibraryMark.Mark(existing, 1, page - 1),
                StudioLibraryMark.load(room.profile, room.collection).orElseThrow());
        click(page == 1 ? "next" : "previous");
        assertEquals(page == 1 ? 2 : 1, room.state().path("page").asInt());
        assertTrue(room.hasDrawResult());
        click("reader_close", "pool", "draw_view");
        assertTrue(room.state().path("revealing").asBoolean(), room::drawStatus);
        click("reveal_skip");
        assertFalse(room.hasDrawResult());
        var cards = room.notebook.topics().cards();
        assertEquals(1, cards.size());
        assertEquals("Cycle parity", cards.getFirst().title());
        assertEquals(1, posts.get());
    }
}
