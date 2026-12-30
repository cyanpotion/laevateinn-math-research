package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Request;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class StudioToolRenewalBudgetTest {
    private static final String MODEL = "gpt-6-astra";
    private static final Usage SETTLED = new Usage(Outcome.COMPLETED, 11, 5);
    private static final String TOOL = """
            data: {"type":"response.completed","sequence_number":0,"response":{"id":"resp_tool","status":"completed",
            "usage":{"input_tokens":11,"output_tokens":5,"total_tokens":16},"output":[
            {"type":"function_call","namespace":"research_tools","name":"inspect","id":"fc_1",
            "call_id":"call_1","status":"completed","arguments":"{}"}]}}
            """.replace("\n", "") + "\n\n";

    @Test @Timeout(20)
    void deniedRenewalAfterAToolKeepsOnlyTheSettledPost(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var seed = SyntheticAccounts.open(profile);
        var owner = seed.add("Author");
        seed.login(owner);
        seed.disconnect();

        var expired = new AtomicBoolean();
        var events = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                events.add(exchange.getRequestMethod() + " " + exchange.getRequestHeaders().getFirst("X-Client-Request-Id"));
                exchange.getRequestBody().readAllBytes();
                byte[] body = TOOL.getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        var first = UUID.randomUUID();
        try (var advisor = SyntheticAdvisor.remembered(home, profile, server.getAddress().getPort(), id -> {
            if (!expired.get()) return SyntheticAccounts.Refresh.OK;
            events.add("renew " + id);
            return SyntheticAccounts.Refresh.EXPIRED;
        })) {
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model(MODEL, "Test", List.of("high"))));
            advisor.select(MODEL, "high");
            var schema = JsonNodeFactory.instance.objectNode().put("type", "object").put("additionalProperties", false);
            schema.putObject("properties");
            schema.putArray("required");
            var tools = new ResearchTools(List.of(new ResearchTools.Definition("inspect", "Inspect the paper", schema)),
                    (name, args) -> {
                        assertEquals(SETTLED, BudgetLog.load(profile).receipts().getFirst().usage());
                        events.add(name);
                        expired.set(true);
                        return "already-computed";
                    });
            var budget = new StudioBudget(profile);
            var ticket = budget.begin(owner, "paper", 4, false, MODEL, first);
            var request = new Request(first, new Message("Check", "Trees"), MODEL, "high", false, false, tools);
            try (var posts = new StudioToolPosts(ticket, () -> true, tools);
                 var session = new ResponsesResearchProvider(advisor, owner, profile).open(request)) {
                var control = posts.control(StudioExecution.Mode.DIRECT);
                var failure = posts.failed(assertThrows(Unavailable.class, () -> session.execute(control)));
                assertEquals(Delivery.ACCEPTED, failure.delivery());
                assertEquals(11, failure.inputTokens());
                assertEquals(5, failure.outputTokens());
                assertEquals(0, posts.reconnects());
            }
        } finally {
            server.stop(0);
        }

        assertEquals(List.of("POST " + first, "inspect", "renew " + owner), events);
        var rows = BudgetLog.load(profile).receipts();
        assertEquals(1, rows.size());
        var row = rows.getFirst();
        assertEquals(BudgetLog.request(owner, "paper", 4, false, MODEL, first), row.request());
        assertEquals(SETTLED, row.usage());
        assertNull(row.reconnectOf());
        assertEquals("resp_tool", BudgetLog.response(profile, first).orElseThrow().responseId());
        var report = new StudioBudget(profile).report("paper");
        assertTrue(report.contains("输入 11，输出 5"));
        assertTrue(report.contains("失败或拒绝 0 次，结果未知 0 次"));
    }
}
