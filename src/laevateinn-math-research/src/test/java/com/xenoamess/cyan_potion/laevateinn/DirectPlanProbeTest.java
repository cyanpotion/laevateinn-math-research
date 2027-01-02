package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xenoamess.cyan_potion.laevateinn.DirectPlanProbe.Result;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** All automated coverage stays on loopback, even when a desktop check profile is configured. */
final class DirectPlanProbeTest {
    @TempDir Path home;

    @Test void noImplicitProfileOrNewRegistration() {
        var missing = home.resolve("unused");
        assertEquals(Result.INVALID_OPTIONS, DirectPlanProbe.run(null, List.of("--send-example"), null));
        assertEquals(Result.INVALID_OPTIONS, DirectPlanProbe.run(missing.toString(), List.of(), null));
        assertEquals(Result.INVALID_OPTIONS, DirectPlanProbe.run(missing.toString(),
                List.of("--send-example", "--local-only"), null));
        assertEquals(Result.CODEX_UNVERIFIED, DirectPlanProbe.run(missing.toString(),
                List.of("--send-example", "--compare-codex"), home.toString()));
        assertEquals(Result.NO_ROSTER, DirectPlanProbe.run(missing.toString(), List.of("--send-example"), null));
        assertFalse(Files.exists(missing));
    }

    @Test void localCheckNeverRefreshesAndExpiredLoginCannotSend() throws Exception {
        var profile = home.resolve("profile");
        try (var advisor = SyntheticAdvisor.remembered(home, profile, 0)) {
            assertEquals(Result.ACCOUNT_UNAVAILABLE, DirectPlanProbe.check(advisor, true, () -> fail(), null));
            advisor.login(advisor.addAccount("Test"));
        }
        var refresh = new AtomicInteger();
        try (var advisor = SyntheticAdvisor.remembered(home, profile, 0, id -> {
            refresh.incrementAndGet();
            return SyntheticAccounts.Refresh.EXPIRED;
        })) {
            assertEquals(Result.LOCAL_READY, DirectPlanProbe.check(advisor, false, () -> fail(), null));
            assertEquals(0, refresh.get());
            assertEquals(Result.CATALOG_FAILED, DirectPlanProbe.check(advisor, true, () -> {}, null));
            assertEquals(1, refresh.get());
        }
    }

    @ParameterizedTest
    @CsvSource({"12,skip,PASSED", "13,ok,WRONG_ANSWER", "partial,ok,REPLY_UNCONFIRMED",
            "changed,ok,REPLY_UNCONFIRMED", "12,ok,BOTH_PASSED",
            "12,wrong,DIRECT_PASSED_CODEX_WRONG_ANSWER", "12,failed,DIRECT_PASSED_CODEX_UNCONFIRMED"})
    void onlyTheCompleteCorrectReplyPasses(String answer, String comparison, Result expected) throws Exception {
        var requests = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> reply(exchange, """
                {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                "supported_reasoning_levels":["xhigh"]}]}
                """));
        server.createContext("/v1/responses", exchange -> {
            requests.add(new String(exchange.getRequestBody().readAllBytes(), UTF_8));
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            if ("partial".equals(answer)) {
                reply(exchange, """
                        data: {"type":"response.output_text.delta","delta":"12"}

                        data: {"type":"response.incomplete","response":{"status":"incomplete"}}

                        """);
                return;
            }
            reply(exchange, """
                    data: {"type":"response.completed","response":{"status":"completed","output":[
                    data: {"type":"message","role":"assistant","status":"completed","content":[
                    data: {"type":"output_text","text":"%s"}]}]}}

                    """.formatted(answer));
        });
        server.start();
        try (var advisor = SyntheticAdvisor.remembered(home, home.resolve("profile"), server.getAddress().getPort())) {
            var id = advisor.loginNewAccount(uri -> fail("Synthetic login must never open a browser"));
            var calls = new AtomicInteger();
            var verification = new AtomicInteger();
            Runnable guard = () -> {
                if (verification.incrementAndGet() > 1 && "changed".equals(answer))
                    throw new CancellationException();
            };
            DirectPlanProbe.Comparison other = (owner, choice) -> {
                assertEquals(1, requests.size());
                assertEquals(id, owner.id());
                assertEquals(new Advisor.Choice("gpt-6-astra", "xhigh"), choice);
                calls.incrementAndGet();
                if ("failed".equals(comparison)) throw new IOException("private");
                return "ok".equals(comparison);
            };
            assertEquals(expected, DirectPlanProbe.check(advisor, true, guard, "skip".equals(comparison) ? null : other));
            assertTrue(verification.get() >= 2);
            assertEquals("skip".equals(comparison) || !"12".equals(answer) ? 0 : 1, calls.get());
            if ("changed".equals(answer)) {
                assertTrue(requests.isEmpty());
                return;
            }
            assertEquals(1, requests.size());
            var body = JSON.readTree(requests.getFirst());
            assertEquals(1, body.path("input").size());
            assertEquals(Advisor.CHECK_INPUT, body.path("input").get(0).path("content").asText());
            assertFalse(body.has("tools"));
            assertFalse(body.path("store").asBoolean(true));
        } finally {
            server.stop(0);
        }
    }

    private static void reply(HttpExchange exchange, String content) throws IOException {
        try (exchange) {
            byte[] bytes = content.getBytes(UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
