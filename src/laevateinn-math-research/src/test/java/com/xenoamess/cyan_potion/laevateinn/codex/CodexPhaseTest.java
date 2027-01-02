package com.xenoamess.cyan_potion.laevateinn.codex;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.Completion;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.ConnectionFailure;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.FailureKind;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CodexPhaseTest {
    private static final String PREVIEW = """
            {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"预览"}}
            """;
    private static final String COMPLETE = """
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed"}}}
            """;
    private static final String FAILED = """
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"failed",
            "error":{"message":"private error","codexErrorInfo":%s,"additionalDetails":"private data"}}}}
            """.strip().replace("\n", "") + "\n";
    private static final String ERROR = """
            {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":%s,
            "error":{"message":"private error","codexErrorInfo":"usageLimitExceeded"}}}
            """.strip().replace("\n", "") + "\n";
    private final StringBuilder preview = new StringBuilder();

    private static String message(String phase, String text) {
        return """
                {"method":"item/completed","params":{"threadId":"T","turnId":"A",
                "item":{"type":"agentMessage","phase":"%s","text":"%s"}}}
                """.strip().replace("\n", "").formatted(phase, text) + "\n";
    }

    private Completion run(String events) throws IOException {
        Path work = Path.of(".").toAbsolutePath().normalize();
        var wire = new CodexAppServerTest.FakeProcess();
        try (var server = wire.openTurn(work)) {
            wire.send(events);
            return server.awaitCompletion(Duration.ofSeconds(2), preview::append);
        }
    }

    @Test
    void onlyFinalAnswerCanFinishAPhasedTurn() throws Exception {
        Completion result = run(PREVIEW + message("commentary", "进展") + message("partial_answer", "阶段答案")
                + message("final_answer", "终稿") + message("commentary", "进展") + COMPLETE);
        assertEquals(new Completion("completed", "终稿"), result);
        assertTrue(result.successful());
        assertEquals("预览", preview.toString());
    }

    @Test
    void completionWithoutAFinalAnswerNeverUsesPreviewOrProgress() throws Exception {
        for (String events : new String[]{PREVIEW, message("commentary", "进展"), message("partial_answer", "阶段答案"),
                message("final_answer", " ")}) {
            Completion result = run(events + COMPLETE);
            assertFalse(result.successful());
            assertEquals(FailureKind.NO_FINAL_ANSWER, result.failureKind());
            assertEquals("", result.text());
        }
    }

    @Test
    void lostNewerAnswerCannotPromoteAnEarlierAnswerEvenWithASuccessfulTurn() throws Exception {
        String first = message("final_answer", "旧结论");
        String start = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"next","text":"","phase":"final_answer"}}}
                """;
        String delta = """
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"next","delta":"更正"}}
                """;
        for (String partial : new String[]{start, delta, start + delta}) {
            var result = run(first + partial + COMPLETE);
            assertEquals(FailureKind.NO_FINAL_ANSWER, result.failureKind());
            assertEquals("", result.text());
        }
        String revised = """
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"next","text":"更正后的结论","phase":"final_answer"}}}
                """;
        assertEquals("更正后的结论", run(first + start + delta + revised + COMPLETE).text());
    }

    @Test
    void textOnlyTurnRejectsToolActivityEvenWhenOneSourceOfEventsWasLost() throws Exception {
        String finalText = message("final_answer", "private");
        String event = """
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":%s}}
                """;
        for (String type : new String[]{"commandExecution", "fileChange", "mcpToolCall", "dynamicToolCall", "webSearch"}) {
            String item = "{\"type\":\"" + type + "\",\"id\":\"tool\",\"status\":\"completed\"}";
            String snapshot = COMPLETE.replace("\"status\"", "\"items\":[" + item + "],\"status\"");
            for (String events : new String[]{event.formatted(item) + finalText + COMPLETE, finalText + snapshot}) {
                Completion result = run(events);
                assertEquals(FailureKind.UNEXPECTED_TOOL, result.failureKind());
                assertEquals("", result.text());
            }
            assertTrue(run(event.formatted(item).replace("\"A\"", "\"previous\"") + finalText + COMPLETE).successful());
        }
        String declined = event.formatted("{\"type\":\"commandExecution\",\"id\":\"tool\",\"status\":\"declined\"}");
        assertTrue(run(declined + finalText + COMPLETE).successful());
    }

    @Test
    void reviewIsInformationalButCommandOutputIsExecutionEvidenceEvenWithoutAnItemBoundary() throws Exception {
        String review = """
                {"method":"item/autoApprovalReview/completed","params":{"threadId":"T","turnId":"A","review":{"status":"approved"}}}
                """;
        String output = """
                {"method":"item/commandExecution/outputDelta","params":{"threadId":"T","turnId":"A","itemId":"cmd","delta":"private"}}
                """;
        String answer = message("final_answer", "答复") + COMPLETE;
        assertTrue(run(review.replace("approved", "denied") + answer).successful());
        assertTrue(run(review + answer).successful());
        var result = run(review + output + PREVIEW + answer);
        assertEquals(FailureKind.UNEXPECTED_TOOL, result.failureKind());
        assertEquals("", result.text());
        assertTrue(preview.isEmpty());
    }

    @Test
    void errorsKeepStructuredCategoriesWithoutServerMessages() throws Exception {
        Completion usage = run(PREVIEW + FAILED.formatted("\"usageLimitExceeded\""));
        assertEquals(FailureKind.USAGE_LIMIT, usage.failureKind());
        assertEquals("", usage.text());
        assertFalse(usage.toString().contains("private"));
        assertEquals(FailureKind.AUTHORIZATION, run(FAILED.formatted("\"unauthorized\"")).failureKind());
        assertEquals(FailureKind.RESTRICTED, run(FAILED.formatted("\"inferenceHookDenied\"")).failureKind());
        assertEquals(FailureKind.FAILED, run(FAILED.formatted("\"unknown\"")).failureKind());
        assertEquals(FailureKind.RATE_LIMIT, run(FAILED.formatted("\"rateLimitExceeded\"")).failureKind());
        Completion unavailable = run(FAILED.formatted("{\"httpConnectionFailed\":{\"httpStatusCode\":503}}"));
        assertEquals(FailureKind.TEMPORARY, unavailable.failureKind());
        assertEquals(503, unavailable.httpStatus());
    }

    @Test
    void onlyKnownConnectionDetailsSurviveAnErrorWithOrWithoutHttpStatus() throws Exception {
        var http = run(FAILED.formatted("{\"httpConnectionFailed\":{\"httpStatusCode\":503}}"));
        assertEquals(ConnectionFailure.HTTP_CONNECTION, http.connectionFailure());
        assertEquals(FailureKind.TEMPORARY, http.failureKind());
        var connect = run(FAILED.formatted("{\"responseStreamConnectionFailed\":{}}"));
        assertEquals(ConnectionFailure.STREAM_CONNECTION, connect.connectionFailure());
        assertEquals(0, connect.httpStatus());
        assertFalse(connect.acceptedBeforeFailure());
        var dropped = run(PREVIEW + FAILED.formatted("""
                {"responseStreamDisconnected":{"httpStatusCode":999,"message":"https://private.invalid/"}}"""));
        assertEquals(ConnectionFailure.STREAM_DISCONNECTED, dropped.connectionFailure());
        assertEquals(0, dropped.httpStatus());
        assertTrue(dropped.acceptedBeforeFailure());
        assertEquals(-1, dropped.inputTokens());
        assertFalse(dropped.toString().contains("private"));
        var exhausted = run(FAILED.formatted("{\"responseTooManyFailedAttempts\":{\"httpStatusCode\":429}}"));
        assertEquals(ConnectionFailure.ATTEMPTS_EXHAUSTED, exhausted.connectionFailure());
        assertEquals(FailureKind.RATE_LIMIT, exhausted.failureKind());
        var unknown = run(FAILED.formatted("{\"private\":{\"httpStatusCode\":401}}"));
        assertEquals(ConnectionFailure.NONE, unknown.connectionFailure());
        assertEquals(0, unknown.httpStatus());
        assertEquals(FailureKind.FAILED, unknown.failureKind());
    }

    @Test
    void aSpecificDiagnosticSurvivesAnEmptyTerminalErrorButNotANativeRetry() throws Exception {
        String bad = ERROR.formatted(false).replace("usageLimitExceeded", "badRequest");
        String other = ERROR.formatted(false).replace("usageLimitExceeded", "other");
        String terminal = FAILED.formatted("\"other\"");
        assertEquals(FailureKind.BAD_REQUEST, run(bad + other + terminal).failureKind());
        assertEquals(FailureKind.FAILED, run(bad + ERROR.formatted(true) + terminal).failureKind());
        assertEquals(FailureKind.USAGE_LIMIT, run(ERROR.formatted(false) + bad + terminal).failureKind());
        assertEquals(FailureKind.USAGE_LIMIT, run(ERROR.formatted(false) + ERROR.formatted(true) + terminal).failureKind());
        String stream = ERROR.formatted(false).replace("\"usageLimitExceeded\"", "{\"responseStreamDisconnected\":{}}");
        assertEquals(ConnectionFailure.STREAM_DISCONNECTED,
                run(stream + FAILED.formatted("\"sandboxError\"")).connectionFailure());
        String info = "{\"activeTurnNotSteerable\":{\"turnKind\":\"%s\"}}";
        assertEquals(FailureKind.NOT_STEERABLE, run(FAILED.formatted(info.formatted("compact"))).failureKind());
        assertEquals(FailureKind.FAILED, run(FAILED.formatted(info.formatted("unknown"))).failureKind());
    }

    @Test
    void connectionNotificationCannotLeakAcrossRetriesOrTurns() throws Exception {
        String notification = ERROR.replace("\"usageLimitExceeded\"", "{\"responseStreamDisconnected\":{}}");
        var failure = run(notification.formatted(false) + FAILED.formatted("null"));
        assertEquals(ConnectionFailure.STREAM_DISCONNECTED, failure.connectionFailure());
        var terminal = FAILED.formatted("{\"responseStreamDisconnected\":{\"httpStatusCode\":null}}");
        assertEquals(ConnectionFailure.STREAM_DISCONNECTED,
                run(ERROR.formatted(false).replace("\"usageLimitExceeded\"", "null") + terminal).connectionFailure());
        assertEquals(FailureKind.USAGE_LIMIT, run(ERROR.formatted(false) + terminal).failureKind());
        String answer = message("final_answer", "答复") + COMPLETE;
        assertEquals(ConnectionFailure.NONE, run(notification.formatted(true) + answer).connectionFailure());
        assertEquals(ConnectionFailure.NONE, run(notification.formatted(false)
                .replace("\"A\"", "\"other\"") + answer).connectionFailure());
    }

    @Test
    void onlyABooleanRetrySignalCanSupersedeAnErrorNotification() throws Exception {
        for (String value : new String[]{"\"true\"", "1", "null"}) {
            Completion result = run(ERROR.formatted(value) + message("final_answer", "不应展示") + COMPLETE);
            assertEquals(FailureKind.USAGE_LIMIT, result.failureKind());
            assertEquals("", result.text());
        }
    }

    @Test
    void aRetryRequiresItsOwnAnswerEvenIfThePreviousStreamHadFinalText() throws Exception {
        String old = message("final_answer", "旧回复") + ERROR.formatted(true);
        assertEquals(FailureKind.NO_FINAL_ANSWER, run(old + PREVIEW + COMPLETE).failureKind());
        assertEquals("新回复", run(old + message("final_answer", "新回复") + COMPLETE).text());
    }

    @Test
    void notificationsAreScopedToTurnAndRetryableErrorsDoNotOverrideCompletion() throws Exception {
        assertEquals(FailureKind.USAGE_LIMIT, run(ERROR.formatted(false) + FAILED.formatted("null")).failureKind());
        assertEquals(FailureKind.AUTHORIZATION,
                run(ERROR.formatted(false) + FAILED.formatted("\"unauthorized\"")).failureKind());
        String answer = message("final_answer", "答复") + COMPLETE;
        assertTrue(run(ERROR.formatted(true) + answer).successful());
        assertTrue(run(ERROR.formatted(false).replace("\"A\"", "\"old\"") + answer).successful());
    }
}
