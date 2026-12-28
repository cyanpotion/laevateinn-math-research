package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class StudioAccountsRecoveryTest {
    private record Turn(String request, List<String> authorization, String clientId, JsonNode body) {
        @Override public String toString() { return "Synthetic turn"; }
    }

    @Test @Timeout(30)
    void manualRecoveryOnlyRefreshesTheOriginalCatalogEvenAfterReordering(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var turns = new CopyOnWriteArrayList<Turn>();
        var catalogs = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                String body;
                if (exchange.getRequestURI().getPath().equals("/v1/models")) {
                    catalogs.add(headers.getFirst("Authorization"));
                    body = """
                            {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                            "supported_reasoning_levels":["xhigh"]}]}
                            """;
                } else {
                    var request = JSON.readTree(exchange.getRequestBody());
                    turns.add(new Turn(exchange.getRequestMethod() + " " + exchange.getRequestURI(),
                            List.copyOf(headers.getOrDefault("Authorization", List.of())),
                            headers.getFirst("X-Client-Request-Id"), request));
                    // The first task always disconnects before admission, even on a reconnect.
                    body = "论文甲".equals(request.at("/input/0/content").textValue()) ? ": keep-alive\n\n" : """
                            data: {"type":"response.output_text.delta","delta":"合成预览"}

                            data: {"error":{"code":"subscription_sharing_usage_limit_exceeded"}}

                            """;
                }
                byte[] bytes = body.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try (var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort())) {
            var original = advisor.addAccount("个人");
            var other = advisor.addAccount("实验室");
            advisor.login(original);
            advisor.login(other);
            advisor.selectAccount(original);
            String bearer = "Bearer synthetic-" + original;
            var unknown = assertThrows(Advisor.RoundFailure.class, () -> advisor.executeMeteredRound(original,
                    new Message("合成指令", "论文甲"), false, ignored -> { }));
            assertEquals(Advisor.Delivery.UNKNOWN, unknown.delivery());
            assertFalse(unknown.usageLimited());
            assertEquals(1 + 5, turns.size(), "Initial POST plus five reconnects");
            var first = turns.getFirst();
            assertEquals("POST /v1/responses", first.request());
            assertEquals(List.of(bearer), first.authorization());
            assertNotNull(first.clientId());
            assertFalse(first.clientId().isBlank());
            assertEquals("论文甲", first.body().at("/input/0/content").textValue());
            assertTrue(turns.stream().allMatch(first::equals), "Reconnect changed authorization, ID or input");
            assertEquals(original, advisor.selectedAccount().orElseThrow());
            assertTrue(StudioAccounts.priorityHint(advisor.profiles()).contains("首选第 1 位"));
            assertEquals(List.of(bearer), catalogs);

            var accepted = assertThrows(Advisor.RoundFailure.class, () -> advisor.executeMeteredRound(original,
                    new Message("另一项独立合成指令", "论文乙"), false, ignored -> { }));
            assertEquals(Advisor.Delivery.ACCEPTED, accepted.delivery());
            assertTrue(accepted.usageLimited());
            assertTrue(StudioAccounts.priorityHint(advisor.profiles()).contains("第 2 位"));
            assertEquals(original, advisor.selectedAccount().orElseThrow());
            assertEquals(7, turns.size(), "An explicit quota error is not a disconnect");
            var second = turns.getLast();
            assertEquals("POST /v1/responses", second.request());
            assertEquals(List.of(bearer), second.authorization());
            assertNotNull(second.clientId());
            assertFalse(second.clientId().isBlank());
            assertNotEquals(first.clientId(), second.clientId());
            assertEquals("论文乙", second.body().at("/input/0/content").textValue());
            assertFalse(second.body().toString().contains("论文甲"));
            var beforeRecovery = List.copyOf(turns);

            SyntheticAccounts.open(profile).move(other, 0);
            advisor.resumeAfterUsageCheck(original);
            assertFalse(advisor.usageLimited());
            assertEquals(original, advisor.selectedAccount().orElseThrow());
            assertEquals(other, advisor.profiles().getFirst().id());
            assertTrue(StudioAccounts.priorityHint(advisor.profiles()).contains("首选第 1 位"));
            assertEquals(List.of(bearer, bearer), catalogs);
            assertEquals(beforeRecovery, turns);
        } finally {
            server.stop(0);
        }
    }
}
