package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** One native turn, several loopback POSTs. Codex replays even items from an unfinished POST. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
final class CodexSettledSearchProbeTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String FIRST = "https://example.org/first";
    private static final String SECOND = "https://example.org/second";
    private static final String TOOL = "fixture_lookup";
    private static final String ANSWER = "Final reply.";

    enum Trial {
        SETTLED, MIXED, TWO_SETTLED, UNFINISHED_TOOL, NO_USAGE, REPLAY_ONLY;

        int posts() {
            return switch (this) {
                case UNFINISHED_TOOL -> 2;
                case TWO_SETTLED -> 4;
                default -> 3;
            };
        }

        List<String> expected() {
            return switch (this) {
                case SETTLED, MIXED -> List.of(FIRST);
                case TWO_SETTLED -> List.of(FIRST, SECOND);
                default -> List.of();
            };
        }
    }

    @ParameterizedTest
    @EnumSource(Trial.class)
    void retryKeepsOnlyPagesFromSettledToolRounds(Trial trial, @TempDir Path root) throws Exception {
        var requests = new CopyOnWriteArrayList<JsonNode>();
        var calls = new CopyOnWriteArrayList<Integer>();
        var retries = new AtomicInteger();
        var schema = JSON.readTree("""
                {"type":"object","properties":{"number":{"type":"integer"}},"required":["number"],"additionalProperties":false}
                """);
        var tools = new ResearchTools(List.of(new ResearchTools.Definition(TOOL, "Local fixture", schema)), (name, args) -> {
            int number = args.path("number").asInt();
            calls.add(number);
            return "fixture-result-" + number;
        });
        CodexRoundProbeTest.runLocal(root, true, exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                CodexRoundProbeTest.stream(exchange, response(trial, requests.size()));
            }
        }, server -> {
            server.enableResearchTools(tools);
            server.startRoundThread("gpt-6-astra", "Use only the synthetic fixture.");
            server.startTurn("Check the example.", "high");
            var result = server.awaitCompletion(Duration.ofSeconds(45), new ResponseActivity() {
                @Override public void accept(String text) {}
                @Override public void activity(Phase phase) {
                    if (phase == Phase.RETRYING) retries.incrementAndGet();
                }
            });
            assertEquals(1, retries.get());
            assertEquals(trial.posts(), requests.size());
            assertEquals(trial == Trial.TWO_SETTLED ? List.of(1, 2) : List.of(1), calls);
            var input = requests.getLast().path("input");
            assertEquals(1, input.valueStream().filter(i -> "user".equals(i.path("role").asText())).count());
            for (int number : calls) {
                assertEquals(1, input.valueStream().filter(i -> "function_call_output".equals(i.path("type").asText())
                        && ("call_" + number).equals(i.path("call_id").asText())
                        && i.path("output").toString().contains("fixture-result-" + number)).count());
            }
            // Mere presence in the retry input cannot confer evidence, even for a fully paired page.
            var pages = input.valueStream().filter(i -> "web_search_call".equals(i.path("type").asText())
                            && "open_page".equals(i.at("/action/type").asText()))
                    .map(i -> i.at("/action/url").asText()).toList();
            assertEquals(trial == Trial.MIXED || trial == Trial.TWO_SETTLED ? List.of(FIRST, SECOND) : List.of(FIRST), pages);
            assertTrue(result.successful());
            assertEquals(ANSWER, result.text());
            assertEquals(trial.expected(), result.searchSources());
        });
    }

    private static String response(Trial trial, int post) throws IOException {
        var sse = new StringBuilder();
        var output = new ArrayList<JsonNode>();
        String id = "resp_" + post;
        event(sse, Map.of("type", "response.created", "response", Map.of("id", id, "status", "in_progress")));
        if (post == (trial == Trial.REPLAY_ONLY ? 2 : 1)) {
            web(sse, output, "ws_query", Map.of("type", "search", "query", "fixture", "queries", List.of("fixture")));
            web(sse, output, "ws_first", Map.of("type", "open_page", "url", FIRST));
        } else if (post == 2 && (trial == Trial.MIXED || trial == Trial.TWO_SETTLED)) {
            web(sse, output, "ws_second", Map.of("type", "open_page", "url", SECOND));
        }
        if (post == 1 || post == 2 && trial == Trial.TWO_SETTLED) {
            var call = JSON.createObjectNode().put("type", "function_call").put("namespace", "research_tools")
                    .put("id", "fc_" + post).put("call_id", "call_" + post).put("name", TOOL)
                    .put("arguments", "").put("status", "in_progress");
            item(sse, output, "added", call);
            item(sse, output, "done", call.put("status", "completed").put("arguments", "{\"number\":" + post + "}"));
            // The app-server executes this call even when the stream ends before response.completed.
            if (trial == Trial.UNFINISHED_TOOL) return sse.toString();
        } else {
            var message = JSON.createObjectNode().put("type", "message").put("id", "msg_" + post)
                    .put("role", "assistant").put("phase", "final_answer");
            var content = message.putArray("content");
            item(sse, output, "added", message);
            boolean cut = post < trial.posts();
            event(sse, Map.of("type", "response.output_text.delta", "item_id", "msg_" + post,
                    "output_index", output.size(), "content_index", 0, "delta", cut ? "Interrupted" : ANSWER));
            if (cut) return sse.toString();
            content.addObject().put("type", "output_text").put("text", ANSWER);
            item(sse, output, "done", message);
        }
        var response = JSON.createObjectNode().put("id", id).put("status", "completed");
        response.set("output", JSON.valueToTree(output));
        if (trial != Trial.NO_USAGE || post != 1) {
            var usage = response.putObject("usage").put("input_tokens", 113).put("output_tokens", 17).put("total_tokens", 130);
            usage.putObject("input_tokens_details").put("cached_tokens", 9);
            usage.putObject("output_tokens_details").put("reasoning_tokens", 3);
        }
        event(sse, Map.of("type", "response.completed", "response", response));
        return sse.toString();
    }

    private static void web(StringBuilder sse, List<JsonNode> output, String id, Map<String, ?> action) throws IOException {
        var call = JSON.createObjectNode().put("type", "web_search_call").put("id", id).put("status", "in_progress");
        item(sse, output, "added", call);
        for (String phase : List.of("in_progress", "searching", "completed")) {
            event(sse, Map.of("type", "response.web_search_call." + phase, "output_index", output.size(), "item_id", id));
        }
        call.put("status", "completed").set("action", JSON.valueToTree(action));
        item(sse, output, "done", call);
    }

    private static void item(StringBuilder sse, List<JsonNode> output, String phase, JsonNode item) throws IOException {
        event(sse, Map.of("type", "response.output_item." + phase, "output_index", output.size(), "item", item));
        if ("done".equals(phase)) output.add(item);
    }

    private static void event(StringBuilder sse, Map<String, ?> data) throws IOException {
        sse.append("data: ").append(JSON.writeValueAsString(data)).append("\n\n");
    }
}
