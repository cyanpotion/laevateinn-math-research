package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Receipt;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.StreamCause;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.StreamStop;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
final class ResponsesResearchReceiptTest {
    private static final String START = """
            data: {"type":"response.created","sequence_number":0,"response":{"id":"resp_research"}}

            data: {"type":"response.in_progress","sequence_number":1,"response":{"id":"resp_research"}}

            data: {"type":"response.output_text.delta","sequence_number":2,"delta":"PRIVATE_PREVIEW"}

            data: {"type":"keepalive","sequence_number":99}

            """;
    private static final String BUSY_START = """
            data: {"type":"response.created","sequence_number":0,"response":{"id":"resp_research"}}

            data: {"type":"response.output_item.done","sequence_number":1,"output_index":0,
            data: "item":{"type":"web_search_call","id":"ws_first","status":"completed",
            data: "action":{"type":"search","sources":[{"type":"url","url":"https://example.test/provisional"}]}}}

            data: {"type":"response.output_text.delta","sequence_number":2,"output_index":1,"delta":"PRIVATE_BUSY_PREVIEW"}

            """;
    private static final String END = """
            data: {"type":"response.completed","sequence_number":3,"response":{"id":"resp_research","status":"completed",
            data: "usage":{"input_tokens":10,"output_tokens":2},"output":[
            data: {"type":"web_search_call","status":"completed","action":{"type":"search",
            data: "sources":[{"type":"url","url":"https://example.test/journal"}]}},
            data: {"type":"message","role":"assistant","status":"completed","content":[
            data: {"type":"output_text","text":"PRIVATE_ANSWER"}]}]}}

            """;

