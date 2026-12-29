package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Receipt;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Request;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
final class ToolContinuationStopTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TOOL = """
            data: {"type":"response.completed","sequence_number":1,"response":{"id":"resp_tool","status":"completed",
            data: "usage":{"input_tokens":11,"output_tokens":5},"output":[
            data: {"type":"function_call","namespace":"research_tools","name":"check","id":"fc_1",
            data: "call_id":"call_1","status":"completed","arguments":"{}"}]}}

            """;
    private static final String ANSWER = """
            data: {"type":"response.completed","sequence_number":2,"response":{"id":"resp_answer","status":"completed",
            data: "usage":{"input_tokens":17,"output_tokens":3},"output":[
            data: {"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"ok"}]}]}}

            """;

    private enum Start { NONE, ACCEPTED_WITHOUT_ID, CURSOR }
    private enum End { DONE, EOF, BAD_JSON, HTTP_418 }
    private record Post(UUID id, JsonNode input) { }

    @ParameterizedTest
    @CsvSource({
            "NONE,                DONE,     MISSING_COMPLETION",
            "ACCEPTED_WITHOUT_ID, DONE,     MISSING_COMPLETION",
            "CURSOR,              DONE,     MISSING_COMPLETION",
            "NONE,                EOF,      MISSING_COMPLETION",
            "ACCEPTED_WITHOUT_ID, EOF,      MISSING_COMPLETION",
            "CURSOR,              EOF,      MISSING_COMPLETION",
            "NONE,                BAD_JSON, PROTOCOL_INVALID",
            "NONE,                HTTP_418, HTTP_UNEXPECTED"
    })
    void theStopAndAnyReconnectBelongToTheToolFollowup(Start start, End end, String cause, @TempDir Path home)
            throws Exception {
        String prefix = switch (start) {
            case NONE -> "";
            case ACCEPTED_WITHOUT_ID -> "data: {\"type\":\"response.created\",\"response\":{}}\n\n";
            case CURSOR -> """
                    data: {"type":"response.created","sequence_number":0,"response":{"id":"resp_after_tool"}}

                    """;
        };
        String interruption = switch (end) {
            case DONE -> prefix + "data: [DONE]\n\n";
            case EOF -> prefix;
            case BAD_JSON -> "data: {\"type\":\"response.created\",\"response\":{\"id\":\"resp_PRIVATE\"}\n\n";
            case HTTP_418 -> "{\"error\":{\"code\":\"PRIVATE_CODE\",\"message\":\"PRIVATE_BODY\"}}";
        };
        boolean reconnect = end == End.EOF;
        var posts = new CopyOnWriteArrayList<Post>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> reply(exchange, 200, """
                {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list","supported_reasoning_levels":["high"]}]}
                """));
        server.createContext("/v1/responses", exchange -> {
            var id = UUID.fromString(exchange.getRequestHeaders().getFirst("X-Client-Request-Id"));
            posts.add(new Post(id, JSON.readTree(exchange.getRequestBody()).required("input")));
            switch (posts.size()) {
                case 1 -> reply(exchange, 200, TOOL);
                case 2 -> reply(exchange, end == End.HTTP_418 ? 418 : 200, interruption);
                default -> reply(exchange, 200, ANSWER);
            }
        });
        var calls = new AtomicInteger();
        var schema = JSON.createObjectNode().put("type", "object").put("additionalProperties", false);
        schema.putObject("properties");
        var tools = new ResearchTools(List.of(new ResearchTools.Definition("check", "Check", schema)),
                (name, arguments) -> "result-" + calls.incrementAndGet());
        var profile = home.resolve("profile");
        var first = UUID.randomUUID();
        server.start();
        try (var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort())) {
            var owner = advisor.addAccount("合成测试");
            advisor.login(owner);
            advisor.selectAccount(owner);
            var provider = new ResponsesResearchProvider(advisor, owner, profile);
            var request = new Request(first, new Message("Check", "Trees"), "gpt-6-astra", "high",
                    false, false, tools, true);
            var ticket = new StudioBudget(profile).begin(owner, "paper", 4, false, false, request.model(), first);
            try (var meter = new StudioToolPosts(ticket, () -> true, tools);
                 var session = provider.open(request)) {
                var control = meter.control(StudioExecution.Mode.DIRECT);
                if (reconnect) {
                    var result = session.execute(control);
                    assertEquals("ok", result.text());
                    meter.finish(new Usage(Outcome.COMPLETED, result.inputTokens(), result.outputTokens()));
                } else {
                    var failure = meter.failed(assertThrows(Unavailable.class, () -> session.execute(control)));
                    assertEquals(start == Start.NONE ? Delivery.UNKNOWN : Delivery.ACCEPTED, failure.delivery());
                    if (end == End.DONE) assertEquals(Unavailable.Issue.MISSING_COMPLETION, failure.issue());
                    assertFalse(failure.toString().contains("PRIVATE"));
                }
                assertEquals(reconnect ? 1 : 0, meter.reconnects());
            }
        } finally {
            server.stop(0);
        }

        assertEquals(1, calls.get());
        assertEquals(reconnect ? 3 : 2, posts.size());
        assertEquals(first, posts.getFirst().id());
        var rows = BudgetLog.load(profile).receipts();
        assertEquals(posts.stream().map(p -> p.id().toString()).toList(),
                rows.stream().map(r -> r.request().requestId()).toList());
        assertEquals(new Usage(Outcome.COMPLETED, 11, 5), rows.getFirst().usage());
        assertEquals(new Receipt(first, "", "resp_tool", 1), BudgetLog.response(profile, first).orElseThrow());
        assertTrue(BudgetLog.responseStop(profile, first).isEmpty());

        var second = posts.get(1);
        assertEquals("call_1", second.input().at("/2/call_id").textValue());
        assertEquals("result-1", second.input().at("/2/output").textValue());
        assertNull(rows.get(1).reconnectOf());
        assertEquals(new Usage(start == Start.NONE ? Outcome.UNKNOWN : Outcome.FAILED, -1, -1), rows.get(1).usage());
        var stop = BudgetLog.responseStop(profile, second.id()).orElseThrow();
        assertEquals(second.id(), stop.request());
        assertEquals(cause, stop.cause().name());
        assertEquals(reconnect, stop.reconnectAllowed());
        String diagnostic = Files.readString(profile.resolve("research-session-receipts").resolve(second.id().toString()));
        assertFalse(diagnostic.contains("PRIVATE"));
        assertFalse(diagnostic.contains("result-1"));
        var cursor = BudgetLog.response(profile, second.id());
        if (start == Start.CURSOR) assertEquals(new Receipt(second.id(), "", "resp_after_tool", 0), cursor.orElseThrow());
        else assertTrue(cursor.isEmpty());
        if (reconnect) {
            assertEquals(second.input(), posts.getLast().input());
            assertEquals(second.id(), rows.getLast().reconnectOf());
            assertEquals(new Usage(Outcome.COMPLETED, 17, 3), rows.getLast().usage());
            assertTrue(BudgetLog.responseStop(profile, posts.getLast().id()).isEmpty());
        }
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        try (exchange) {
            var bytes = body.getBytes(UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
