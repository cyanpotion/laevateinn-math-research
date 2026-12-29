package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable.Issue;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.ProtocolIssue;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Control;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Request;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Timeout(20)
class ResponsesResearchIssueTest {
    private static final String ANSWER = """
            {"type":"message","role":"assistant","status":"completed","content":[
            {"type":"output_text","text":"PRIVATE_ANSWER https://citation.example.test/paper"}]}
            """;
    // Five retries include 7.75 seconds of backoff, even on loopback.
    private static final Control READY = new Control(() -> true, () -> Duration.ofSeconds(15));
    private static final int ALL_ATTEMPTS = 1 + 5;
    private record Post(String id, String authorization, byte[] body) { }
    @TempDir Path home;

    @Test void everyAdvisorDiagnosticCanBeReportedByTheProvider() {
        for (var diagnostic : Advisor.Diagnostic.values()) {
            assertDoesNotThrow(() -> Issue.valueOf(diagnostic.name()), diagnostic.name());
        }
    }

    @Test void everyLocalProtocolIssueHasAnAdvisorDiagnosticAndAPlayerLabel() {
        for (var issue : ProtocolIssue.values()) {
            if (issue == ProtocolIssue.UNKNOWN) continue;
            var diagnostic = Advisor.Diagnostic.valueOf(issue.name());
            assertFalse(Issue.valueOf(diagnostic.name()).label().isBlank(), issue.name());
        }
    }

    private static String numberedPreview(int sequence) {
        return """
                data: {"type":"response.output_text.delta","sequence_number":%d,"delta":"PRIVATE_PREVIEW"}

                """.formatted(sequence);
    }

    private static Stream<Arguments> brokenStreams() {
        String first = numberedPreview(5);
        String created = "data: {\"type\":\"response.created\",\"response\":{\"id\":\"resp_PRIVATE_1\"}}\n\n";
        return Stream.of(
                arguments(Issue.SEQUENCE_MISSING, Delivery.ACCEPTED, first + completed(29, 8, ANSWER)),
                arguments(Issue.SEQUENCE_REPEATED, Delivery.ACCEPTED, first + numberedPreview(5)),
                arguments(Issue.SEQUENCE_REVERSED, Delivery.ACCEPTED, first + numberedPreview(4)),
                arguments(Issue.SEQUENCE_INVALID, Delivery.ACCEPTED, first + numberedPreview(-1)),
                arguments(Issue.SEQUENCE_INVALID, Delivery.UNKNOWN, numberedPreview(-1)),
                arguments(Issue.MALFORMED_JSON, Delivery.UNKNOWN, "data: {\"PRIVATE_BODY\":\n\n"),
                arguments(Issue.MISSING_EVENT_DATA, Delivery.UNKNOWN, "event: response.created\n\n"),
                arguments(Issue.CONFLICTING_EVENT, Delivery.UNKNOWN, "event: response.in_progress\n" + created),
                arguments(Issue.CONFLICTING_RESPONSE, Delivery.ACCEPTED, created + created.replace("_1", "_2")),
                arguments(Issue.INVALID_DELTA, Delivery.UNKNOWN,
                        "data: {\"type\":\"response.output_text.delta\",\"delta\":{}}\n\n"),
                arguments(Issue.INVALID_COMPLETION, Delivery.ACCEPTED,
                        "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\"}}\n\n"),
                arguments(Issue.INVALID_TOOL_CALL, Delivery.ACCEPTED,
                        created + "data: {\"type\":\"response.function_call_arguments.delta\",\"delta\":\"PRIVATE_TOOL\"}\n\n"));
    }

    @ParameterizedTest(name = "{0}, delivery {1}")
    @MethodSource("brokenStreams")
    void protocolFailuresPreserveAdmissionButCannotSupplyUsage(Issue issue, Delivery delivery, String events)
            throws Exception {
        verify(exchange -> reply(exchange, "text/event-stream", events), delivery, issue, -1, -1);
    }