    @Test void longStreamsCheckpointSparinglyAndFlushOnCancellation(@TempDir Path profile) throws Exception {
        UUID request = UUID.randomUUID();
        try {
            try (var monitor = new ResponsesResearchProvider.Monitor(profile, request)) {
                monitor.receipt(new Receipt(UUID.randomUUID(), "", "resp_other", 33));
                assertTrue(BudgetLog.response(profile, request).isEmpty());
                for (int i = 0; i < 128; i++) monitor.receipt(new Receipt(request, "", "resp_round", i));
                assertEquals(0, BudgetLog.response(profile, request).orElseThrow().sequenceNumber());
                monitor.receipt(new Receipt(request, "", "resp_round", 128));
                monitor.receipt(new Receipt(request, "", "resp_round", 129));
                monitor.receipt(new Receipt(request, "", "resp_round", 127));
                monitor.receipt(new Receipt(request, "", "resp_other", 400));
                assertEquals(128, BudgetLog.response(profile, request).orElseThrow().sequenceNumber());
                Thread.currentThread().interrupt();
            }
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertEquals(new Receipt(request, "", "resp_round", 129), BudgetLog.response(profile, request).orElseThrow());
    }

    @ParameterizedTest
    @CsvSource({"1,true,false", "1,true,true", "2,true,false", "2,true,true", "6,false,false", "6,false,true"})
    void oneRoundKeepsItsLastVerifiedPositionWithoutChangingSettlement(int attempts, boolean complete,
                                                                      boolean blocked, @TempDir Path home) throws Exception {
        verify(attempts, complete, blocked, StreamCause.TRUNCATED_EVENT, "data: {\"type\":\"response.completed\"", home);
    }

    @ParameterizedTest
    @CsvSource({"server_error,STREAM_TEMPORARY,2,true", "missing_completion,STREAM_UNKNOWN_ERROR,2,true",
            "https://example.test/PRIVATE_CODE,STREAM_UNKNOWN_ERROR,2,true", "server_error,STREAM_TEMPORARY,6,false"})
    void failedFrameRetainsThePreviousPositionAndEachNewPostHasItsOwnTicket(
            String code, StreamCause cause, int attempts, boolean complete, @TempDir Path home) throws Exception {
        verify(attempts, complete, false, cause, """
                data: {"type":"response.failed","sequence_number":3,"response":{"id":"resp_research","status":"failed","error":{
                data: "code":"%s","message":"PRIVATE_MESSAGE","param":"PRIVATE_PARAM"}}}

                """.formatted(code), home, complete ? cause : StreamCause.RETRIES_EXHAUSTED);
    }

    @ParameterizedTest
    @CsvSource({"invalid_prompt,REQUEST_REJECTED", "server_is_overloaded,BUSY",
            "insufficient_quota,LIMIT_REPORTED", "content_policy_violation,POLICY_REJECTED"})
    void terminalFailuresKeepOnlyTheFixedReason(String code, StreamCause reason, @TempDir Path home) throws Exception {
        verify(1, false, false, StreamCause.STREAM_UNKNOWN_ERROR, """
                data: {"type":"response.failed","sequence_number":3,"response":{"id":"resp_research","status":"failed",
                data: "error":{"code":"%s","message":"PRIVATE_MESSAGE"}}}

                """.formatted(code), home, reason);
    }

    private static String failedResponse(String code, boolean retryAfter) {
        return """
                data: {"type":"response.failed","sequence_number":3,"response":{"id":"resp_research","status":"failed",
                data: "error":{"code":"%s","message":"PRIVATE_MESSAGE","headers":{%s}}}}

                """.formatted(code, retryAfter ? "\"Retry-After\":\"0\"" : "");
    }

    @ParameterizedTest
    @CsvSource({"server_is_overloaded,true,true,BUSY", "policy_capacity_unavailable,true,true,BUSY",
            "server_is_overloaded,false,false,BUSY", "policy_capacity_unavailable,false,false,BUSY",
            "flex_unavailable,true,false,BUSY", "content_policy_violation,true,false,POLICY_REJECTED"})
    void onlyRetryableCapacityFailuresWithAnExplicitDelayCanContinue(
            String code, boolean retryAfter, boolean resume, StreamCause reason, @TempDir Path home) throws Exception {
        verify(resume ? 2 : 1, resume, false, reason, failedResponse(code, retryAfter), home);
    }

    @Test void aCapacityRetryHintCannotOverrideAUsagePauseInAnotherWindow(@TempDir Path home) throws Exception {
        verify(1, false, false, StreamCause.BUSY, failedResponse("server_is_overloaded", true), home,
                StreamCause.BUSY, false, true);
    }

    @Test void cleanEofCanReconnectButDoneAloneStops(@TempDir Path home) throws Exception {
        verify(2, true, false, StreamCause.MISSING_COMPLETION, "", Files.createDirectory(home.resolve("eof")));
        verify(1, false, false, StreamCause.MISSING_COMPLETION, "data: [DONE]\n\n",
                Files.createDirectory(home.resolve("done")));
    }

    @Test void beforeTheFirstCursorAStopIsDiagnosticOnlyEvenAcrossReconnects(@TempDir Path home) throws Exception {
        verify(1, false, false, StreamCause.MISSING_COMPLETION, "data: [DONE]\n\n",
                Files.createDirectory(home.resolve("done")), StreamCause.MISSING_COMPLETION, true);
        verify(2, true, false, StreamCause.TRUNCATED_EVENT, "data: {\"private\":\"PRIVATE_PREVIEW\"",
                Files.createDirectory(home.resolve("retry")), StreamCause.TRUNCATED_EVENT, true);
        verify(1, false, true, StreamCause.MISSING_COMPLETION, "data: [DONE]\n\n",
                Files.createDirectory(home.resolve("blocked")), StreamCause.MISSING_COMPLETION, true);
    }

    private static void verify(int attempts, boolean complete, boolean blocked, StreamCause cause,
                               String interrupted, Path home) throws Exception {
        verify(attempts, complete, blocked, cause, interrupted, home, cause);
    }

    private static void verify(int attempts, boolean complete, boolean blocked, StreamCause cause,
                               String interrupted, Path home, StreamCause last) throws Exception {
        verify(attempts, complete, blocked, cause, interrupted, home, last, false);
    }

    private static void verify(int attempts, boolean complete, boolean blocked, StreamCause cause,
                               String interrupted, Path home, StreamCause last, boolean beforeCursor) throws Exception {
        verify(attempts, complete, blocked, cause, interrupted, home, last, beforeCursor, false);
    }

    private static void verify(int attempts, boolean complete, boolean blocked, StreamCause cause,
                               String interrupted, Path home, StreamCause last, boolean beforeCursor,
                               boolean pause) throws Exception {
        Path profile = Files.createDirectory(home.resolve("profile"));
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        Path records = profile.resolve("research-session-receipts");
        if (blocked) Files.writeString(records, "unrelated");
        var request = UUID.randomUUID();
        var posts = new CopyOnWriteArrayList<String>();
        var bodies = new CopyOnWriteArrayList<String>();
        var registration = new AtomicReference<UUID>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                posts.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
                        + exchange.getRequestHeaders().getFirst("X-Client-Request-Id"));
                bodies.add(new String(exchange.getRequestBody().readAllBytes(), UTF_8));
                if (pause && posts.size() == 1) SyntheticAccounts.open(profile).markUsageLimited(registration.get());
                String start = beforeCursor ? "" : cause == StreamCause.BUSY ? BUSY_START : START;
                String body = complete && posts.size() == attempts ? START + END : start + interrupted;
                byte[] bytes = body.replace("resp_research", "resp_research_" + posts.size()).getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.getResponseHeaders().set("x-request-id", "req_PRIVATE_HEADER");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try (var room = new ResearchSession(home, profile, false,
                SyntheticAdvisor.open(home, profile, server.getAddress().getPort()))) {
            room.accounts.refresh.close();
            var owner = room.advisor.addAccount("合成账号");
            registration.set(owner);
            room.advisor.login(owner);
            assertTrue(room.advisor.followPriority());
            var model = new Model("chosen", "Test", List.of("high"));
            room.advisor.seedModels(room.advisor.profiles().getFirst(), List.of(model));
            room.advisor.select("chosen", "high");
            var card = room.notebook.topics().add("Trees", "How many leaves can a finite tree have?");
            var paper = room.notebook.startReviewed(card, "", 2, Notebook.Harness.DIRECT).id();
            try (var channel = new StudioChannel(room, paper, profile, 70, 2)) {
                var message = new Message("PRIVATE_RULES", "PRIVATE_MANUSCRIPT");
                if (complete) {
                    var result = channel.sendObserved(request, message, true, false, 2);
                    assertEquals("PRIVATE_ANSWER", result.text());
                    assertEquals(List.of("https://example.test/journal"), result.searchSources());
                } else {
                    var error = assertThrows(ResearchPilot.Unavailable.class,
                            () -> channel.send(request, message, true, false, 2));
                    assertEquals(beforeCursor ? ResearchPilot.Delivery.UNKNOWN : ResearchPilot.Delivery.ACCEPTED,
                            error.delivery());
                    if (pause) assertTrue(room.advisor.usageLimited());
                    else assertEquals(ResearchPilot.Unavailable.Issue.valueOf(last.name()), error.issue());
                }
            }
        } finally {
            server.stop(0);
        }
        assertEquals(attempts, posts.size());
        assertEquals(attempts, posts.stream().distinct().count());
        assertEquals("POST /v1/responses " + request, posts.getFirst());
        if (complete && cause == StreamCause.BUSY) {
            var json = new JsonMapper();
            var original = json.readTree(bodies.getFirst());
            var next = json.readTree(bodies.getLast());
            assertEquals("required", next.path("tool_choice").textValue());
            assertEquals(original.path("instructions"), next.path("instructions"));
            assertEquals(original.at("/input/0"), next.at("/input/0"));
            assertEquals(3, next.path("input").size());
            assertEquals("assistant", next.at("/input/1/role").textValue());
            // The unfinished POST supplies leads, but only the successful response supplies answer and citations.
            String draft = next.at("/input/1/content").textValue();
            assertTrue(draft.contains("PRIVATE_BUSY_PREVIEW"));
            assertTrue(draft.contains("https://example.test/provisional"));
            assertEquals("user", next.at("/input/2/role").textValue());
            assertFalse(next.at("/input/2/content").asText().isBlank());
            assertFalse(bodies.getLast().contains("PRIVATE_MESSAGE"));
            assertFalse(next.has("previous_response_id"));
        }
        var ledger = BudgetLog.load(profile);
        assertEquals(attempts, ledger.receipts().size());
        if (blocked) assertEquals("unrelated", Files.readString(records));
        if (beforeCursor && !blocked) {
            String report = new StudioBudget(profile).report(null);
            assertTrue(report.contains("结果未知 1 次"));
            assertTrue(report.contains(complete
                    ? "直连中断 · 回复流在事件中途结束 · 当时允许自动接续 · 重连见第 2 笔"
                    : "直连中断 · 未收到成功完成事件 · 当时不允许自动接续 · 未见重连记录"));
            assertFalse(report.contains(request.toString()));
            assertEquals(ledger, BudgetLog.load(profile));
        }
        for (int i = 0; i < attempts; i++) {
            var settled = ledger.receipts().get(i);
            var id = UUID.fromString(settled.request().requestId());
            assertEquals("POST /v1/responses " + id, posts.get(i));
            boolean answered = complete && i == attempts - 1;
            var unfinished = beforeCursor ? Outcome.UNKNOWN : Outcome.FAILED;
            assertEquals(answered ? Outcome.COMPLETED : unfinished, settled.usage().outcome());
            assertEquals(answered ? 10 : -1, settled.usage().inputTokens());
            assertEquals(answered ? 2 : -1, settled.usage().outputTokens());
            assertEquals(i == 0 ? null : UUID.fromString(ledger.receipts().get(i - 1).request().requestId()),
                    settled.reconnectOf());
            if (blocked) continue;
            var stop = BudgetLog.responseStop(profile, id);
            if (answered) assertTrue(stop.isEmpty());
            else assertEquals(new StreamStop(id, i + 1 < attempts ? cause : last, i + 1 < attempts || pause),
                    stop.orElseThrow());
            if (beforeCursor && !answered) {
                assertTrue(BudgetLog.response(profile, id).isEmpty());
            } else {
                var value = BudgetLog.response(profile, id).orElseThrow();
                assertEquals(new Receipt(id, "", "resp_research_" + (i + 1), answered ? 3 : 2), value);
                assertFalse(value.toString().contains("resp_research"));
            }
            String row = Files.readString(records.resolve(id.toString()));
            assertFalse(row.contains("PRIVATE"));
            assertFalse(row.contains("synthetic-"));
            assertFalse(row.contains("example.test"));
        }
    }
}
