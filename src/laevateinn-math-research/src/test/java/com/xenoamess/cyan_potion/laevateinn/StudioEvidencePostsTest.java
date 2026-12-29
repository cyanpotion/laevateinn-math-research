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
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Request;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Result;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
final class StudioEvidencePostsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MODEL = "gpt-6-astra";
    private static final String CATALOG = """
            {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list","supported_reasoning_levels":["high"]}]}
            """;
    private static final String ANSWER = """
            {"type":"web_search_call","status":"completed","action":{"type":"search","sources":[
            {"type":"url","url":"https://example.test/source"}]}},
            {"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"Reviewed"}]}
            """;
    private static final Map<String, String> DOCUMENTS = Map.of("article.txt", "fixture-article",
            "Solution.lean", "fixture-solution", "claims.json", "fixture-withheld");

    private record Post(UUID id, JsonNode body) {
        @Override public String toString() { return "Evidence request"; }
    }

    private static String read(int id, String path) {
        return """
                {"type":"function_call","namespace":"research_tools","name":"read_evidence",
                "id":"fc_%d","call_id":"call_%d","status":"completed",
                "arguments":"{\\"path\\":\\"%s\\",\\"offset\\":0,\\"length\\":null}"}
                """.formatted(id, id, path);
    }

    private static String completed(int post, String items) {
        return """
                data: {"type":"response.completed","sequence_number":0,"response":{"id":"resp_%d","status":"completed",
                "usage":{"input_tokens":%d,"output_tokens":%d},"output":[%s]}}
                """.formatted(post, 10 * post, post, items).replace("\n", "") + "\n\n";
    }

    private static void reply(HttpExchange exchange, String body) throws IOException {
        try (exchange) {
            byte[] bytes = body.getBytes(UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void twoReadsShareOneResultPostAndRevocationStopsTheNextBatch(boolean revoke, @TempDir Path home) throws Exception {
        var active = new AtomicBoolean(true);
        var posts = new CopyOnWriteArrayList<Post>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> reply(exchange, CATALOG));
        server.createContext("/v1/responses", exchange -> {
            var id = UUID.fromString(exchange.getRequestHeaders().getFirst("X-Client-Request-Id"));
            posts.add(new Post(id, JSON.readTree(exchange.getRequestBody())));
            if (posts.size() == 1) {
                reply(exchange, completed(1, read(1, "article.txt") + "," + read(2, "Solution.lean")));
            } else {
                // The two approved outputs have arrived. Revoke before requesting another document.
                if (revoke) active.set(false);
                reply(exchange, completed(2, revoke && posts.size() == 2 ? read(3, "claims.json") : ANSWER));
            }
        });
        server.start();
        Path profile = home.resolve("profile");
        try (var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort())) {
            UUID owner = advisor.addAccount("合成审稿");
            advisor.login(owner);
            advisor.selectAccount(owner);
            var provider = new ResponsesResearchProvider(advisor, owner, profile);
            var tools = ResearchTools.reviewEvidence(DOCUMENTS, active::get);
            UUID first = UUID.randomUUID();
            var ticket = new StudioBudget(profile).begin(owner, "paper", 5, true, true, MODEL, first);
            var request = new Request(first, new Message("Review", "Trees"), MODEL, "high", true, true, tools, true);
            try (var meter = new StudioToolPosts(ticket, () -> true, tools);
                 var session = provider.open(request)) {
                var control = meter.control(StudioExecution.Mode.DIRECT);
                if (revoke) {
                    var stopped = meter.failed(assertThrows(Unavailable.class, () -> session.execute(control)));
                    assertEquals(Delivery.ACCEPTED, stopped.delivery());
                } else {
                    var result = session.execute(control);
                    assertEquals(new Result("Reviewed", List.of("https://example.test/source"), 20, 2), result);
                    meter.finish(new Usage(Outcome.COMPLETED, result.inputTokens(), result.outputTokens()));
                }
                assertEquals(0, meter.reconnects());
                assertEquals(2, posts.size());
                if (revoke) assertFalse(control.valid().getAsBoolean());
            }
            assertEquals(first, posts.getFirst().id());
            assertNotEquals(first, posts.getLast().id());
            for (var post : posts) assertTrue(post.body().path("parallel_tool_calls").booleanValue());
            assertFalse(posts.getFirst().body().toString().contains("fixture-"));
            assertFalse(posts.getLast().body().toString().contains("fixture-withheld"));
            var outputs = posts.getLast().body().path("input").valueStream()
                    .filter(item -> "function_call_output".equals(item.path("type").textValue())).toList();
            assertEquals(List.of("call_1", "call_2"), outputs.stream().map(o -> o.path("call_id").textValue()).toList());
            assertEquals(List.of("fixture-article", "fixture-solution"),
                    outputs.stream().map(o -> o.path("output").textValue()).toList());
            var rows = BudgetLog.load(profile).receipts();
            assertEquals(2, rows.size());
            for (int i = 0; i < rows.size(); i++) {
                UUID id = posts.get(i).id();
                assertEquals(BudgetLog.request(owner, "paper", 5, true, MODEL, id), rows.get(i).request());
                assertEquals(new Usage(Outcome.COMPLETED, 10 * (i + 1), i + 1), rows.get(i).usage());
                assertEquals("resp_" + (i + 1), BudgetLog.response(profile, id).orElseThrow().responseId());
            }
        } finally {
            server.stop(0);
        }
    }
}