    @Test void invalidAssistantRoleWithholdsTheMessageButKeepsVerifiedUsage() throws Exception {
        verify(completed(29, 8, ANSWER.replace("assistant", "user")), Issue.INVALID_MESSAGE, 29, 8);
    }

    @Test void invalidTextPartWithholdsTheMessageButKeepsVerifiedUsage() throws Exception {
        verify(completed(29, 8, ANSWER.replace("output_text", "PRIVATE_PART")), Issue.INVALID_TEXT_PART, 29, 8);
    }

    @Test void aForwardSequenceJumpAllowsRecoveryButCannotSupplyTheMissingCompletion() throws Exception {
        String events = numberedPreview(5) + numberedPreview(7);
        verify(exchange -> reply(exchange, "text/event-stream", events), Delivery.ACCEPTED,
                Issue.MISSING_COMPLETION, -1, -1, ALL_ATTEMPTS, "PRIVATE_PREVIEW".repeat(2));
    }

    @Test void aProtocolErrorOnTheFirstReconnectStopsFurtherAttemptsWithoutLosingAdmission() throws Exception {
        var first = new AtomicBoolean(true);
        verify(exchange -> reply(exchange, "text/event-stream",
                        first.getAndSet(false) ? numberedPreview(5) : "data: {\"PRIVATE_BODY\":\n\n"),
                Delivery.ACCEPTED, Issue.MALFORMED_JSON, -1, -1, 2, "PRIVATE_PREVIEW");
    }

    @Test void droppedHeadersLeaveAllAttemptsUnconfirmed() throws Exception {
        verify(HttpExchange::close, Delivery.UNKNOWN, Issue.HEADERS_IO, -1, -1, ALL_ATTEMPTS, "");
    }

    @Test void aTruncatedHttpBodyWithOnlyAHeartbeatCannotConfirmAdmission() throws Exception {
        verify(exchange -> {
            try (exchange) {
                byte[] bytes = ": PRIVATE_HEARTBEAT\n\n".getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.getResponseHeaders().set("Connection", "close");
                exchange.sendResponseHeaders(200, bytes.length + 1);
                exchange.getResponseBody().write(bytes);
                exchange.getResponseBody().flush();
            }
        }, Delivery.UNKNOWN, Issue.TRUNCATED_BODY, -1, -1, ALL_ATTEMPTS, "");
    }

    @Test void aCleanEndAfterOnlyHeartbeatsLeavesAllAttemptsUnconfirmed() throws Exception {
        verify(exchange -> reply(exchange, "text/event-stream", ": PRIVATE_HEARTBEAT\n\n"),
                Delivery.UNKNOWN, Issue.MISSING_COMPLETION, -1, -1, ALL_ATTEMPTS, "");
    }

    @Test void doneAfterAnAdmittedPreviewCannotReplaceSuccessfulCompletion() throws Exception {
        verify("""
                data: {"type":"response.output_text.delta","response_id":"resp_PRIVATE_ID","delta":"PRIVATE_PREVIEW"}

                data: [DONE]

                """, Issue.MISSING_COMPLETION, -1, -1);
    }

    @Test void anUnterminatedCompletionEventCannotSupplyUsage() throws Exception {
        String admitted = "data: {\"type\":\"response.created\",\"response\":{}}\n\n";
        String events = admitted + completed(29, 8, ANSWER).stripTrailing();
        verify(exchange -> reply(exchange, "text/event-stream", events), Delivery.ACCEPTED,
                Issue.TRUNCATED_EVENT, -1, -1, ALL_ATTEMPTS, "");
    }

    @Test void anUnterminatedTailCannotUndoVerifiedUsageOrSupplyMissingSearchEvidence() throws Exception {
        verify(completed(29, 8, ANSWER) + "data: PRIVATE_TAIL", Issue.SEARCH_UNVERIFIED, 29, 8);
    }

