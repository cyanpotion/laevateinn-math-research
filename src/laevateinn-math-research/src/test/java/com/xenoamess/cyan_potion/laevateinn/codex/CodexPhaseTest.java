package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.Completion;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.FailureKind;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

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
        String thread = new ObjectMapper().writeValueAsString(Map.of("id", 1, "result", Map.of(
                "thread", Map.of("id", "T"), "model", "chosen", "modelProvider", CodexProcess.PROVIDER,
                "cwd", work.toString(), "approvalPolicy", "never", "sandbox", Map.of("type", "readOnly"))));
        String turn = """
                {"id":2,"result":{"turn":{"id":"A"}}}
                """;
        var wire = new ByteArrayInputStream((thread + "\n" + turn + events).getBytes(StandardCharsets.UTF_8));
        var process = new Process() {
            @Override public InputStream getInputStream() { return wire; }
            @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
            @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
            @Override public int waitFor() { return 0; }
            @Override public int exitValue() { return 0; }
            @Override public void destroy() { }
        };
        try (var server = new CodexAppServer(new CodexStdio(process), work)) {
            server.startThread("chosen");
            server.startTurn("Question", "high");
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
    void errorsKeepStructuredCategoriesWithoutServerMessages() throws Exception {
        Completion usage = run(PREVIEW + FAILED.formatted("\"usageLimitExceeded\""));
        assertEquals(FailureKind.USAGE_LIMIT, usage.failureKind());
        assertEquals("", usage.text());
        assertFalse(usage.toString().contains("private"));
        assertEquals(FailureKind.AUTHORIZATION, run(FAILED.formatted("\"unauthorized\"")).failureKind());
        assertEquals(FailureKind.FAILED, run(FAILED.formatted("\"unknown\"")).failureKind());
        assertEquals(FailureKind.RATE_LIMIT, run(FAILED.formatted("\"rateLimitExceeded\"")).failureKind());
        Completion unavailable = run(FAILED.formatted("{\"httpConnectionFailed\":{\"httpStatusCode\":503}}"));
        assertEquals(FailureKind.TEMPORARY, unavailable.failureKind());
        assertEquals(503, unavailable.httpStatus());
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
