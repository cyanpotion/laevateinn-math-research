package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.FailureKind;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class CodexRpcRecoveryTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration WAIT = Duration.ofSeconds(3);
    private static final String FINAL = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"answer"}}}
            """;
    private static final String DONE = """
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;
    @TempDir Path root;

    @ParameterizedTest
    @CsvSource({
            "turn/start,-32600,serverShuttingDown,SERVER_SHUTTING_DOWN",
            "turn/start,-32601,serverShuttingDown,METHOD_NOT_FOUND",
            "turn/start,-32602,input_too_large,INPUT_TOO_LONG",
            "turn/steer,-32602,input_too_large,INPUT_TOO_LONG",
            "thread/start,-32602,input_too_large,INVALID_PARAMS",
            "turn/start,-32602,private,INVALID_PARAMS",
            "turn/start,-32603,private,INTERNAL_ERROR",
            "turn/start,-32001,private,OVERLOADED",
            "turn/steer,-1,turnTransition,TURN_TRANSITION",
            "turn/start,-32600,turnTransition,TURN_TRANSITION",
            "turn/start,4294934694,input_too_large,UNKNOWN",
            "turn/start,-7777,private,UNKNOWN"
    })
    void onlySanitizedCategoriesLeaveThePipe(String method, long code, String tag, CodexRpcError expected)
            throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        try (var rpc = new CodexStdio(wire)) {
            wire.send(JSON.writeValueAsString(Map.of("id", 1, "error", Map.of("code", code, "message", "private",
                    "data", Map.of("input_error_code", tag, "reason", tag, "credential", "private")))) + "\n");
            var error = assertThrows(CodexExchangeException.class, () -> rpc.request(method, Map.of()));
            assertEquals(CodexExchangeException.Reason.REJECTED, error.reason());
            assertEquals(expected, error.rpcError());
            assertEquals(expected, error.afterCompletedTool().rpcError());
            assertEquals(expected == CodexRpcError.INPUT_TOO_LONG, error.inputTooLong());
            assertFalse((error + error.rpcError().notice()).contains("private"));
            assertNull(error.getCause());
            assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(1));
        }
    }

    @ParameterizedTest
    @CsvSource({"-32600,review,private,REVIEW", "-32602,compact,private,COMPACT",
            "-32600,newKind,private,INVALID_REQUEST", "-32600,'',no active turn to steer,NO_ACTIVE_TURN",
            "-32602,'',expected active turn id `A` but found `private`,EXPECTED_TURN_MISMATCH",
            "-32600,'',expected active turn id `A` but found `private` suffix,INVALID_REQUEST",
            "-32602,'',cannot steer a review turn,REVIEW", "-32001,'',private,OVERLOADED"})
    void refusedSteerCanBeCorrectedOnTheSameTurnOnly(int code, String kind, String message, CodexRpcError expected)
            throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        try (var server = wire.openTurn(root)) {
            var turn = server.pendingTurn().orElseThrow();
            var data = kind.isEmpty() ? Map.of()
                    : Map.of("codexErrorInfo", Map.of("activeTurnNotSteerable", Map.of("turnKind", kind)));
            wire.send(JSON.writeValueAsString(Map.of("id", 4, "error",
                    Map.of("code", code, "message", message, "data", data))) + "\n");
            var error = assertThrows(CodexExchangeException.class, () -> server.steer("first"));
            assertEquals(expected, error.rpcError());
            assertTrue(error.rpcError().refused());
            assertFalse(error.toString().contains("private"));
            assertTrue(server.canAwait(turn));
            wire.send(FINAL + """
                    {"id":5,"result":{"turnId":"A"}}
                    """ + FINAL.replace("\"answer\"", "\"fresh\"") + DONE);
            server.steer("correction");
            assertEquals("fresh", server.awaitCompletion(WAIT, ignored -> {}).text());
            assertEquals("A", wire.sent(5).at("/params/expectedTurnId").textValue());
            assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(6));
        }
    }

    @Test void truncatedOrOverflowingStreamsCannotBeMistakenForRejections() throws Exception {
        for (boolean overflow : List.of(false, true)) {
            var source = overflow ? "{\"method\":\"item/started\"}\n".repeat(8193)
                    : "{\"id\":1,\"error\":{\"code\":-32001,\"message\":\"private";
            var wire = new CodexAppServerTest.FakeProcess() {
                @Override public java.io.InputStream getInputStream() {
                    return new java.io.ByteArrayInputStream(source.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
            };
            try (var rpc = new CodexStdio(wire)) {
                while (rpc.connected()) Thread.sleep(5);
                var failure = assertThrows(CodexExchangeException.class, rpc::requireConnected);
                assertEquals(overflow ? CodexExchangeException.Reason.OVERFLOW : CodexExchangeException.Reason.MALFORMED,
                        failure.reason());
                assertEquals(CodexRpcError.NONE, failure.rpcError());
                assertFalse(failure.toString().contains("private"));
                assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(0));
            }
        }
    }

    @Test void outOfOrderTerminalAndFailedAcknowledgementCannotPublishOrRestart() throws Exception {
        for (boolean early : List.of(false, true)) {
            var wire = new CodexAppServerTest.FakeProcess();
            try (var server = new CodexAppServer(new CodexStdio(wire), root)) {
                wire.thread(root, "readOnly");
                server.startThread("chosen");
                wire.send((early ? FINAL + DONE : "") + """
                        {"id":2,"result":{"turn":{"id":"A","status":"%s"}}}
                        """.formatted(early ? "inProgress" : "failed"));
                var failure = assertThrows(CodexExchangeException.class, () -> {
                    server.startTurn("input", "high");
                    server.awaitCompletion(WAIT, ignored -> fail());
                });
                assertEquals(CodexExchangeException.Reason.MALFORMED, failure.reason());
                assertTrue(server.pendingTurn().isEmpty());
                assertFalse(wire.isAlive());
                assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(2));
            }
        }
    }

    @Test void ambiguousReplyCannotValidateAnAnswerOrEnableAnotherSteer() throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        try (var server = wire.openTurn(root)) {
            wire.send("""
                    {"id":4,"error":{"code":-32603,"message":"private"}}
                    """ + FINAL + DONE);
            assertThrows(CodexExchangeException.class, () -> server.steer("keep"));
            assertThrows(IllegalStateException.class, () -> server.steer("no retry"));
            assertEquals(FailureKind.NO_FINAL_ANSWER, server.awaitCompletion(WAIT, ignored -> {}).failureKind());
            assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(5));
        }
    }

    @Test void scopedStatusAndPerResponseTelemetryAreNeitherAdmissionNorAccounting() throws Exception {
        String waiting = """
                {"method":"thread/status/changed","params":{"threadId":"T","status":{"type":"active","activeFlags":["waitingOnUserInput","private"]}}}
                """;
        String raw = """
                {"method":"rawResponse/completed","params":{"threadId":"T","turnId":"A","responseId":"resp_example","usage":{"totalTokens":99},"usageMetadata":{"private":true}}}
                """;
        var activity = new ArrayList<String>();
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, "")) {
            server.startChatThread("chosen", "Chat.", 0, 0);
            server.startTurn("Question", "high");
            pipe.send(waiting.replace("\"T\"", "\"other\"") + waiting + waiting
                    + waiting.replace("waitingOnUserInput", "waitingOnApproval")
                    + raw + raw + DONE);
            var result = server.awaitCompletion(WAIT, new ResponseActivity() {
                @Override public void activity(Phase phase) { activity.add(phase.name()); }
                @Override public void accept(String text) { fail(); }
                @Override public void chatActivity(String action, String detail) { activity.add(detail); }
            });
            assertEquals(List.of("CONNECTED", "正在等待玩家回答。", "正在等待审批。"), activity);
            assertEquals(FailureKind.NO_FINAL_ANSWER, result.failureKind());
            assertFalse(result.acceptedBeforeFailure());
            assertEquals(-1, result.inputTokens());
            assertEquals(-1, result.outputTokens());
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(2));
        }
    }

    @ParameterizedTest
    @CsvSource({"contextWindowExceeded,CONTEXT_WINDOW_EXCEEDED", "badRequest,BAD_REQUEST", "other,FAILED",
            "flexUnavailable,TEMPORARY", "policyCapacityUnavailable,TEMPORARY",
            "serverOverloaded,TEMPORARY", "internalServerError,TEMPORARY"})
    void notificationAndTerminalOnlyFailuresHaveTheSameClassification(String tag, FailureKind expected)
            throws Exception {
        var error = "{\"message\":\"private\",\"codexErrorInfo\":\"" + tag + "\"}";
        String notification = """
                {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":false,"error":%s}}
                """.formatted(error);
        String terminal = DONE.replace("\"completed\"", "\"failed\",\"error\":" + error);
        for (String events : List.of(notification + FINAL + DONE, terminal)) {
            var wire = new CodexAppServerTest.FakeProcess();
            try (var server = wire.openTurn(root)) {
                wire.send(events);
                var result = server.awaitCompletion(WAIT, ignored -> {});
                assertEquals(expected, result.failureKind());
                assertEquals("", result.text());
                assertFalse(result.toString().contains("private"));
                assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(4));
            }
        }
    }

    @Test void incompleteOrHiddenItemsAndUnanchoredSnapshotsCannotFinishTheTurn() throws Exception {
        String summary = DONE.replace("\"items\":[]", """
                "itemsView":"summary","items":[{"type":"agentMessage","id":"m","phase":"final_answer","text":"partial"}]""");
        for (String frames : List.of(summary, FINAL.replace("\"id\":\"m\"", "\"id\":\"m\",\"status\":\"incomplete\"") + DONE,
                FINAL.replace("\"id\":\"m\"", "\"id\":\"m\",\"moderation\":{\"moderated\":true}") + DONE)) {
            var wire = new CodexAppServerTest.FakeProcess();
            try (var server = wire.openTurn(root)) {
                wire.send(frames);
                var result = server.awaitCompletion(WAIT, ignored -> fail());
                assertEquals(FailureKind.NO_FINAL_ANSWER, result.failureKind());
                assertTrue(result.text().isEmpty());
            }
        }
    }
}
