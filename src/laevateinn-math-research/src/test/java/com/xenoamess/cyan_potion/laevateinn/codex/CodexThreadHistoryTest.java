package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServerTest.FakeProcess;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.laevateinn.codex.CodexThreadHistory.Notice.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(12)
final class CodexThreadHistoryTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration WAIT = Duration.ofSeconds(5);
    private static final String DONE = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"Answer"}}}
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;
    private static final String QUEUED = """
            {"method":"thread/queue/changed","params":{"threadId":"T"}}
            """;

    @TempDir Path root;
    private final List<String> updates = new ArrayList<>();
    private BooleanSupplier queue;
    private final ResponseActivity display = new ResponseActivity() {
        @Override public void accept(String delta) { assertEquals("Answer", delta); }
        @Override public void activity(Phase phase) { }
        @Override public void chatActivity(String action, String detail) {
            if ("Codex".equals(action) || "压缩上下文".equals(action)) updates.add(detail);
        }
        @Override public void nativeQueue(BooleanSupplier clear) { queue = clear; }
    };

    private CodexAppServer start(FakeProcess pipe, CodexStdio rpc) throws IOException {
        var server = new CodexAppServer(rpc, root);
        pipe.send(JSON.writeValueAsString(Map.of("id", 1, "result", Map.of(
                "thread", Map.of("id", "T", "ephemeral", false, "projectId", "P"),
                "model", "chosen", "modelProvider", CodexProcess.PROVIDER, "cwd", root.toString(),
                "approvalPolicy", "never", "sandbox", Map.of("type", "readOnly")))) + "\n" + """
                {"method":"thread/started","params":{"thread":{"id":"other","name":"private"}}}
                {"method":"thread/started","params":{"thread":{"id":"T","name":"private","projectId":"P"}}}
                {"id":2,"result":{"turn":{"id":"A"}}}
                """);
        server.startChatThread("chosen", "Chat.", 0, 0);
        server.startTurn("Question", "high");
        return server;
    }

    private CodexAppServer.Completion chat(String frames) throws Exception {
        var pipe = new FakeProcess();
        try (var rpc = new CodexStdio(pipe); var server = start(pipe, rpc)) {
            pipe.send(frames);
            return server.awaitCompletion(WAIT, display);
        }
    }

    @Test void nativeMetadataIsScopedAndNeverBecomesAMessageOrPermission() throws Exception {
        String settings = JSON.writeValueAsString(Map.of("cwd", root.toString(), "model", "chosen",
                "modelProvider", CodexProcess.PROVIDER, "approvalPolicy", "never",
                "sandboxPolicy", Map.of("type", "readOnly", "networkAccess", false),
                "collaborationMode", Map.of("private", "do not show")));
        var result = chat("""
                {"method":"thread/readState/changed","params":{"threadId":"T","readState":{"revision":"r1","firstUnread":null}}}
                {"method":"thread/readState/changed","params":{"threadId":"T","readState":{"revision":"r1","firstUnread":null}}}
                {"method":"thread/readState/changed","params":{"threadId":"T","readState":{"revision":"r2","firstUnread":{"type":"turn","turnId":"A"}}}}
                {"method":"thread/name/updated","params":{"threadId":"T","threadName":"private"}}
                {"method":"thread/section/changed","params":{"threadId":"T","sectionId":"private"}}
                {"method":"thread/attachment/updated","params":{"threadId":"T","attachmentId":"private","attachmentType":"pdf","identityKey":"private","operation":"created"}}
                {"method":"thread/attachment/updated","params":{"threadId":"T","attachmentId":"private","attachmentType":"pdf","identityKey":"private","operation":"deleted"}}
                {"method":"thread/goal/updated","params":{"threadId":"T","turnId":"A","goal":{"threadId":"other","status":"active"}}}
                {"method":"thread/goal/updated","params":{"threadId":"T","turnId":"old","goal":{"threadId":"T","status":"active"}}}
                {"method":"thread/goal/updated","params":{"threadId":"T","turnId":"A","goal":{"threadId":"T","objective":"private","status":"active"}}}
                {"method":"thread/goal/cleared","params":{"threadId":"T"}}
                {"method":"thread/prediction/updated","params":{"threadId":"T","sourceTurnId":"old","result":{"type":"completed","text":"private"}}}
                {"method":"thread/prediction/updated","params":{"threadId":"T","sourceTurnId":"A","result":{"type":"completed","text":"private"}}}
                {"method":"thread/project/updated","params":{"threadId":"T","projectId":"P"}}
                {"method":"project/changed","params":{"projectId":"other","changeType":"deleted"}}
                {"method":"project/changed","params":{"projectId":"P","changeType":"updated"}}
                {"method":"thread/environment/connected","params":{"threadId":"T","environmentId":"private"}}
                {"method":"thread/environment/disconnected","params":{"threadId":"T","environmentId":"private"}}
                {"method":"thread/settings/updated","params":{"threadId":"T","threadSettings":%s}}
                {"method":"thread/unarchived","params":{"threadId":"T"}}
                {"method":"thread/archived","params":{"threadId":"other"}}
                {"method":"thread/queue/changed","params":{"threadId":"other"}}
                {"method":"thread/closed","params":{"threadId":"other"}}
                """.formatted(settings) + DONE);
        assertEquals("Answer", result.text());
        assertEquals(List.of(STARTED.label, READ.label, UNREAD.label, RENAMED.label, SECTION.label,
                ATTACHED.label, DETACHED.label, ACTIVE.label, CLEARED.label, PREDICTED.label, PROJECT_CONFIRMED.label,
                PROJECT_UPDATED.label, ENVIRONMENT_ON.label, ENVIRONMENT_OFF.label, SETTINGS.label, RESTORED.label), updates);
        assertTrue(queue.getAsBoolean());
        assertTrue(result.searchSources().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"thread/archived", "thread/deleted", "thread/closed", "thread/reverted",
            "thread/project/updated", "thread/settings/updated", "project/changed"})
    void invalidationRevokesTheGrantAndCannotAdoptLateReplies(String method) throws Exception {
        var result = chat("""
                {"method":"%s","params":{"threadId":"T","projectId":"%s","changeType":"deleted","threadSettings":{"approvalPolicy":"on-request","cwd":"private"}}}
                {"method":"thread/unarchived","params":{"threadId":"T"}}
                """.formatted(method, method.equals("project/changed") ? "P" : "other") + DONE);
        assertEquals(CodexAppServer.FailureKind.INTERRUPTED, result.failureKind());
        assertTrue(result.text().isEmpty());
        assertFalse(queue.getAsBoolean());
        assertFalse(updates.contains(RESTORED.label));
        assertFalse(updates.toString().contains("private"));
    }

    @Test void idleRevertOnOneConnectionDoesNotLeakToAnotherWithSameThreadId() throws Exception {
        var pipe = new FakeProcess();
        try (var rpc = new CodexStdio(pipe); var server = start(pipe, rpc)) {
            pipe.send(DONE);
            assertTrue(server.awaitCompletion(WAIT, display).successful());
            pipe.send("""
                    {"method":"thread/reverted","params":{"threadId":"T"}}
                    {"id":3,"result":{}}
                    """);
            rpc.request("config/read", Map.of());
            assertFalse(server.connected());
            assertFalse(queue.getAsBoolean());
            assertThrows(IOException.class, () -> server.startTurn("late", "high"));
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(3));
            assertTrue(chat(DONE).successful());
            assertTrue(queue.getAsBoolean());
            assertFalse(server.connected());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"result\":{\"data\":[{\"id\":\"q\",\"clientUserMessageId\":\"private\",\"input\":[]}],\"nextCursor\":\"1\"}}",
            "{\"result\":{\"data\":[],\"nextCursor\":\"1\"}}",
            "{\"error\":{\"code\":-32601,\"message\":\"private\"}}"})
    void nativeQueueNeverStartsOrImportsAnotherMessage(String reply) throws Exception {
        var pipe = new FakeProcess();
        try (var rpc = new CodexStdio(pipe); var server = start(pipe, rpc)) {
            pipe.send(QUEUED + "{\"id\":3," + reply.substring(1) + "\n" + DONE);
            assertEquals("Answer", server.awaitCompletion(WAIT, display).text());
            assertFalse(queue.getAsBoolean());
            assertFalse(server.connected());
            assertEquals("thread/queue/list", pipe.sent(2).path("method").textValue());
            assertEquals("T", pipe.sent(2).at("/params/threadId").textValue());
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(3));
            assertTrue(updates.contains(UNKNOWN.label) || updates.contains(OCCUPIED.label));
            assertFalse(updates.toString().contains("private"));
        }
    }

    @Test void authoritativeEmptyNativeQueueAllowsTheExistingLocalQueue() throws Exception {
        var result = chat(QUEUED + """
                {"id":3,"result":{"data":[],"nextCursor":null}}
                """ + DONE);
        assertTrue(result.successful());
        assertTrue(queue.getAsBoolean());
        assertTrue(updates.contains(EMPTY.label));
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    @Timeout(40)
    void bundledServerCanDrainAnIdleQueueBeforeTheGameListsIt() throws Exception {
        var posts = new java.util.concurrent.atomic.AtomicInteger();
        CodexRoundProbeTest.runLocal(root, exchange -> {
            try (exchange) {
                posts.incrementAndGet();
                exchange.sendResponseHeaders(400, -1);
            }
        }, server -> {
            // Only this fixture adds to a loaded thread. Game queue edits use an unloaded copy.
            var field = CodexAppServer.class.getDeclaredField("rpc");
            field.setAccessible(true);
            var rpc = (CodexStdio) field.get(server);
            String thread = server.startChatThread("gpt-5.4", "Offline queue test.", 0, 0);
            rpc.request("thread/queue/add", Map.of("threadId", thread,
                    "input", List.of(Map.of("type", "text", "text", "synthetic question")),
                    "clientUserMessageId", java.util.UUID.randomUUID().toString()));
            long changed = 0;
            while (true) {
                var event = rpc.event(WAIT.toNanos());
                if (event.history() == QUEUE) changed = event.sequence();
                if ("turn/completed".equals(event.body().path("method").textValue())) break;
            }
            assertTrue(changed > 0);
            rpc.history.refreshQueue(rpc, changed, display::chatActivity);
            assertTrue(updates.contains(UNKNOWN.label));
            assertFalse(rpc.history.canSubmit());
            assertThrows(CodexExchangeException.class, () -> server.startTurn("must not send", "high"));
        });
        assertEquals(1, posts.get());
    }

    @Test void anEmptiedNativeQueueMayAlreadyHaveStartedAnotherTurn() throws Exception {
        var pipe = new SyntheticCodexPipe();
        try (var rpc = new CodexStdio(pipe); var server = start(pipe, rpc)) {
            pipe.send(QUEUED);
            var result = new java.util.concurrent.FutureTask<>(() -> server.awaitCompletion(WAIT, display));
            Thread.startVirtualThread(result);
            assertEquals("thread/queue/list", pipe.pendingControl().path("method").textValue());
            pipe.send(QUEUED + """
                    {"id":3,"result":{"data":[],"nextCursor":null}}
                    {"id":4,"result":{"data":[],"nextCursor":null}}
                    """ + DONE + """
                    {"method":"turn/started","params":{"threadId":"T","turn":{"id":"native","status":"inProgress"}}}
                    """);
            assertEquals("Answer", result.get().text());
            assertFalse(queue.getAsBoolean());
            assertTrue(updates.contains(UNKNOWN.label));
            assertFalse(server.connected());
            assertThrows(IOException.class, () -> server.startTurn("late", "high"));
        }
    }

    @Test void anOldEmptyQueueReceiptCannotReleaseNewNativeWork() throws Exception {
        var pipe = new SyntheticCodexPipe();
        try (var rpc = new CodexStdio(pipe); var server = start(pipe, rpc)) {
            pipe.send(QUEUED);
            var result = new java.util.concurrent.FutureTask<>(() -> server.awaitCompletion(WAIT, display));
            Thread.startVirtualThread(result);
            assertEquals("thread/queue/list", pipe.pendingControl().path("method").textValue());
            pipe.send(QUEUED + """
                    {"id":3,"result":{"data":[],"nextCursor":null}}
                    {"id":4,"result":{"data":[{"id":"new"}],"nextCursor":null}}
                    """ + DONE);
            assertEquals("Answer", result.get().text());
            assertFalse(queue.getAsBoolean());
            assertTrue(updates.contains(OCCUPIED.label));
            assertFalse(updates.contains(EMPTY.label));
        }
    }

    @Test void disconnectAfterTheAnswerRetainsHistoryButWithholdsQueuedInput() throws Exception {
        var pipe = new SyntheticCodexPipe();
        try (var rpc = new CodexStdio(pipe); var server = start(pipe, rpc)) {
            pipe.send(QUEUED + DONE);
            var result = new java.util.concurrent.FutureTask<>(() -> server.awaitCompletion(WAIT, display));
            Thread.startVirtualThread(result);
            assertEquals("thread/queue/list", pipe.pendingControl().path("method").textValue());
            pipe.destroy();
            assertEquals("Answer", result.get().text());
            assertFalse(queue.getAsBoolean());
        }
    }

    @Test void onlyCurrentSearchSubscriptionsCanEmitProgress() throws Exception {
        var pipe = new SyntheticCodexPipe();
        try (var rpc = new CodexStdio(pipe); var server = start(pipe, rpc)) {
            var partial = """
                    {"method":"thread/search/partial","params":{"requestId":3,"data":[{"thread":{"id":"T","projectId":"P"},"snippet":"private"}]}}
                    """;
            var files = """
                    {"method":"fuzzyFileSearch/sessionUpdated","params":{"sessionId":"s","query":"x","files":[{"path":"private"}]}}
                    """;
            var request = new java.util.concurrent.FutureTask<>(() -> rpc.request("thread/search/stream",
                    Map.of("currentAccountOnly", true, "searchTerm", "x")));
            Thread.startVirtualThread(request);
            assertEquals(3, pipe.pendingControl().path("id").intValue());
            pipe.send(files + partial.replace("3,", "\"3\",") + partial.replace("\"P\"", "\"other\"")
                    + partial + "{\"id\":3,\"result\":{\"data\":[]}}\n" + partial + """
                    {"id":4,"result":{}}
                    {"id":5,"result":{}}
                    """ + files.replace("\"x\"", "\"z\"") + files + """
                    {"method":"fuzzyFileSearch/sessionCompleted","params":{"sessionId":"s"}}
                    """ + files + DONE);
            assertTrue(request.get().path("data").isEmpty());
            rpc.request("fuzzyFileSearch/sessionStart", Map.of("sessionId", "s", "roots", List.of(root.toString())));
            rpc.request("fuzzyFileSearch/sessionUpdate", Map.of("sessionId", "s", "query", "x"));
            assertEquals("Answer", server.awaitCompletion(WAIT, display).text());
            assertEquals(List.of(STARTED.label, THREAD_MATCH.label, FILES.label, FILES_DONE.label), updates);
        }
    }

    @Test void legacyCompactionAndSnapshotCannotDoubleCountOrTruncateHistory() throws Exception {
        String item = "{\"type\":\"contextCompaction\",\"id\":\"c\",\"text\":\"private\"}";
        var start = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":%s}}
                """.formatted(item);
        var compact = """
                {"method":"thread/compacted","params":{"threadId":"T","turnId":"A"}}
                """;
        var terminal = DONE.replace("\"items\":[]", "\"items\":[" + item + "]");
        var result = chat(start + compact + start.replace("item/started", "item/completed") + compact + terminal);
        assertEquals("Answer", result.text());
        assertEquals(List.of(STARTED.label, "开始", "结束"), updates);
        updates.clear();
        result = chat(compact.replace("\"A\"", "\"old\"") + terminal);
        assertEquals("Answer", result.text());
        assertEquals(-1, result.inputTokens());
        assertEquals(List.of(STARTED.label, "结束"), updates);
    }

    @Test void rollbackFailureKeepsItsCategoryAndNeverConfirmsAReplayedAnswer() throws Exception {
        var result = chat("""
                {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":false,"error":{"message":"private","codexErrorInfo":"threadRollbackFailed"}}}
                """ + DONE);
        assertEquals(CodexAppServer.FailureKind.ROLLBACK_FAILED, result.failureKind());
        assertTrue(result.text().isEmpty());
        assertEquals(List.of(STARTED.label, ROLLBACK_FAILED.label), updates);
    }
}