    @ParameterizedTest
    @ValueSource(strings = {"headers_interrupted", "body_interrupted", "stream_stalled", "missing_completion",
            "sequence_gap", "invalid_delta", "malformed_json", "tool_failed", "invalid_arguments"})
    void serviceErrorsCannotMasqueradeAsLocalTransportFailures(String code) throws Exception {
        verify("""
                data: {"type":"response.created","response":{"status":"in_progress"}}

                data: {"type":"response.failed","error":{"code":"%s","message":"PRIVATE_ERROR"}}

                """.formatted(code), Issue.STREAM_UNKNOWN_ERROR, -1, -1);
    }

    @ParameterizedTest
    @CsvSource({"incomplete,invalid_delta", "completed,invalid_completion"})
    void aServiceSuppliedReasonCannotIdentifyALocalProtocolCheck(String type, String reason) throws Exception {
        verify("""
                data: {"type":"response.%s","response":{"status":"%s","output":[],
                data: "incomplete_details":{"reason":"%s","message":"PRIVATE_ERROR"}}}

                """.formatted(type, type, reason), Issue.PROTOCOL, -1, -1);
    }

    @Test void anAnswerAloneCannotEstablishSearch() throws Exception {
        verify(completed(3_000_000_000L, 17, ANSWER), Issue.SEARCH_UNVERIFIED, 3_000_000_000L, 17);
    }

    @Test void aFailedSearchKeepsItsCategoryWithoutCompletedUsage() throws Exception {
        verify("""
                data: {"type":"response.created","response":{"status":"in_progress"}}

                data: {"type":"response.web_search_call.failed","item_id":"PRIVATE_SEARCH","error":{"message":"PRIVATE_ERROR"}}

                """, Issue.SEARCH_UNVERIFIED, -1, -1);
    }

    @Test void aSearchEventWithoutAnErrorEnvelopeStillReportsUnverifiedSearch() throws Exception {
        verify("""
                data: {"type":"response.created","response":{"status":"in_progress"}}

                data: {"type":"response.web_search_call.incomplete","item_id":"PRIVATE_SEARCH"}

                """, Issue.SEARCH_UNVERIFIED, -1, -1);
    }

    @Test void explicitServiceFailureTakesPriorityOverTheSearchEvent() throws Exception {
        verify("""
                data: {"type":"response.created","response":{"status":"in_progress"}}

                data: {"type":"response.web_search_call.failed","error":{"code":"server_error","message":"PRIVATE_ERROR"}}

                """, Issue.STREAM_TEMPORARY, -1, -1);
    }

    @Test void aUrlInProseCannotSupplyTheMissingSearchSources() throws Exception {
        String search = """
                {"type":"web_search_call","status":"completed",
                 "action":{"type":"search","query":"PRIVATE_QUERY","sources":[]}}
                """;
        verify(completed(29, 8, search + "," + ANSWER), Issue.NO_SOURCE, 29, 8);
    }

    @Test void anIncompleteResponseCannotEstablishUsageEvenAfterAdmission() throws Exception {
        verify("""
                data: {"type":"response.created","response":{"status":"in_progress"}}

                data: {"type":"response.output_text.delta","delta":"PRIVATE_PREVIEW"}

                data: {"type":"response.incomplete","response":{"status":"incomplete",
                data: "incomplete_details":{"reason":"max_output_tokens"},"usage":{"input_tokens":41,"output_tokens":6}}}

                """, Issue.INCOMPLETE, -1, -1);
    }

    private static String completed(long input, long output, String items) {
        return """
                data: {"type":"response.completed","response":{"status":"completed",
                "usage":{"input_tokens":%d,"output_tokens":%d},"output":[%s]}}
                """.formatted(input, output, items).replace("\n", "") + "\n\n";
    }

    private void verify(String events, Issue issue, long input, long output) throws Exception {
        verify(exchange -> reply(exchange, "text/event-stream", events), Delivery.ACCEPTED, issue, input, output);
    }

