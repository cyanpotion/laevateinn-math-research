package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.StudioLanguage;
import com.xenoamess.cyan_potion.laevateinn.codexaudit.ApprovalSession;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class CodexExtensionsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration WAIT = Duration.ofSeconds(4);
    private static final String ANSWER = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"answer","phase":"final_answer","text":"OK"}}}
            """;
    private static final String SLEEP = """
            {"type":"sleep","id":"timer","durationMs":3600000}""";
    private static final String COLLAB = """
            {"type":"collabAgentToolCall","id":"call","tool":"wait","status":"completed","senderThreadId":"T","receiverThreadIds":["child"],"prompt":null,"agentsStates":{"child":{"status":"completed","message":"private answer"}}}""";
    private static final String CHILD = """
            {"type":"subAgentActivity","id":"child-item","kind":"interacted","agentThreadId":"child","agentPath":"private path","questions":[{"question":"private question"}]}""";
    private static final String IMAGE = """
            {"type":"imageGeneration","id":"image","status":"completed","result":"private image data","revisedPrompt":"private prompt"}""";
    private static final List<String> ITEMS = List.of(SLEEP, COLLAB, CHILD, IMAGE,
            """
            {"type":"hookPrompt","id":"hook","fragments":[{"hookRunId":"r","text":"private instruction"}]}""",
            """
            {"type":"imageView","id":"view","path":"private path"}""");
    private static final String NOTICES = """
            {"method":"skills/changed","params":{}}
            {"method":"app/list/updated","params":{"data":[{"installUrl":"private url","pluginDisplayNames":["private plugin"]}]}}
            {"method":"hook/started","params":{"threadId":"T","turnId":"A","run":{"id":"r","source":"plugin","status":"running","sourcePath":"private path"}}}
            {"method":"hook/completed","params":{"threadId":"T","turnId":"A","run":{"id":"r","status":"blocked","entries":[{"text":"private output"}]}}}
            {"method":"externalAgentConfig/import/progress","params":{"importId":"private job","itemTypeResults":[]}}
            {"method":"externalAgentConfig/import/completed","params":{"importId":"private job","itemTypeResults":[{"itemType":"PLUGINS","failures":[{"message":"private error"}]}]}}
            """;
    private static final String DISPATCH = COLLAB.replace("\"wait\"", "\"sendMessage\"")
            .replace("\"prompt\":null", "\"prompt\":\"private dispatch\"");

    @TempDir Path root;
    private final List<String> activity = new ArrayList<>();
    private final List<String> text = new ArrayList<>();
    private final ResponseActivity preview = new ResponseActivity() {
        @Override public void activity(Phase phase) { }
        @Override public void accept(String delta) { text.add(delta); }
        @Override public void chatActivity(String action, String detail) {
            assertEquals("Codex", action);
            activity.add(detail);
        }
        @Override public void chatOpenedPages(List<String> pages) { fail("Extension reported a search"); }
    };

    private static String event(String phase, String item) {
        return """
                {"method":"item/%s","params":{"threadId":"T","turnId":"A","item":%s}}
                """.formatted(phase, item);
    }

    private static String terminal(String... items) {
        return """
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[%s]}}}
                """.formatted(String.join(",", items));
    }

    private CodexAppServer.Completion chat(String frames) throws Exception {
        activity.clear();
        text.clear();
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, frames)) {
            server.startChatThread("chosen", "Chat.", 0, 0);
            server.startTurn("Question", "high");
            var result = server.awaitCompletion(WAIT, preview);
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(2));
            return result;
        }
    }

    @Test void streamedAndSnapshotItemsShareOneDisplayAndNeverSupplyTextOrSearchEvidence() throws Exception {
        var fixtures = ITEMS.toArray(String[]::new);
        var streamed = new StringBuilder();
        for (String item : ITEMS) streamed.append(event("completed", item));
        for (var frames : List.of(streamed + ANSWER + terminal(), ANSWER + terminal(fixtures),
                streamed + ANSWER + terminal(fixtures))) {
            var result = chat(frames);
            assertTrue(result.successful());
            assertEquals("OK", result.text());
            assertEquals(List.of("OK"), text);
            assertTrue(result.searchSources().isEmpty());
            assertEquals(ITEMS.size(), activity.size());
            assertFalse(activity.toString().contains("private"));
            assertTranslated();
        }
        var noAnswer = chat(streamed + terminal(fixtures));
        assertEquals(CodexAppServer.FailureKind.NO_FINAL_ANSWER, noAnswer.failureKind());
        assertFalse(noAnswer.acceptedBeforeFailure());
        assertTrue(text.isEmpty());
    }

    private void assertTranslated() {
        var texts = StudioLanguage.chinese();
        var entries = texts.catalog().entries("zh-CN");
        assertTrue(texts.setLanguage("en"));
        for (String label : activity) {
            var key = entries.entrySet().stream()
                    .filter(e -> e.getKey().startsWith("caption.codex.extensions.") && e.getValue().text().equals(label))
                    .findFirst().orElseThrow().getKey();
            assertNotEquals(label, texts.get(key));
            assertFalse(texts.get(key).isBlank());
        }
        assertTrue(texts.missing().isEmpty());
    }

    @Test void appSkillHookAndImportChangesAreFixedBilingualNoticesOnly() throws Exception {
        assertTrue(chat(NOTICES + NOTICES + ANSWER + terminal()).successful());
        assertEquals(7, activity.size());
        assertFalse(activity.toString().contains("private"));
        assertTranslated();
        var denied = DISPATCH.replaceFirst("completed", "failed");
        assertTrue(chat(event("started", SLEEP) + event("started", COLLAB.replace("completed", "inProgress"))
                + event("completed", denied) + event("completed", IMAGE.replace("completed", "failed"))
                + ANSWER + terminal(SLEEP, COLLAB)).successful());
        assertEquals(6, activity.size());
        assertTranslated();
    }

    @Test void staleNoticesAndForeignChildFramesCannotBecomeTheCurrentPapersActivity() throws Exception {
        try (var pipe = new SyntheticCodexPipe()) {
            pipe.send(NOTICES);
            var child = (event("completed", CHILD) + ANSWER).replace("\"T\"", "\"child\"")
                    .replace("\"OK\"", "\"private child answer\"");
            var foreign = """
                    {"method":"hook/completed","params":{"threadId":"other","turnId":"A","run":{"id":"r","status":"completed"}}}
                    {"method":"hook/completed","params":{"threadId":"T","turnId":"old","run":{"id":"r","status":"completed"}}}
                    {"method":"app/list/updated","params":{"threadId":"other","data":[]}}
                    {"method":"app/list/updated","params":{"accountId":"other","data":[]}}
                    {"method":"skills/changed","accountId":"other","params":{}}
                    {"method":"externalAgentConfig/import/progress","params":{"paperId":"other","importId":"private","itemTypeResults":[]}}
                    {"method":"hook/started","params":{"accountId":"other","threadId":"T","turnId":"A","run":{"id":"r","status":"running"}}}
                    {"method":"item/completed","params":{"threadId":"child","turnId":"A","item":{"type":"agentMessage","phase":"final_answer","delivery":"async","questions":[{"question":"private question"}],"text":"secret"}}}
                    """;
            try (var server = pipe.open(root, child + foreign + ANSWER + terminal())) {
                server.startChatThread("chosen", "Chat.", 0, 0);
                server.startTurn("Question", "high");
                assertEquals("OK", server.awaitCompletion(WAIT, preview).text());
                assertEquals(List.of("OK"), text);
                assertTrue(activity.isEmpty());
                assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(2));
            }
        }
    }

    @Test void extensionsCannotDispatchMessagesGrantExecutionOrWriteFiles() throws Exception {
        for (String item : List.of(DISPATCH, DISPATCH.replaceFirst("completed", "inProgress"),
                DISPATCH.replace("sendMessage", "spawnAgent"), DISPATCH.replace("sendMessage", "unknownTool"),
                COLLAB.replace("\"senderThreadId\":\"T\"", "\"senderThreadId\":\"child\""),
                IMAGE.replace("\"result\":", "\"savedPath\":\"private path\",\"result\":"),
                SLEEP.replace("3600000", "43200001"), SLEEP.replace("sleep", "unknownExtension"))) {
            for (String frames : List.of(event("started", item) + ANSWER + terminal(), ANSWER + terminal(item))) {
                var result = chat(frames);
                assertEquals(CodexAppServer.FailureKind.UNEXPECTED_TOOL, result.failureKind());
                assertTrue(result.text().isEmpty());
                assertFalse(activity.toString().contains("private"));
            }
        }
    }

    @Test void disabledExtensionsCannotBeInvokedBySendingANotificationWithAnRpcId() throws Exception {
        String request = """
                {"id":"extension","method":"hook/started","params":{"threadId":"T","turnId":"A","run":{"id":"r","status":"running"}}}
                """;
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, request + ANSWER + terminal())) {
            server.startChatThread("chosen", "Chat.", 0, 0);
            server.startTurn("Question", "high");
            assertTrue(server.awaitCompletion(WAIT, preview).successful());
            assertTrue(activity.isEmpty());
            assertEquals("extension", pipe.sent(2).path("id").textValue());
            assertEquals(-32601, pipe.sent(2).at("/error/code").intValue());
        }
    }

    @Test void independentReviewDoesNotPublishExtensionsOrSendReviewEvidenceToAChild() throws Exception {
        var childAccess = """
                {"id":"child","method":"item/tool/call","params":{"threadId":"child","turnId":"A","callId":"read","namespace":"research_tools","tool":"read_evidence","arguments":{"path":"article.txt","offset":null,"length":null}}}
                """;
        for (String request : List.of("", childAccess)) {
            try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root,
                    NOTICES + event("completed", CHILD) + request + ANSWER + terminal())) {
                server.enableResearchTools(ResearchTools.reviewEvidence(Map.of("article.txt", "private text"), () -> true));
                server.startRoundThread("chosen", "Review.");
                server.startTurn("Review", "high");
                var result = server.awaitCompletion(WAIT, new ResponseActivity() {
                    @Override public boolean stageReply() { return true; }
                    @Override public void activity(Phase phase) { }
                    @Override public void accept(String delta) { }
                    @Override public void chatActivity(String action, String detail) { fail("Review leaked activity"); }
                });
                assertEquals(request.isEmpty(), result.successful());
                assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(2));
            }
        }
    }

    @Test void approvalReplayAppliesTheSamePolicyAndRejectsEventsFromAnotherRegistration() throws Exception {
        var scope = new ApprovalSession.Scope(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        try (var audit = new ApprovalSession(scope, "T", "A")) {
            for (String item : ITEMS) audit.observe(JSON.readTree(event("completed", item)));
            audit.observe(JSON.readTree(terminal(ITEMS.toArray(String[]::new))));
            assertTrue(audit.isCurrent(audit.report()));
            audit.observe(JSON.readTree(event("started", DISPATCH)));
            assertTrue(audit.report().findings().contains(ApprovalSession.Finding.UNEXPECTED_TOOL));
            assertFalse(audit.report().toString().contains("private"));
        }
        try (var audit = new ApprovalSession(scope, "T", "A")) {
            var other = new ApprovalSession.Scope(scope.paperId(), UUID.randomUUID(), scope.attemptId());
            audit.observe(other, JSON.readTree(event("completed", CHILD)));
            assertTrue(audit.report().findings().contains(ApprovalSession.Finding.WRONG_SCOPE));
        }
    }

    @Test void nativeWaitExtendsOnlyTheMatchingIdleClockUntilCompletion() throws Exception {
        var now = new AtomicLong();
        try (var pipe = new SyntheticCodexPipe(); var rpc = new CodexStdio(pipe, WAIT, now::get)) {
            pipe.send("""
                    {"id":1,"result":{"turn":{"id":"A"}}}
                    """ + event("started", SLEEP));
            rpc.request("turn/start", Map.of("threadId", "T"));
            rpc.event(WAIT.toNanos());
            now.set(Duration.ofMinutes(45).toNanos());
            var next = new FutureTask<>(() -> rpc.event(WAIT.toNanos()));
            Thread.startVirtualThread(next);
            assertThrows(TimeoutException.class, () -> next.get(60, TimeUnit.MILLISECONDS));
            pipe.send(event("completed", SLEEP));
            next.get(2, TimeUnit.SECONDS);
            now.addAndGet(Duration.ofMinutes(31).toNanos());
            var timeout = assertThrows(CodexExchangeException.class, () -> rpc.event(Long.MAX_VALUE));
            assertEquals(CodexExchangeException.Reason.DEADLINE, timeout.reason());
        }
    }

    @Test void duplicateOrForeignWaitCannotRenewTheTimer() throws Exception {
        var now = new AtomicLong();
        try (var pipe = new SyntheticCodexPipe(); var rpc = new CodexStdio(pipe, WAIT, now::get)) {
            pipe.send("""
                    {"id":1,"result":{"turn":{"id":"A"}}}
                    """ + event("started", SLEEP));
            rpc.request("turn/start", Map.of("threadId", "T"));
            rpc.event(WAIT.toNanos());
            now.set(Duration.ofMinutes(45).toNanos());
            pipe.send(event("started", SLEEP) + event("started", SLEEP).replace("\"T\"", "\"other\""));
            rpc.event(WAIT.toNanos());
            rpc.event(WAIT.toNanos());
            now.set(Duration.ofMinutes(91).toNanos());
            var timeout = assertThrows(CodexExchangeException.class, () -> rpc.event(Long.MAX_VALUE));
            assertEquals(CodexExchangeException.Reason.DEADLINE, timeout.reason());
        }
    }

    @Test void aNativeRetryCanInterruptALongWaitWithoutExtendingIdleTimeRepeatedly() throws Exception {
        var now = new AtomicLong();
        String retry = """
                {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":true}}
                """;
        try (var pipe = new SyntheticCodexPipe(); var rpc = new CodexStdio(pipe, WAIT, now::get)) {
            pipe.send("""
                    {"id":1,"result":{"turn":{"id":"A"}}}
                    """ + event("started", SLEEP));
            rpc.request("turn/start", Map.of("threadId", "T"));
            rpc.event(WAIT.toNanos());
            now.set(Duration.ofMinutes(45).toNanos());
            pipe.send(retry);
            rpc.event(WAIT.toNanos());
            now.set(Duration.ofMinutes(65).toNanos());
            var next = new FutureTask<>(() -> rpc.event(WAIT.toNanos()));
            Thread.startVirtualThread(next);
            assertThrows(TimeoutException.class, () -> next.get(60, TimeUnit.MILLISECONDS));
            pipe.send(retry);
            next.get(2, TimeUnit.SECONDS);
            now.set(Duration.ofMinutes(76).toNanos());
            var timeout = assertThrows(CodexExchangeException.class, () -> rpc.event(Long.MAX_VALUE));
            assertEquals(CodexExchangeException.Reason.DEADLINE, timeout.reason());
        }
    }
}
