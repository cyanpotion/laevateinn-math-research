package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.awt.Color;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(45)
final class StudioCodexPlanCheckTest {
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

    @TempDir Path home;
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<JsonNode> bodies = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private ResearchSession room;
    private UUID owner;
    private byte[] mask;
    private volatile Runnable breakStream;

    private void open() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                requests.add(path);
                if (path.equals("/v1/responses")) {
                    bodies.add(JSON.readTree(exchange.getRequestBody()));
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                }
                boolean interrupted = path.equals("/v1/responses") && breakStream != null;
                if (interrupted) breakStream.run();
                byte[] data = (path.equals("/v1/models") ? CATALOG : interrupted
                        ? "data: {\"type\":\"response.in_progress\"}\n\n" : COMPLETE).getBytes(UTF_8);
                exchange.sendResponseHeaders(200, data.length);
                exchange.getResponseBody().write(data);
            }
        });
        server.start();
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        owner = advisor.addAccount(ALIAS);
        advisor.login(owner);
        await(() -> !advisor.listModels().isEmpty());
        advisor.select("gpt-6-astra", "high");
        assertEquals(List.of("/v1/models"), requests);
        requests.clear();
        room.execute("press", JSON.createObjectNode().put("id", "settings"));
        room.nativeCapture(() -> fail("Account details must stay off the automation framebuffer"));
        mask = room.screenshot();
        assertTrue(mask.length > 0);
    }

    @AfterEach void close() {
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private void await(BooleanSupplier done) throws InterruptedException {
        while (!done.getAsBoolean()) {
            room.tick();
            Thread.sleep(5);
        }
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

    private void panel(String... expected) throws IOException {
        var state = room.state();
        var controls = state.path("controls");
        assertTrue(state.path("shortcuts").isEmpty());
        assertEquals(expected.length, controls.size());
        assertEquals(Set.of(expected), Set.copyOf(controls.valueStream().map(c -> c.path("id").textValue()).toList()));
        for (String id : expected) {
            var at = point(id);
            if (id.equals("account_usage")) continue; // Never invoke the external browser shortcut.
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at), id);
            assertThrows(IllegalArgumentException.class,
                    () -> room.execute("press", JSON.createObjectNode().put("id", id)), id);
        }
        String exposed = state + (room.accounts.test == null ? "" : room.accounts.test.detail());
        for (String secret : List.of(ALIAS, owner.toString(), "same@example.test", "gpt-6-astra",
                home.getFileName().toString(), "private binary contents")) {
            assertFalse(exposed.contains(secret), secret);
        }
        assertArrayEquals(mask, room.screenshot());
    }

    private void installUnverifiedCodex() throws IOException {
        var bin = Files.createDirectories(home.resolve("runtime/codex/" + CodexAppServer.REQUIRED_VERSION + "/bin"));
        for (String file : List.of("codex.exe", "codex")) Files.writeString(bin.resolve(file), "private binary contents");
    }

    private void assertNotice(String text, int baseline, int size) throws IOException {
        var actual = new StudioCanvas();
        var expected = new StudioCanvas();
        actual.g = actual.frame.createGraphics();
        expected.g = expected.frame.createGraphics();
        try {
            room.accounts.test.paint(actual);
            expected.accountPanel();
            assertTrue(expected.width(text, size) <= 730, text);
            expected.text(text, 96, baseline, size, new Color(0x51645B));
            assertArrayEquals(expected.frame.getRGB(96, baseline - 21, 730, 28, null, 0, 730),
                    actual.frame.getRGB(96, baseline - 21, 730, 28, null, 0, 730), text);
        } finally {
            actual.g.dispose();
            expected.g.dispose();
        }
    }

    @Test void missingCodexNeverSendsOrChangesTheDefaultWhenThePanelIsDismissed() throws Exception {
        open();
        click("account_test");
        panel("account_test_back", "account_test_responses");
        assertNotice("尚未发送例题。若文件缺失，请重新解压完整发行包。", 555, 19);
        assertThrows(IllegalStateException.class, () -> room.accounts.test.confirm(room));
        assertThrows(IllegalStateException.class, () -> room.accounts.test.chooseCodex(true));
        click("account_test_responses");
        panel("account_test_back", "account_test_send");
        click("account_test_back");
        assertTrue(new StudioExecution(room.profile).codex(StudioExecution.Feature.TEST));
        assertFalse(room.researchInProgress());
        assertTrue(requests.isEmpty());
    }

    @Test void directPreferenceAllowsAOneTimeCodexChoice() throws Exception {
        open();
        click("execution_settings");
        click("execution_test_direct");
        click("execution_back");
        installUnverifiedCodex();
        click("account_test");
        panel("account_test_send", "account_test_back", "account_test_codex");
        var codex = point("account_test_codex");
        click("account_test_codex");
        assertTrue(room.input("ui_click", codex).path("ok").asBoolean());
        panel("account_test_send", "account_test_back", "account_test_responses");
        assertNotice("游戏只启动一轮。Codex 可能在本轮内重试，额外消耗 ChatGPT 方案用量。", 574, 19);
        for (String key : List.of("ENTER", "SPACE", "ESCAPE")) {
            assertThrows(IllegalArgumentException.class,
                    () -> room.execute("ui_key", JSON.createObjectNode().put("key", key)));
        }
        assertFalse(room.researchInProgress());
        assertTrue(requests.isEmpty());
        click("account_test_back");
        click("account_test");
        panel("account_test_send", "account_test_back", "account_test_codex");
        assertEquals(StudioExecution.Mode.DIRECT, new StudioExecution(room.profile).mode(StudioExecution.Feature.TEST));
    }

    @Test void missingCodexRequiresAnExplicitOneTimeSwitchToDirect() throws Exception {
        open();
        click("account_test");
        panel("account_test_back", "account_test_responses");
        assertThrows(IllegalStateException.class, () -> room.accounts.test.confirm(room));
        click("account_test_responses");
        panel("account_test_send", "account_test_back");
        assertNotice("本轮直连可能自动接续，每次追加请求都可能消耗方案用量。", 555, 19);
        assertFalse(room.researchInProgress());
        assertTrue(requests.isEmpty());
        click("account_test_send");
        panel("approval_confirm", "approval_cancel");
        click("approval_cancel");
        panel("account_test_send", "account_test_back");
        assertFalse(room.approval.usageKnown());
        assertTrue(requests.isEmpty());
        click("account_test_send");
        panel("approval_confirm", "approval_cancel");
        click("approval_confirm");
        assertNotice("断线后可能自动重连。停止等待后，已发请求仍可能计入用量。", 516, 20);
        await(() -> !room.researchInProgress());
        panel("account_test_back", "account_usage");
        assertTrue(room.accounts.test.detail().contains("核对通过"), room.accounts.test::detail);
        assertEquals(List.of("/v1/responses"), requests);
        assertEquals(JSON.readTree("""
                {"model":"gpt-6-astra","store":false,"stream":true,"instructions":"",
                 "reasoning":{"effort":"high"},"input":[{"role":"user","content":"只回答一个整数。三行四列共有多少格？"}]}
                """), bodies.getFirst());
        click("account_test_back");
        click("account_test");
        panel("account_test_back", "account_test_responses");
        assertEquals(StudioExecution.Mode.CODEX, new StudioExecution(room.profile).mode(StudioExecution.Feature.TEST));
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void changingSettingsAndSwitchingBackCannotRestoreThePreview(boolean anotherWindow) throws Exception {
        StudioUsageNotice.remember(home.resolve("profile"));
        open();
        installUnverifiedCodex();
        room.execution.save(StudioExecution.Feature.TEST, StudioExecution.Mode.DIRECT);
        click("account_test");
        panel("account_test_send", "account_test_back", "account_test_codex");
        var settings = anotherWindow ? new StudioExecution(room.profile) : room.execution;
        settings.save(StudioExecution.Feature.TEST, StudioExecution.Mode.CODEX);
        settings.save(StudioExecution.Feature.TEST, StudioExecution.Mode.DIRECT);
        click("account_test_send");
        await(() -> !room.researchInProgress());
        panel("account_test_back", "account_usage");
        assertTrue(room.accounts.test.detail().contains("推理设置"), room.accounts.test::detail);
        assertTrue(requests.isEmpty());
        click("account_test_back");
        click("account_test");
        if (anotherWindow) {
            assertNull(room.accounts.test);
            assertTrue(room.message.contains("未发送"));
        } else panel("account_test_send", "account_test_back", "account_test_codex");
    }

    @Test void anExternalProxyChangeInvalidatesTheApprovedTestBeforeItsFirstPost() throws Exception {
        StudioUsageNotice.remember(home.resolve("profile"));
        open();
        click("account_test");
        click("account_test_responses");
        new NetworkProxy(room.profile).save("直连");
        click("account_test_send");
        await(() -> !room.researchInProgress());
        panel("account_test_back", "account_usage");
        assertTrue(room.accounts.test.detail().contains("设置"), room.accounts.test::detail);
        assertTrue(requests.isEmpty());
    }

    @Test void aNewRouteAfterAStreamBreakCannotInheritTheOneTimeSwitch() throws Exception {
        StudioUsageNotice.remember(home.resolve("profile"));
        open();
        click("account_test");
        click("account_test_responses");
        breakStream = () -> assertDoesNotThrow(() -> new StudioExecution(room.profile).saveAll(StudioExecution.Mode.CODEX));
        click("account_test_send");
        await(() -> !room.researchInProgress());
        panel("account_test_back", "account_usage");
        assertFalse(room.accounts.test.detail().contains("核对通过"), room.accounts.test::detail);
        assertFalse(room.execution.current());
        assertEquals(List.of("/v1/responses"), requests);
    }

    @Test void damagedPreferencesCannotAuthorizeEitherRoute() throws Exception {
        open();
        room.execution.save(StudioExecution.Feature.TEST, StudioExecution.Mode.DIRECT);
        Files.writeString(room.profile.resolve("execution/debug-modes.tsv"), "invalid");
        click("account_test");
        assertNull(room.accounts.test);
        assertTrue(room.message.contains("未发送"));
        assertTrue(requests.isEmpty());
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void invalidCodexNeverFallsBackAndDoubleClicksCannotStopOrOpenUsage(boolean remembered) throws Exception {
        if (remembered) StudioUsageNotice.remember(home.resolve("profile"));
        open();
        installUnverifiedCodex();
        click("account_test");
        panel("account_test_send", "account_test_back", "account_test_responses");
        assertTrue(requests.isEmpty());
        var send = point("account_test_send");
        click("account_test_send");
        if (!remembered) {
            assertTrue(room.input("ui_click", send).path("ok").asBoolean());
            panel("approval_confirm", "approval_cancel");
            assertFalse(room.researchInProgress());
            send = point("approval_confirm");
            click("approval_confirm");
        }
        assertFalse(room.approval.showing());
        // The worker's result is only applied at the next tick, even for a tiny invalid executable.
        panel("account_test_stop");
        assertNotice("Codex 本轮可能重试。停止等待后，已发送的请求仍可能计入用量。", 516, 20);
        assertTrue(room.input("ui_click", send).path("ok").asBoolean());
        panel("account_test_stop");
        await(() -> !room.researchInProgress());
        panel("account_test_back", "account_usage");
        String detail = room.accounts.test.detail();
        assertTrue(detail.contains("Codex") && detail.contains("校验") && detail.contains("未发送"), detail);
        // A stale send coordinate must miss both native buttons after the failure.
        assertTrue(room.execute("ui_click", send).path("ok").asBoolean());
        click("account_test_back");
        point("account_test");
        assertFalse(Files.exists(room.profile.resolve("codex-checks")));
        assertTrue(room.chat.dialogue.turns().isEmpty());
        assertTrue(requests.isEmpty());
    }
}
