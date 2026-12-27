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
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Control;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Request;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class ResponsesResearchIssueTest {
    private static final String ANSWER = """
            {"type":"message","role":"assistant","status":"completed","content":[
            {"type":"output_text","text":"PRIVATE_ANSWER https://citation.example.test/paper"}]}
            """;
    private static final Control READY = new Control(() -> true, () -> Duration.ofSeconds(10));
    @TempDir Path home;

    @Test void everyAdvisorDiagnosticCanBeReportedByTheProvider() {
        for (var diagnostic : Advisor.Diagnostic.values()) {
            assertDoesNotThrow(() -> Issue.valueOf(diagnostic.name()), diagnostic.name());
        }
    }

    @Test void droppedHeadersLeaveTheOnlyPostUnconfirmed() throws Exception {
        verify(HttpExchange::close, Delivery.UNKNOWN, Issue.HEADERS_IO, -1, -1);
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
        }, Delivery.UNKNOWN, Issue.TRUNCATED_BODY, -1, -1);
    }

    @Test void aCleanEndAfterOnlyHeartbeatsLeavesThePostUnconfirmed() throws Exception {
        verify(exchange -> reply(exchange, "text/event-stream", ": PRIVATE_HEARTBEAT\n\n"),
                Delivery.UNKNOWN, Issue.MISSING_COMPLETION, -1, -1);
    }

    @Test void doneAfterAnAdmittedPreviewCannotReplaceSuccessfulCompletion() throws Exception {
        verify("""
                data: {"type":"response.output_text.delta","response_id":"resp_PRIVATE_ID","delta":"PRIVATE_PREVIEW"}

                data: [DONE]

                """, Issue.MISSING_COMPLETION, -1, -1);
    }

    @Test void anUnterminatedCompletionEventCannotSupplyUsage() throws Exception {
        String admitted = "data: {\"type\":\"response.created\",\"response\":{}}\n\n";
        verify(admitted + completed(29, 8, ANSWER).stripTrailing(), Issue.TRUNCATED_EVENT, -1, -1);
    }

    @Test void anUnterminatedTrailingEventInvalidatesEvenTheCompletedUsage() throws Exception {
        verify(completed(29, 8, ANSWER) + "data: PRIVATE_TAIL", Issue.TRAILING_EVENT, -1, -1);
    }

    @Test void serviceErrorsCannotMasqueradeAsLocalTransportFailures() throws Exception {
        verify("""
                data: {"type":"response.created","response":{"status":"in_progress"}}

                data: {"type":"response.failed","error":{"code":"missing_completion","message":"PRIVATE_ERROR"}}

                """, Issue.SERVICE, -1, -1);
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

                """, Issue.SERVICE, -1, -1);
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
        var posts = new ConcurrentLinkedQueue<byte[]>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> reply(exchange, "application/json", """
                {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list","supported_reasoning_levels":["high"]}]}
                """));
        server.createContext("/v1/responses", exchange -> {
            posts.add(exchange.getRequestBody().readAllBytes());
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
            assertEquals(1, posts.size());
            var sent = new JsonMapper().readTree(posts.remove());
            assertTrue(sent.path("stream").asBoolean());
            assertFalse(sent.path("store").asBoolean(true));
            assertFalse(sent.has("previous_response_id"));
            assertEquals("required", sent.path("tool_choice").textValue());
            assertEquals("web_search_call.action.sources", sent.at("/include/0").textValue());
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
