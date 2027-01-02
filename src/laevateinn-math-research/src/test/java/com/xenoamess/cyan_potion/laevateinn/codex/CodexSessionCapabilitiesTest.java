package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/** Cross-turn boundaries for the shared extension, MCP and question transport. */
final class CodexSessionCapabilitiesTest {
    private static final Duration WAIT = Duration.ofSeconds(5);
    private static final String DONE = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"reply","phase":"final_answer","text":"done"}}}
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;
    private static final String QUESTION = """
            {"id":"ask","method":"item/tool/requestUserInput","params":{"threadId":"T","turnId":"A","itemId":"call","questions":[{"id":"q","question":"What next?","isOther":true}]}}
            """;

    @Test void secondTurnRebindsTheQuestionGuardAndExpiresFirstTurnCards(@TempDir Path root) throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        try (var server = wire.openTurn(root)) {
            var cards = new ArrayList<CodexQuestions.Card>();
            server.questions(cards::add, send -> fail("Expired first-turn grant"));
            wire.send(QUESTION + DONE);
            assertTrue(server.awaitCompletion(WAIT, ignored -> {}).successful());
            assertEquals(CodexQuestions.Status.EXPIRED, cards.getFirst().status());
            server.questions(card -> assertTrue(card.submit(List.of("next"))), CodexQuestions.Send::run);
            wire.send("{\"id\":4,\"result\":{\"turn\":{\"id\":\"B\"}}}\n"
                    + (QUESTION + DONE).replace("\"A\"", "\"B\""));
            server.startTurn("Follow-up", "high");
            assertFalse(cards.getFirst().submit(List.of("stale")));
            assertTrue(server.awaitCompletion(WAIT, ignored -> {}).successful());
            assertEquals("next", wire.reply("ask").at("/result/answers/q/answers/0").textValue());
        }
    }

    private static CodexAppServer granted(Path root, CodexAppServerTest.FakeProcess wire, AtomicBoolean current)
            throws IOException {
        var builder = new ProcessBuilder().directory(root.toFile());
        builder.environment().put("CODEX_HOME", Files.createDirectory(root.resolve("codex-home")).toString());
        var capabilities = new CodexCapabilities(CodexAddons.Selection.NONE, true, null, current::get);
        wire.thread(root, "readOnly");
        return new CodexAppServer(new CodexStdio(wire, WAIT), builder, false, capabilities);
    }

    @Test void withdrawalBeforeTurnPreventsTheWrite(@TempDir Path root) throws Exception {
        var current = new AtomicBoolean(true);
        var wire = new CodexAppServerTest.FakeProcess();
        try (var server = granted(root, wire, current)) {
            server.startChatThread("chosen", "approved", 0, 0);
            current.set(false);
            assertFalse(server.connected());
            assertThrows(IOException.class, () -> server.startTurn("private", "high"));
            assertFalse(wire.isAlive());
            assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(1));
        }
    }

    @Test void withdrawalDuringStreamingCannotCommitAQueuedFinalAnswer(@TempDir Path root) throws Exception {
        var current = new AtomicBoolean(true);
        var wire = new CodexAppServerTest.FakeProcess();
        try (var server = granted(root, wire, current)) {
            server.startChatThread("chosen", "approved", 0, 0);
            wire.send("{\"id\":2,\"result\":{\"turn\":{\"id\":\"A\"}}}\n" + DONE);
            server.startTurn("proposal", "high");
            assertThrows(IOException.class, () -> server.awaitCompletion(WAIT, delta -> current.set(false)));
            assertFalse(current.get());
            assertFalse(server.connected());
            assertTrue(server.pendingTurn().isEmpty());
        }
    }

    @Test void anOpenCardCannotResumeInferenceAfterExtensionRevocation(@TempDir Path root) throws Exception {
        var current = new AtomicBoolean(true);
        var wire = new CodexAppServerTest.FakeProcess();
        try (var server = granted(root, wire, current)) {
            server.questions(card -> {
                current.set(false);
                assertFalse(card.submit(List.of("stale")));
            }, CodexQuestions.Send::run);
            server.startChatThread("chosen", "approved", 0, 0);
            wire.send("{\"id\":2,\"result\":{\"turn\":{\"id\":\"A\"}}}\n" + QUESTION + DONE);
            server.startTurn("proposal", "high");
            assertThrows(IOException.class, () -> server.awaitCompletion(WAIT, ignored -> {}));
            assertFalse(current.get());
            assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(2));
        }
    }

    @Test void deviceUsageCannotUpdateTheSubscriptionWindow(@TempDir Path root) throws Exception {
        var login = new CodexDeviceLogin(code -> fail(), account -> fail());
        var capabilities = new CodexCapabilities(CodexAddons.Selection.NONE, false, new CodexMedia(List.of(), login),
                () -> true);
        var builder = new ProcessBuilder().directory(root.toFile());
        builder.environment().put("CODEX_HOME", root.toString());
        try (var wire = new SyntheticCodexPipe(); var rpc = new CodexStdio(wire, WAIT);
             var server = new CodexAppServer(rpc, builder, false, capabilities)) {
            wire.send("""
                    {"method":"account/rateLimits/updated","params":{"rateLimits":{"primary":{}}}}
                    {"method":"thread/status/changed","params":{"threadId":"T","status":{"type":"active"}}}
                    """);
            assertEquals("thread/status/changed", rpc.event(WAIT.toNanos()).body().path("method").textValue());
            assertTrue(server.connected());
        }
    }

    @Test void approvedNativeShellOnlyReceivesTheWindowsSystemRoot() {
        var config = new java.util.HashMap<String, Object>();
        CodexProcess.nativeApprovalTools(config);
        String root = System.getenv("SystemRoot");
        if (java.io.File.separatorChar == '\\' && root != null && !root.isBlank()) {
            assertEquals(Map.of("SystemRoot", root), config.get("shell_environment_policy.set"));
        } else {
            assertFalse(config.containsKey("shell_environment_policy.set"));
        }
    }

    /** Only initialize and inspect the native process. No sign-in or model request. */
    @Test @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void ephemeralDeviceLoginCannotUseTheSubscriptionProvider(@TempDir Path root) throws IOException {
        var executable = Path.of(System.getProperty("laevateinn.codex.executable"));
        var process = CodexProcess.prepare(executable, root, "unused-subscription-probe");
        CodexProcess.deviceLogin(process);
        assertFalse(process.environment().containsKey("ACCESS_TOKEN"));
        assertTrue(process.command().stream().noneMatch(arg -> arg.contains("ACCESS_TOKEN")
                || arg.contains("unused-subscription-probe") || arg.contains("api.openai.com")));
        CodexProcess.checkVersion(process);
        try (var rpc = new CodexStdio(process.start())) {
            var name = "laevateinn_device_probe";
            var init = rpc.request("initialize", Map.of("clientInfo", Map.of("name", name, "version", "1")));
            CodexAppServer.verifyUserAgent(init.path("userAgent").asText(), name);
            rpc.send(Map.of("method", "initialized"));
            var config = (ObjectNode) rpc.request("config/read", Map.of("includeLayers", false)).path("config");
            CodexProcess.verifyDeviceLogin(config);
            assertThrows(IOException.class, () -> CodexProcess.verify(config));
            for (var key : List.of("base_url", "env_key", "experimental_bearer_token", "http_headers", "auth")) {
                var changed = config.deepCopy();
                ((ObjectNode) changed.path("model_providers").path(CodexProcess.PROVIDER)).put(key, "changed");
                assertThrows(IOException.class, () -> CodexProcess.verifyDeviceLogin(changed));
            }
            var account = rpc.request("account/read", Map.of("refreshToken", false));
            assertTrue(account.path("requiresOpenaiAuth").booleanValue());
            assertTrue(account.path("account").isNull());
        }
    }
}
