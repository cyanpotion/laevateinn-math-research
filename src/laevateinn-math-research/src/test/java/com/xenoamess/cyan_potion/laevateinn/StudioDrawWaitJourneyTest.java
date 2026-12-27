package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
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
    private final List<Request> calls = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Void> first = new CompletableFuture<>();
    private final CompletableFuture<Void> second = new CompletableFuture<>();
    private final CompletableFuture<Boolean> finish = new CompletableFuture<>();
    private ResearchSession room;
    private HttpServer server;
    private UUID owner;
    private byte[] mask;

    @BeforeEach void open(@TempDir Path home) throws Exception {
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
        var profile = home.resolve("player");
        StudioSchedule.INITIAL.save(profile, new StudioSchedule(1, 1).template());
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        room.nativeEditor();
        owner = advisor.addAccount("合成抽卡账号");
        advisor.login(owner);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
        room.execute("press", JSON.createObjectNode().put("id", "pool"));
    }

    @AfterEach void close() {
        first.complete(null);
        second.complete(null);
        finish.complete(false);
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private static String topics() {
        var answer = JSON.createObjectNode().put("cutoff", "2026-01-01");
        var candidates = answer.putArray("candidates");
        for (int n = 1; n <= 10; n++) {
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
            String text = topics();
            int split = text.indexOf("How many vertices");
            first.orTimeout(30, TimeUnit.SECONDS).join();
            event(exchange, JSON.createObjectNode().put("type", "response.output_text.delta")
                    .put("delta", text.substring(0, split)));
            second.orTimeout(30, TimeUnit.SECONDS).join();
            event(exchange, JSON.createObjectNode().put("type", "response.output_text.delta")
                    .put("delta", text.substring(split)));
            if (!finish.orTimeout(30, TimeUnit.SECONDS).join()) return;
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

    @ParameterizedTest @EnumSource(Ending.class)
    void switchingViewsNeverResendsAndOnlyCompletionRevealsCards(Ending ending) throws Exception {
        click("draw_10");
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText(FOCUS);
        click("form_confirm");
        assertTrue(room.approval.showing(), () -> room.message);
        assertNull(room.drawWait);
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
        first.complete(null);
        await(() -> !Arrays.equals(empty, transcript()));
        var prefix = transcript();
        second.complete(null);
        await(() -> !Arrays.equals(prefix, transcript()));
        var complete = transcript();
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
        if (ending == Ending.CANCEL) click("cancel");
        else finish.complete(ending == Ending.COMPLETE);
        await(() -> !room.researchInProgress());
        finish.complete(false);
        room.tick();
        assertNull(room.drawWait);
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
}
