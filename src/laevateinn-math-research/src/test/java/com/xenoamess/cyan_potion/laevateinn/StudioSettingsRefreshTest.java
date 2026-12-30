package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Hold a loopback catalog request open while driving the offscreen desktop controls. */
@Timeout(30)
final class StudioSettingsRefreshTest {
    private final LinkedBlockingQueue<HttpExchange> requests = new LinkedBlockingQueue<>();
    private HttpServer server;
    private ResearchSession room;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", requests::add);
        server.start();
        var profile = home.resolve("profile");
        var ai = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, ai);
        ai.login(ai.addAccount("合成账号"));
        room.tick();
        click(point("settings"));
    }

    @AfterEach void close() {
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    @Test void pendingRefreshKeepsTheOldLabelsButNoUsableCatalogOrConflictingTargets() throws Exception {
        assertEquals("正在刷新模型…", hint());
        reply(request(), "gpt-6-astra");
        await(() -> !room.advisor.listModels().isEmpty());
        assertEquals("模型已更新 · 无窗口读数", hint());
        var before = room.accounts.modelDisplay(room);
        assertEquals("gpt-6-astra", before.model());
        var locks = List.of("models", "step_models", "model", "effort", "account_test", "identity");
        var points = locks.stream().map(this::point).toList();
        var usage = point("usage");
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", points.getFirst()));
        click(points.getFirst());
        var pending = request();
        assertTrue(room.advisor.listModels().isEmpty());
        assertNotEquals(before.model(), room.advisor.model());
        assertEquals(before, room.accounts.modelDisplay(room));
        assertEquals("正在刷新模型…", hint());
        assertEquals(usage, point("usage"));
        assertTrue(room.state().path("controls").valueStream().noneMatch(c -> locks.contains(c.path("id").asText())));
        for (var point : points) click(point);
        assertNull(room.accounts.test);
        click(point("accounts"));
        click(point("settings"));
        assertEquals(before, room.accounts.modelDisplay(room));
        assertTrue(room.state().path("busy").asBoolean());
        point("cancel");
        reply(pending, "gpt-7-astra");
        await(() -> !room.researchInProgress());
        assertFalse(room.accounts.refreshingModels());
        assertEquals("gpt-7-astra", room.accounts.modelDisplay(room).model());
        assertEquals(points, locks.stream().map(this::point).toList());
        assertEquals(usage, point("usage"));
        assertTrue(requests.isEmpty());
    }

    @Test void cancellationReleasesTheDisplayWithoutRestoringTheInvalidatedCatalog() throws Exception {
        reply(request(), "gpt-6-astra");
        await(() -> !room.advisor.listModels().isEmpty());
        click(point("models"));
        try (var pending = request()) {
            click(point("cancel"));
            await(() -> !room.researchInProgress());
        }
        assertFalse(room.accounts.refreshingModels());
        assertTrue(room.advisor.listModels().isEmpty());
        assertFalse(room.accounts.modelDisplay(room).selectable());
        assertTrue(hint().contains("失败"));
        click(point("models"));
        reply(request(), "gpt-7-astra");
        await(() -> !room.researchInProgress());
        assertEquals("gpt-7-astra", room.advisor.model());
    }

    @Test void failureIsDistinctFromMissingDataAndCannotReplaceAValidReading() throws Exception {
        reply(request(), null);
        await(() -> hint().contains("失败"));
        assertTrue(requests.isEmpty(), "A background retry would consume the manual reply");
        click(point("models"));
        var success = request();
        assertEquals("正在刷新模型…", hint());
        success.getResponseHeaders().set("x-codex-primary-used-percent", "24");
        success.getResponseHeaders().set("x-codex-primary-window-minutes", "300");
        reply(success, "gpt-6-astra");
        await(() -> !room.researchInProgress());
        assertTrue(hint().contains("76%"));
        click(point("models"));
        assertTrue(hint().contains("76%"));
        reply(request(), null);
        await(() -> !room.researchInProgress());
        assertFalse(room.accounts.refreshingModels());
        assertTrue(hint().contains("76%"));
        var stale = StudioSettingsPage.usageHint(room, Instant.now().plusSeconds(300));
        assertTrue(stale.contains("过期") && stale.contains("失败") && !stale.contains("%"), stale);
    }

    private String hint() { return StudioSettingsPage.usageHint(room, Instant.now()); }

    private ObjectNode point(String id) {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").textValue()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen));
        return JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
    }

    private void click(ObjectNode point) {
        assertTrue(room.input("ui_click", point).path("ok").asBoolean());
    }

    private HttpExchange request() throws InterruptedException {
        var exchange = requests.poll(5, TimeUnit.SECONDS);
        assertNotNull(exchange);
        assertEquals("GET", exchange.getRequestMethod());
        return exchange;
    }

    private static void reply(HttpExchange call, String slug) throws IOException {
        try (call) {
            var payload = (slug == null ? "{}" : """
                    {"models":[{"slug":"%s","display_name":"Test","visibility":"list",
                     "supported_reasoning_levels":["xhigh","high"]}]}
                    """.formatted(slug)).getBytes(UTF_8);
            // Keep this failed refresh distinct from the next manual one. Retry after the catalog deadline.
            if (slug == null) call.getResponseHeaders().set("Retry-After", "60");
            call.sendResponseHeaders(slug == null ? 503 : 200, payload.length);
            call.getResponseBody().write(payload);
        }
    }

    private void await(BooleanSupplier ready) throws InterruptedException {
        while (true) {
            room.tick();
            if (ready.getAsBoolean()) return;
            Thread.sleep(5);
        }
    }
}
