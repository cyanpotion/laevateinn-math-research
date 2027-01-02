package com.xenoamess.cyan_potion.laevateinn.codex;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Native registration against a loopback issuer. No browser, account or token exchange. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
class CodexDeviceLoginProbeTest {
    @Test @Timeout(30)
    void isolatedDeviceLoginRejectsTheLoopbackIssuerBeforeShowingAnyCode(@TempDir Path root) throws Exception {
        var fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var codes = new AtomicInteger();
        fixture.createContext("/api/accounts/deviceauth/usercode", exchange -> {
            try (exchange) {
                codes.incrementAndGet();
                byte[] body = """
                        {"device_auth_id":"local-flow","user_code":"TEST-12345","interval":"30"}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        fixture.createContext("/", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(404, -1);
            }
        });
        fixture.start();
        try {
            String local = "http://127.0.0.1:" + fixture.getAddress().getPort();
            var binary = Path.of(System.getProperty("laevateinn.codex.executable"));
            var process = CodexProcess.prepare(binary, root, "unused-loopback-probe", CodexNetwork.DIRECT, false);
            CodexProcess.deviceLogin(process);
            assertFalse(process.environment().containsKey("ACCESS_TOKEN"));
            assertFalse(process.environment().containsKey("OPENAI_API_KEY"));
            assertFalse(process.command().stream().anyMatch(arg -> arg.contains("ACCESS_TOKEN")));
            // Use the same test-only issuer override as the upstream v2 account suite.
            process.environment().put("CODEX_APP_SERVER_LOGIN_ISSUER", local);
            process.command().addAll(List.of("-c", "chatgpt_base_url='" + local + "'"));
            CodexProcess.checkVersion(process);
            try (var rpc = new CodexStdio(process.start())) {
                var client = Map.of("name", "Mathematical Days with Dr. Lævateinn", "version", "1");
                var init = rpc.request("initialize", Map.of("clientInfo", client,
                        "capabilities", Map.of("experimentalApi", true, "requestAttestation", false)));
                CodexAppServer.verifyUserAgent(init.path("userAgent").asText());
                rpc.send(Map.of("method", "initialized"));
                CodexProcess.verifyDeviceLogin(
                        rpc.request("config/read", Map.of("includeLayers", false)).path("config"));
                var login = new CodexDeviceLogin(code -> fail("Unexpected verification host"), account -> fail());
                assertThrows(IOException.class, () -> login.login(rpc, () -> true));
                assertEquals(1, codes.get());
                assertFalse(rpc.connected());
                assertFalse(Files.exists(root.resolve("codex-home/auth.json")));
            }
        } finally {
            fixture.stop(0);
        }
    }
}
