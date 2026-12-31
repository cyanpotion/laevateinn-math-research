package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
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
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(45)
final class StudioPlanCheckTest {
    private static final String ALIAS = "Private lab";
    private static final String CATALOG = """
            {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                        "supported_reasoning_levels":["xhigh","high"]}]}
            """;
    private static final String COMPLETE = """
            data: {"type":"response.completed","response":{"status":"completed","output":[
            data: {"type":"message","role":"assistant","status":"completed","content":[
            data: {"type":"output_text","text":"12"}]}]}}

            """;
    private record Request(String authorization, JsonNode body) { }

    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Void> release = new CompletableFuture<>();
    private HttpServer server;
    private ResearchSession room;
    private UUID owner;
    private byte[] mask;

    @TempDir Path home;

    @BeforeEach void open() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> reply(exchange, CATALOG));
        server.createContext("/v1/responses", exchange -> {
            requests.add(new Request(exchange.getRequestHeaders().getFirst("Authorization"),
                    JSON.readTree(exchange.getRequestBody())));
            release.orTimeout(25, TimeUnit.SECONDS).join();
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            reply(exchange, COMPLETE);
        });
        server.start();
        openSettings();
    }

    private void openSettings() throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.execution.save(StudioExecution.Feature.TEST, StudioExecution.Mode.DIRECT);
        room.editor = (title, initial, submit) -> fail("The usage notice must stay inside the game");
        if (owner == null) owner = advisor.addAccount(ALIAS);
        advisor.login(owner);
        await(() -> !advisor.listModels().isEmpty());
        advisor.select("gpt-6-astra", "high");
        room.execute("press", JSON.createObjectNode().put("id", "settings"));
        room.nativeCapture(() -> fail("Account details must stay off the automation framebuffer"));
        mask = room.screenshot();
        assertTrue(mask.length > 0);
    }

    private static void reply(HttpExchange exchange, String content) throws IOException {
        try (exchange) {
            byte[] bytes = content.getBytes(UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    @AfterEach void close() {
        release.complete(null);
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private void await(BooleanSupplier done) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        do {
            room.tick();
            if (done.getAsBoolean()) return;
            Thread.sleep(5);
        } while (System.nanoTime() < deadline);
        fail(room.progress + " " + room.message);
    }

    private ObjectNode point(String id) {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").textValue()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen));
        assertTrue(button.path("nativeOnly").asBoolean(), id);
        return JSON.createObjectNode().put("x", button.path("x").intValue()).put("y", button.path("y").intValue());
    }

    private void click(String id) {
        assertTrue(room.input("ui_click", point(id)).path("ok").asBoolean(), id);
    }

    private boolean testVisible() {
        return room.state().path("controls").valueStream()
                .anyMatch(c -> "account_test".equals(c.path("id").textValue()));
    }

    private void panel(String... expected) throws IOException {
        var state = room.state();
        assertTrue(state.path("shortcuts").isEmpty());
        var buttons = state.path("controls");
        assertEquals(expected.length, buttons.size());
        assertTrue(buttons.valueStream().allMatch(c -> c.path("nativeOnly").asBoolean()));
        assertEquals(Set.of(expected), Set.copyOf(buttons.valueStream().map(c -> c.path("id").textValue()).toList()));
        String snapshot = state.toString();
        for (String secret : List.of(ALIAS, "same@example.test", owner.toString(), "gpt-6-astra")) {
            assertFalse(snapshot.contains(secret), secret);
        }
        assertArrayEquals(mask, room.screenshot());
    }

    private void firstUse() throws IOException {
        click("account_test");
        panel("approval_confirm", "approval_cancel");
        assertNull(room.accounts.test);
        assertFalse(room.approval.usageKnown());
        assertFalse(room.researchInProgress());
        assertTrue(requests.isEmpty());
    }

    @Test void noticeRejectsAutomationAndBothWaysBackLeaveThePlanUnused() throws Exception {
        firstUse();
        var send = point("approval_confirm");
        assertThrows(IllegalArgumentException.class,
                () -> room.execute("press", JSON.createObjectNode().put("id", "approval_confirm")));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", send));
        for (String key : List.of("ENTER", "SPACE", "ESCAPE")) {
            assertThrows(IllegalArgumentException.class,
                    () -> room.execute("ui_key", JSON.createObjectNode().put("key", key)));
        }
        panel("approval_confirm", "approval_cancel");
        click("approval_cancel");
        firstUse();
        assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE")).path("ok").asBoolean());
        assertEquals(ResearchSession.Screen.SETTINGS, room.screen);
        point("account_test");
        assertFalse(room.approval.usageKnown());
        assertFalse(room.researchInProgress());
        assertTrue(requests.isEmpty());
    }

    @Test void firstNoticeSendsOnlyTheFixedExampleOnce() throws Exception {
        firstUse();
        var send = point("approval_confirm");
        click("approval_confirm");
        await(() -> !requests.isEmpty());
        panel("account_test_stop");
        assertTrue(room.input("ui_click", send).path("ok").asBoolean());
        panel("account_test_stop");
        release.complete(null);
        await(() -> !room.researchInProgress());
        panel("account_test_back", "account_usage");
        assertTrue(room.accounts.test.detail().contains("核对通过"), room.accounts.test::detail);
        // A late second click must not hit the native browser shortcut after a quick reply.
        assertTrue(room.execute("ui_click", send).path("ok").asBoolean());
        click("account_test_back");
        point("account_test");
        assertEquals(1, requests.size());
        var request = requests.getFirst();
        assertEquals("Bearer synthetic-" + owner, request.authorization());
        assertEquals(JSON.readTree("""
                {"model":"gpt-6-astra","store":false,"stream":true,"instructions":"",
                 "reasoning":{"effort":"high"},"input":[{"role":"user","content":"只回答一个整数。三行四列共有多少格？"}]}
                """), request.body());
        assertTrue(room.chat.dialogue.turns().isEmpty());
    }

    @Test void rememberedNoticeStartsTheSameTestWithOneNativeClickAfterRestart() throws Exception {
        firstUse();
        release.complete(null);
        click("approval_confirm");
        await(() -> !room.researchInProgress());
        assertEquals(1, requests.size());
        room.close();
        openSettings();
        assertTrue(room.approval.usageKnown());
        var start = point("account_test");
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", start));
        assertThrows(IllegalArgumentException.class,
                () -> room.execute("press", JSON.createObjectNode().put("id", "account_test")));
        click("account_test");
        assertFalse(room.approval.showing());
        panel("account_test_stop");
        await(() -> !room.researchInProgress());
        panel("account_test_back", "account_usage");
        assertEquals(2, requests.size());
        assertEquals(requests.getFirst(), requests.getLast());
    }

    @Test void stoppingAnInFlightCheckDoesNotOfferToResend() throws Exception {
        firstUse();
        click("approval_confirm");
        await(() -> !requests.isEmpty());
        click("account_test_stop");
        await(() -> !room.researchInProgress());
        panel("account_test_back", "account_usage");
        assertTrue(room.accounts.test.detail().contains("服务可能已收到请求"), room.accounts.test::detail);
        click("account_test_back");
        point("account_test");
        assertEquals(1, requests.size());
    }

    @Test void aCachedCatalogDoesNotOverrideAccountOrTaskLocks() throws Exception {
        var advisor = room.advisor;
        point("account_test");
        // The game thread has not yet applied the next priority change.
        advisor.enableAccount(owner, false);
        room.execute("press", JSON.createObjectNode().put("id", "settings"));
        assertEquals(owner, advisor.selectedAccount().orElseThrow());
        assertFalse(advisor.listModels().isEmpty());
        assertFalse(testVisible());
        advisor.enableAccount(owner, true);
        room.execute("press", JSON.createObjectNode().put("id", "settings"));
        point("account_test");
        room.async("", () -> () -> { });
        assertFalse(testVisible());
        await(() -> !room.researchInProgress());
        point("account_test");
        assertTrue(requests.isEmpty());
    }

    @Test void aNewPreferredAccountCannotInheritAnOpenUsageNotice() throws Exception {
        var advisor = room.advisor;
        var other = advisor.addAccount("Second lab");
        advisor.login(other);
        firstUse();
        advisor.moveAccount(other, 0);
        await(() -> advisor.selectedAccount().filter(other::equals).isPresent() && !advisor.listModels().isEmpty());
        advisor.select("gpt-6-astra", "high");
        click("approval_confirm");
        await(() -> !room.researchInProgress());
        panel("account_test_back", "account_usage");
        assertTrue(requests.isEmpty());
    }
}
