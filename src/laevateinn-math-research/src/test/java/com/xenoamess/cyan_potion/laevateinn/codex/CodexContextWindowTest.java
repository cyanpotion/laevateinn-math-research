package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Observe the native app-server's classification after turn/start succeeded. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
@Timeout(90)
class CodexContextWindowTest {
    private static final String ERROR = """
            {"type":"invalid_request_error","code":"context_length_exceeded","message":"Synthetic failure.","param":"input"}""";
    private static final String CREATED = """
            data: {"type":"response.created","response":{"id":"resp_probe","status":"in_progress"}}

            """;
    private static final String FAILED = """
            data: {"type":"response.failed","response":{"id":"resp_probe","status":"failed","error":%s}}

            """.formatted(ERROR);
    private static final String PARTIAL = """
            data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"msg_probe","role":"assistant","phase":"final_answer","content":[]}}

            data: {"type":"response.output_text.delta","item_id":"msg_probe","output_index":0,"content_index":0,"delta":"unfinished"}

            """;
    private static final String TOOL = """
            data: {"type":"response.output_item.added","output_index":0,"item":{"type":"function_call","namespace":"research_tools","id":"fc_one","call_id":"call_one","name":"sample","arguments":"","status":"in_progress"}}

            data: {"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","namespace":"research_tools","id":"fc_one","call_id":"call_one","name":"sample","arguments":"{}","status":"completed"}}

            data: {"type":"response.completed","response":{"id":"resp_probe","status":"completed","output":[]}}

            """;

    private enum Case { HTTP_400, RESPONSE_FAILED, MESSAGE_DELTA, COMPLETED_TOOL, PRIOR_TURN }

    @ParameterizedTest @EnumSource(Case.class)
    void onlyWorkInTheFailingTurnProvesAcceptance(Case sample, @TempDir Path root) throws Exception {
        var posts = new AtomicInteger();
        var calls = new AtomicInteger();
        CodexRoundProbeTest.runLocal(root, exchange -> {
            try (exchange) {
                int n = posts.incrementAndGet();
                if (sample == Case.HTTP_400) {
                    byte[] bytes = ("{\"error\":" + ERROR + "}").getBytes(UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(400, bytes.length);
                    exchange.getResponseBody().write(bytes);
                } else if (sample == Case.PRIOR_TURN && n == 1) {
                    CodexRoundProbeTest.stream(exchange, CodexWebSearchProbeTest.chatResponse("previous", null, null));
                } else if (sample == Case.COMPLETED_TOOL && n == 1) {
                    CodexRoundProbeTest.stream(exchange, CREATED + TOOL);
                } else {
                    CodexRoundProbeTest.stream(exchange, CREATED + (sample == Case.MESSAGE_DELTA ? PARTIAL : "") + FAILED);
                }
            }
        }, server -> {
            var schema = JsonNodeFactory.instance.objectNode().put("type", "object").put("additionalProperties", false);
            schema.putObject("properties");
            schema.putArray("required");
            var grant = new ResearchTools(List.of(new ResearchTools.Definition("sample", "Return a value.", schema)),
                    (_, _) -> "value-" + calls.incrementAndGet());
            server.enableResearchTools(grant);
            // With a known window, 0.180.0 reports a full-window total even with zero input and output.
            server.startCoordinatorThread("gpt-6-astra", 128_000, 0);
            if (sample == Case.PRIOR_TURN) {
                server.startCoordinatorTurn("First task.", "Previous request.", "high", grant);
                assertEquals("previous", server.awaitCompletion(Duration.ofSeconds(30), _ -> {}).text());
            }
            server.startCoordinatorTurn("Current task.", "Current request.", "high", grant);
            var result = server.awaitCompletion(Duration.ofSeconds(30), _ -> {});
            assertEquals("failed", result.status());
            assertEquals("", result.text());
            assertEquals(-1, result.inputTokens());
            assertEquals(-1, result.outputTokens());
            assertEquals(sample == Case.MESSAGE_DELTA || sample == Case.COMPLETED_TOOL, result.acceptedBeforeFailure());
            assertEquals(sample == Case.COMPLETED_TOOL ? 1 : 0, calls.get());
            assertEquals(sample == Case.COMPLETED_TOOL || sample == Case.PRIOR_TURN ? 2 : 1, posts.get());
            assertEquals(CodexAppServer.FailureKind.CONTEXT_WINDOW_EXCEEDED, result.failureKind());
        });
    }

    @Test void bareErrorAndEofStillAllowNativeStreamRecovery(@TempDir Path root) throws Exception {
        var posts = new AtomicInteger();
        CodexRoundProbeTest.runLocal(root, exchange -> {
            try (exchange) {
                CodexRoundProbeTest.stream(exchange, posts.incrementAndGet() == 1 ? CREATED + """
                        data: {"type":"error","code":"context_length_exceeded","message":"Synthetic failure."}

                        """ : CodexWebSearchProbeTest.chatResponse("recovered", null, null));
            }
        }, server -> {
            server.startRoundThread("gpt-6-astra", "Local fixture.");
            server.startTurn("Read the sample.", "high");
            assertEquals("recovered", server.awaitCompletion(Duration.ofSeconds(30), _ -> {}).text());
        });
        assertEquals(2, posts.get());
    }
}
