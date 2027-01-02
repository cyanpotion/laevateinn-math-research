package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.StudioLanguage;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.FailureKind;
import com.xenoamess.cyan_potion.laevateinn.codexaudit.ApprovalSession;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Feed the actual stdio reader and compare it with offline, deny-only replay. */
@Timeout(20)
class CodexToolProtocolTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration WAIT = Duration.ofSeconds(5);
    private static final String ANSWER = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"done"}}}
            """;
    private static final String END = """
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;
    private static final String OUTPUT = """
            {"type":"functionCallOutput","name":"private","namespace":"private","id":"F","kind":"automation","isSteer":true,"output":"private"}""";
    private static final String COMMAND = """
            {"type":"commandExecution","id":"C","status":"declined","exitCode":-1,"durationMs":0,"aggregatedOutput":"private"}""";
    private static final String PATCH = """
            {"type":"fileChange","id":"P","status":"declined","changes":[{"path":"private","diff":"private"}]}""";
    private static final String CALL = """
            {"id":7,"method":"item/tool/call","params":{"threadId":"T","turnId":"A","callId":"c","tool":"fixture","namespace":"research_tools","arguments":{"n":1}}}
            """;
    private static final String DYNAMIC = """
            {"type":"dynamicToolCall","id":"c","tool":"fixture","namespace":"research_tools","arguments":{"n":1},"status":"completed","success":true}""";
    @TempDir Path root;

    private static ApprovalSession replay() {
        return new ApprovalSession(new ApprovalSession.Scope(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()),
                "T", "A");
    }

    private static String event(String method, String fields) {
        return "{\"method\":\"" + method + "\",\"params\":{\"threadId\":\"T\",\"turnId\":\"A\"," + fields + "}}\n";
    }

    private static String item(String data) {
        return event("item/completed", "\"completedAtMs\":101,\"item\":" + data);
    }

    private static String snapshot(String... data) {
        return END.replace("[]", "[" + String.join(",", data) + "]");
    }

    private static ResearchTools grant(ResearchTools.Handler handler) {
        var schema = JSON.createObjectNode().put("type", "object");
        return new ResearchTools(List.of(new ResearchTools.Definition("fixture", "Test", schema)), handler);
    }

    private static void start(CodexAppServer server) throws IOException {
        server.startRoundThread("chosen", "Synthetic instructions");
        server.startTurn("Question", "high");
    }

    private final List<String> events = new ArrayList<>();
    private final ResponseActivity observer = new ResponseActivity() {
        @Override public boolean stageReply() { return true; }
        @Override public void accept(String delta) { fail(delta); }
        @Override public void activity(Phase phase) { }
        @Override public void chatActivity(String action, String detail) {
            assertEquals("Codex", action);
            events.add(detail);
        }
    };

    private CodexAppServer.Completion run(String frames) throws IOException {
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, frames)) {
            start(server);
            return server.awaitCompletion(WAIT, observer);
        }
    }

    @Test void legacyAndModernRequestsReceiveIdenticalRefusalsOnBothPaths() throws Exception {
        String requests = """
                {"id":1,"method":"execCommandApproval","params":{"conversationId":"T","callId":"C","command":["private"],"cwd":"private","approvalId":null}}
                {"id":"1","method":"applyPatchApproval","params":{"conversationId":"T","callId":"P","fileChanges":{"private":{}},"grantRoot":"private"}}
                {"id":2,"method":"item/commandExecution/requestApproval","params":{"threadId":"T","turnId":"A","itemId":"C","startedAtMs":100}}
                {"id":"2","method":"item/fileChange/requestApproval","params":{"threadId":"T","turnId":"A","itemId":"P","startedAtMs":100}}
                {"id":3,"method":"item/permissions/requestApproval","params":{"threadId":"T","turnId":"A","itemId":"X","startedAtMs":100,"cwd":"private","permissions":{"network":{"enabled":true}}}}
                """;
        String terminal = snapshot(COMMAND, PATCH);
        try (var audit = replay(); var pipe = new SyntheticCodexPipe();
             var server = pipe.open(root, requests + ANSWER + terminal)) {
            start(server);
            assertEquals("done", server.awaitCompletion(WAIT, observer).text());
            int index = 2;
            for (String line : requests.lines().toList()) {
                var request = JSON.readTree(line);
                var reply = pipe.sent(index++);
                assertEquals(request.get("id"), reply.get("id"));
                assertEquals(JSON.<JsonNode>valueToTree(audit.decline(request)), reply);
                assertFalse(reply.toString().contains("private"));
                if (index <= 4) assertEquals("denied", reply.at("/result/decision/denied/rejection").textValue());
                else if (index <= 6) assertEquals("decline", reply.at("/result/decision").textValue());
                else assertEquals(JSON.readTree("{\"permissions\":{},\"scope\":\"turn\"}"), reply.path("result"));
                var resolved = JSON.readTree(event("serverRequest/resolved", "\"requestId\":" + request.path("id")));
                audit.observe(resolved);
                audit.observe(resolved);
            }
            audit.observe(JSON.readTree(terminal));
            assertEquals(5, audit.report().entries().size());
            assertEquals(-1, audit.report().entries().getFirst().startedAtMs());
            assertTrue(audit.isCurrent(audit.report()));
            assertFalse(audit.report().toString().contains("private"));
            assertTrue(audit.report().english().contains("All recorded requests were declined"));
            assertFalse(audit.report().english().contains("private"));
            assertTrue(audit.report().chinese().contains("均已拒绝"));
        }
    }

    @Test void aForeignLegacyRequestOrInvalidEnvelopeCannotBeReassigned() throws Exception {
        var wrong = JSON.readTree("""
                {"id":"private","method":"applyPatchApproval","params":{"conversationId":"other","callId":"P","fileChanges":{}}}
                """);
        try (var audit = replay()) {
            assertEquals("denied", JSON.valueToTree(audit.decline(wrong)).at("/result/decision/denied/rejection").textValue());
            assertTrue(audit.report().entries().isEmpty());
            assertTrue(audit.report().findings().contains(ApprovalSession.Finding.WRONG_SCOPE));
        }
        try (var pipe = new SyntheticCodexPipe(); var rpc = new CodexStdio(pipe)) {
            pipe.send("""
                    {"id":{"key":"private"},"method":"execCommandApproval","params":{}}
                    """);
            var failure = assertThrows(CodexExchangeException.class, () -> rpc.event(WAIT.toNanos()));
            assertEquals(CodexExchangeException.Reason.MALFORMED, failure.reason());
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(0));
        }
    }

    @Test void legacyReceiptsCanOmitTimestampsButStillRequireTheRightCallAndResolution() throws Exception {
        try (var audit = replay()) {
            audit.decline(JSON.readTree("""
                    {"id":9,"method":"execCommandApproval","params":{"conversationId":"T","callId":"C","command":["private"],"cwd":"private"}}
                    """));
            audit.observe(JSON.readTree(event("item/completed", "\"item\":" + COMMAND)));
            assertTrue(audit.report().needsReview());
            audit.observe(JSON.readTree(event("serverRequest/resolved", "\"requestId\":9")));
            audit.observe(JSON.readTree(END));
            assertTrue(audit.isCurrent(audit.report()));
            audit.observe(JSON.readTree(item(COMMAND.replace("-1", "0"))));
            assertTrue(audit.report().findings().contains(ApprovalSession.Finding.CONFLICT));
        }
    }

    @Test void scopedAndConnectionNoticesStayPublicAndCarryNoExecutionAuthority() throws Exception {
        String notices = event("item/autoApprovalReview/started", "\"review\":{\"status\":\"inProgress\"}")
                + event("item/autoApprovalReview/completed", "\"review\":{\"status\":\"approved\",\"rationale\":\"private\"}")
                + event("autoApprovalReview/strictReviewRequired", "\"startedAtMs\":100")
                + event("item/commandExecution/outputDelta", "\"delta\":\"\"")
                + event("item/commandExecution/terminalInteraction", "\"stdin\":\"\"")
                + event("item/fileChange/outputDelta", "\"delta\":\"\"")
                + event("item/fileChange/patchUpdated", "\"changes\":[{\"diff\":\"private\"}]")
                + event("item/commandExecution/outputDelta", "\"delta\":\"private\"").replace("\"A\"", "\"old\"")
                + """
                {"method":"guardianWarning","params":{"threadId":"T","message":"private"}}
                {"method":"command/exec/outputDelta","params":{"processId":"private","stream":"stdout","deltaBase64":"private"}}
                {"method":"process/outputDelta","params":{"processHandle":"private","stream":"stderr","deltaBase64":"private"}}
                {"method":"process/exited","params":{"processHandle":"private","exitCode":1,"stdout":"private","outputDrainTimedOut":true}}
                {"method":"fs/changed","params":{"watchId":"private","changedPaths":["private"]}}
                {"method":"windows/worldWritableWarning","params":{"samplePaths":["private"],"failedScan":true}}
                {"method":"windowsSandbox/setupCompleted","params":{"success":false,"error":"private"}}
                """;
        var result = run(notices + notices + item(OUTPUT) + snapshot(OUTPUT));
        assertEquals(FailureKind.NO_FINAL_ANSWER, result.failureKind());
        assertFalse(result.acceptedBeforeFailure());
        assertTrue(result.text().isEmpty());
        assertFalse(events.toString().contains("private"));
        assertTrue(events.contains("自动复核已通过。游戏未授予执行权限。"));
        assertTrue(events.contains("独立进程已退出，退出码非零"));
        assertTrue(events.contains("独立进程的输出不完整"));
        assertEquals(14, events.size());
        assertEquals(events.size(), events.stream().distinct().count());
        var catalog = StudioLanguage.chinese().catalog();
        for (String caption : events) {
            var key = catalog.entries("zh-CN").entrySet().stream()
                    .filter(entry -> entry.getKey().startsWith("caption.codex.tools.")
                            && caption.equals(entry.getValue().text())).findFirst().orElseThrow().getKey();
            assertFalse(catalog.entries("en").get(key).text().isBlank());
        }
    }

    @Test void declinesAndOutputItemsCanRepeatButExecutedCommandsAndWritesRemainBlocked() throws Exception {
        String start = event("item/started", "\"item\":{\"type\":\"commandExecution\",\"id\":\"C\",\"status\":\"inProgress\"}")
                + event("item/started", "\"item\":{\"type\":\"fileChange\",\"id\":\"P\",\"status\":\"inProgress\"}");
        assertEquals("done", run(start + item(COMMAND) + item(PATCH) + item(OUTPUT) + ANSWER
                + snapshot(COMMAND, PATCH, OUTPUT)).text());
        assertEquals(5, events.size());
        assertFalse(events.toString().contains("private"));
        for (String conflict : List.of(COMMAND.replace("-1", "0"), COMMAND.replace(":0,", ":123,"),
                PATCH.replace("declined", "completed"), COMMAND.replace("declined", "completed"))) {
            assertEquals(FailureKind.UNEXPECTED_TOOL, run(item(conflict) + ANSWER + END).failureKind());
            assertEquals(FailureKind.UNEXPECTED_TOOL, run(ANSWER + snapshot(conflict)).failureKind());
        }
    }

    @Test void executionTrafficContradictsARefusalEvenDuringReplay() throws Exception {
        for (String activity : List.of(event("item/commandExecution/outputDelta", "\"delta\":\"private\""),
                event("item/commandExecution/terminalInteraction", "\"stdin\":\"private\""),
                event("item/fileChange/outputDelta", "\"delta\":\"private\""))) {
            assertEquals(FailureKind.UNEXPECTED_TOOL, run(activity + ANSWER + END).failureKind());
            try (var audit = replay()) {
                audit.observe(JSON.readTree(activity));
                assertTrue(audit.report().findings().contains(ApprovalSession.Finding.UNEXPECTED_TOOL));
            }
        }
    }

    @Test void repeatedReceiptsDoNotInvokeAgainOrInvalidateAnAnswer() throws Exception {
        var calls = new AtomicInteger();
        String frames = CALL + item(DYNAMIC) + ANSWER + CALL + snapshot(DYNAMIC);
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, frames)) {
            server.enableResearchTools(grant((_, _) -> "ok" + calls.incrementAndGet()));
            start(server);
            assertEquals("done", server.awaitCompletion(WAIT, _ -> {}).text());
            assertEquals(1, calls.get());
            assertEquals("ok1", pipe.sent(2).at("/result/contentItems/0/text").textValue());
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(3));
        }
    }

    @Test void cancelledCallsAndNewIdsCannotReviveToolWorkAfterARetry() throws Exception {
        String cancelled = item(DYNAMIC.replace("completed", "failed").replace("true", "false"));
        String retry = event("error", "\"willRetry\":true");
        for (boolean ran : List.of(true, false)) {
            var calls = new AtomicInteger();
            String frames = (ran ? CALL : cancelled) + retry + ANSWER
                    + CALL.replace("\"id\":7", "\"id\":\"7\"") + cancelled + END;
            try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, frames)) {
                server.enableResearchTools(grant((_, _) -> "private" + calls.incrementAndGet()));
                start(server);
                assertEquals("done", server.awaitCompletion(WAIT, _ -> {}).text());
                assertEquals(ran ? 1 : 0, calls.get());
                var denied = pipe.sent(ran ? 3 : 2);
                assertEquals("7", denied.path("id").textValue());
                assertFalse(denied.at("/result/success").asBoolean(true));
                assertFalse(denied.toString().contains("private"));
            }
        }
    }

    @Test void aForgedSuccessOrReusedRpcIdCannotChangeTheGrantedOperation() throws Exception {
        for (String bad : List.of(CALL.replace("\"c\"", "\"new\""), CALL.replace(":1}", ":2}"),
                item(DYNAMIC.replace(":1}", ":2}")), item(DYNAMIC.replace("true", "false")),
                item(DYNAMIC.replace("\"c\"", "\"unseen\"")))) {
            var calls = new AtomicInteger();
            try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, CALL + bad + ANSWER + END)) {
                server.enableResearchTools(grant((_, _) -> "ok" + calls.incrementAndGet()));
                start(server);
                assertEquals(FailureKind.UNEXPECTED_TOOL, server.awaitCompletion(WAIT, _ -> {}).failureKind());
                assertEquals(1, calls.get());
            }
        }
    }

    @Test void aBrokenContinuationCheckCannotReturnAnErrorOrConsumeAQueuedAnswer() throws Exception {
        var active = new AtomicBoolean(true);
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, CALL + ANSWER + END)) {
            server.enableResearchTools(grant((_, _) -> {
                active.set(false);
                throw new IOException("private");
            }));
            start(server);
            var result = server.awaitCompletion(WAIT, _ -> {}, () -> {
                if (!active.get()) throw new IllegalStateException("private");
                return true;
            });
            assertEquals(FailureKind.INTERRUPTED, result.failureKind());
            assertTrue(result.acceptedBeforeFailure());
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(2));
            assertFalse(result.toString().contains("private"));
        }
    }

    @Test void sandboxAndPolicyFailuresUseOnlyPublicCategories() throws Exception {
        for (String reason : List.of("inferenceHookDenied", "cyberPolicy", "bioPolicy",
                "misalignmentPolicyViolation", "tooManyDenials", "sandboxError")) {
            String failure = event("error", "\"willRetry\":false,\"error\":{\"message\":\"private\",\"codexErrorInfo\":\""
                    + reason + "\"}");
            var result = run(failure + END);
            assertEquals(reason.equals("sandboxError") ? FailureKind.SANDBOX_ERROR : FailureKind.RESTRICTED,
                    result.failureKind());
            assertFalse(result.toString().contains("private"));
        }
    }
}
