package com.xenoamess.cyan_potion.laevateinn;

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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class StudioAccountsRecoveryTest {
    @Test @Timeout(30)
    void manualRecoveryOnlyRefreshesTheOriginalCatalogEvenAfterReordering(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var turns = new CopyOnWriteArrayList<String>();
        var catalogs = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            try (exchange) {
                String auth = exchange.getRequestHeaders().getFirst("Authorization");
                String body;
                if (exchange.getRequestURI().getPath().equals("/v1/models")) {
                    catalogs.add(auth);
                    body = """
                            {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                            "supported_reasoning_levels":["xhigh"]}]}
                            """;
                } else {
                    turns.add(auth);
                    body = turns.size() == 1 ? ": keep-alive\n\n" : """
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
            assertEquals(List.of(bearer), turns);
            var accepted = assertThrows(Advisor.RoundFailure.class, () -> advisor.executeMeteredRound(original,
                    new Message("另一项独立合成指令", "论文乙"), false, ignored -> { }));
            assertEquals(Advisor.Delivery.ACCEPTED, accepted.delivery());
            assertTrue(accepted.usageLimited());
            assertTrue(StudioAccounts.priorityHint(advisor.profiles()).contains("第 2 位"));
            assertEquals(original, advisor.selectedAccount().orElseThrow());
            assertEquals(List.of(bearer, bearer), turns);

            SyntheticAccounts.open(profile).move(other, 0);
            advisor.resumeAfterUsageCheck(original);
            assertFalse(advisor.usageLimited());
            assertEquals(original, advisor.selectedAccount().orElseThrow());
            assertEquals(other, advisor.profiles().getFirst().id());
            assertTrue(StudioAccounts.priorityHint(advisor.profiles()).contains("首选第 1 位"));
            assertEquals(List.of(bearer, bearer), catalogs);
            assertEquals(List.of(bearer, bearer), turns);
        } finally {
            server.stop(0);
        }
    }
}