    private void verify(HttpHandler handler, Delivery delivery, Issue issue, long input, long output) throws Exception {
        verify(handler, delivery, issue, input, output, 1, "");
    }

    private void verify(HttpHandler handler, Delivery delivery, Issue issue, long input, long output,
                        int attempts, String preview) throws Exception {
        var posts = new ConcurrentLinkedQueue<Post>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> reply(exchange, "application/json", """
                {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list","supported_reasoning_levels":["high"]}]}
                """));
        server.createContext("/v1/responses", exchange -> {
            posts.add(new Post(exchange.getRequestHeaders().getFirst("X-Client-Request-Id"),
                    exchange.getRequestHeaders().getFirst("Authorization"), exchange.getRequestBody().readAllBytes()));
            exchange.getResponseHeaders().set("x-request-id", "req_PRIVATE_REQUEST");
            handler.handle(exchange);
        });
        server.start();
        try (var advisor = SyntheticAdvisor.open(home, home.resolve("profile"), server.getAddress().getPort())) {
            var owner = advisor.addAccount("合成测试");
            advisor.login(owner);
            advisor.selectAccount(owner);
            var provider = new ResponsesResearchProvider(advisor, owner);
            var request = new Request(UUID.randomUUID(), new Message("Search", "PRIVATE_PAPER"),
                    "gpt-6-astra", "high", true, false);
            try (var session = provider.open(request)) {
                var failure = assertThrows(Unavailable.class, () -> session.execute(READY));
                assertEquals(delivery, failure.delivery());
                assertEquals(issue, failure.issue());
                assertEquals(input, failure.inputTokens());
                assertEquals(output, failure.outputTokens());
                assertFalse(failure.rateLimited());
                assertNull(failure.getCause());
                assertEquals(0, failure.getSuppressed().length);
                String diagnostic = failure + "\n" + failure.issue().label()
                        + (delivery == Delivery.ACCEPTED ? failure.issue().acceptedGap() : "");
                assertFalse(diagnostic.contains("PRIVATE_"));
                assertFalse(diagnostic.contains(request.id().toString()));
                assertFalse(diagnostic.contains(owner.toString()));
                assertFalse(diagnostic.contains("127.0.0.1"));
                assertFalse(diagnostic.contains("citation.example.test"));
                assertFalse(diagnostic.contains("max_output_tokens"));
                assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class, () -> session.execute(READY)).delivery());
            }
            assertEquals(attempts, posts.size());
            var json = new JsonMapper();
            for (int i = 0; i < attempts; i++) {
                var post = posts.remove();
                // This control has no per-POST budget tickets. It keeps the original trace and grant.
                assertEquals(request.id().toString(), post.id());
                assertTrue(("Bearer synthetic-" + owner).equals(post.authorization()));
                var sent = json.readTree(post.body());
                assertTrue(sent.path("stream").asBoolean());
                assertFalse(sent.path("store").asBoolean(true));
                assertFalse(sent.has("previous_response_id"));
                assertEquals("required", sent.path("tool_choice").textValue());
                assertEquals("web_search_call.action.sources", sent.at("/include/0").textValue());
                assertEquals("PRIVATE_PAPER", sent.at("/input/0/content").textValue());
                boolean continuing = i > 0 && !preview.isEmpty();
                assertEquals(continuing ? 3 : 1, sent.path("input").size());
                if (continuing) {
                    assertEquals("assistant", sent.at("/input/1/role").textValue());
                    assertEquals(preview, sent.at("/input/1/content").textValue());
                    assertEquals("user", sent.at("/input/2/role").textValue());
                    assertFalse(sent.at("/input/2/content").asText().isBlank());
                }
            }
        } finally {
            server.stop(0);
        }
    }

    private static void reply(HttpExchange exchange, String type, String body) throws IOException {
        try (exchange) {
            byte[] bytes = body.getBytes(UTF_8);
            exchange.getResponseHeaders().set("Content-Type", type);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
