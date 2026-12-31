package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Reason;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.Pipe;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CodexAppServerTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String FINAL = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"old answer"}}}
            """;
    private static final String DONE = """
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;

    private static String counts(long input, long output) {
        return counts(input, output, 2, 3);
    }

    private static String counts(long input, long output, long cached, long reasoning) {
        return """
                {"inputTokens":%d,"outputTokens":%d,"cachedInputTokens":%d,"reasoningOutputTokens":%d,"totalTokens":%d}"""
                .formatted(input, output, cached, reasoning, input + output);
    }

    private static String usage(String total, String last) {
        return """
                {"method":"thread/tokenUsage/updated","params":{"threadId":"T","turnId":"A","tokenUsage":{"total":%s,"last":%s}}}
                """.formatted(total, last);
    }

    private static void checkUsage(CodexAppServer server, long input, long output) throws IOException {
        var completion = server.awaitCompletion(Duration.ofSeconds(2), ignored -> {});
        assertTrue(completion.successful());
        assertEquals("old answer", completion.text());
        assertEquals(input, completion.inputTokens());
        assertEquals(output, completion.outputTokens());
    }

    @Test
    void drawStreamsAnExplicitFinalBeforeCompletionButNeverSubstitutesAPartialAnswer(@TempDir Path root)
            throws Exception {
        var prefix = new CompletableFuture<String>();
        var notes = new ArrayList<String>();
        var preview = new CodexAppServer.DrawPreview() {
            @Override public void activity(Phase phase) { }
            @Override public void accept(String text) { assertTrue(prefix.complete(text)); }
            @Override public void drawCommentary(String text) { notes.add(text); }
        };
        String progress = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"p","phase":"partial_answer","text":""}}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"p","delta":"部分"}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"p","phase":"partial_answer","text":"部分结论"}}}
                """;
        var wire = new FakeProcess();
        try (var server = wire.openTurn(root)) {
            wire.send(progress + DONE);
            var result = server.awaitCompletion(Duration.ofSeconds(2), preview);
            assertEquals(CodexAppServer.FailureKind.NO_FINAL_ANSWER, result.failureKind());
            assertEquals("", result.text());
            assertEquals(List.of("部分结论"), notes);
            assertFalse(prefix.isDone());
        }
        wire = new FakeProcess();
        try (var server = wire.openTurn(root)) {
            wire.send("""
                    {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":""}}}
                    {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"m","delta":"old "}}
                    """);
            var turn = new FutureTask<>(() -> server.awaitCompletion(Duration.ofSeconds(5), preview));
            Thread.startVirtualThread(turn);
            assertEquals("old ", prefix.get(3, TimeUnit.SECONDS));
            wire.send(FINAL + DONE);
            assertEquals("old answer", turn.get(3, TimeUnit.SECONDS).text());
        }
    }

    @Test
    void accountHintsStayWithinAcknowledgedTurnAndCannotAbortTheAnswer(@TempDir Path root) throws IOException {
        String update = """
                {"method":"account/rateLimits/updated","params":{"rateLimits":{"limitId":"codex","primary":{"usedPercent":37,"windowDurationMins":300}}},"emittedAtMs":1798346285796}
                """;
        var unobserved = new FakeProcess();
        try (var channel = new CodexStdio(unobserved)) {
            unobserved.send(update + DONE);
            assertEquals(JSON.readTree(DONE), channel.event(TimeUnit.SECONDS.toNanos(2)).body());
        }
        var wire = new FakeProcess();
        var seen = new ArrayList<JsonNode>();
        try (var server = new CodexAppServer(new CodexStdio(wire), root)) {
            server.observeRateLimits(params -> {
                seen.add(params);
                throw new IllegalStateException("Display unavailable");
            });
            wire.thread(root, "readOnly");
            server.startThread("chosen");
            assertThrows(IllegalStateException.class, () -> server.observeRateLimits(ignored -> {}));
            wire.send(update + """
                    {"id":2,"result":{"turn":{"id":"A"}}}
                    """);
            server.startTurn("first", "high");
            wire.send(update.replace("\"rateLimits\":", "\"threadId\":\"other\",\"rateLimits\":")
                    + update.replace("\"rateLimits\":", "\"accountId\":\"other\",\"rateLimits\":")
                    + update.replace("\"emittedAtMs\":1798346285796", "\"turnId\":\"other\"")
                    + update.replace("\"rateLimits\":", "\"unrecognized\":")
                    + update + FINAL + DONE + update);
            checkUsage(server, -1, -1);
            wire.send("""
                    {"id":3,"result":{"turn":{"id":"B"}}}
                    """);
            server.startTurn("next", "high");
            wire.send((FINAL + DONE).replace("\"A\"", "\"B\""));
            checkUsage(server, -1, -1);
            assertEquals(List.of(JSON.readTree(update).get("params")), seen);
        }
    }

    @Test
    void usageFollowsExactTurnAndThreadBeforeOrAfterFinalAndDeduplicatesSnapshots(@TempDir Path root)
            throws IOException {
        String first = counts(11, 7);
        String second = counts(21, 7);
        String both = counts(32, 14, 4, 6);
        String third = counts(45, 21, 6, 9);
        String initial = usage(first, first);
        String combined = usage(both, second);
        var wire = new FakeProcess();
        try (var server = wire.openTurn(root)) {
            wire.send(initial + initial + initial.replace("\"T\"", "\"other\"").replace("11", "0")
                    + FINAL + combined + combined + DONE + initial);
            checkUsage(server, 32, 14);
            wire.send("{\"id\":4,\"result\":{\"turn\":{\"id\":\"B\"}}}\n");
            assertEquals("B", server.startTurn("again", "high"));
            wire.send(initial + (usage(third, counts(13, 7)) + FINAL + DONE).replace("\"A\"", "\"B\""));
            checkUsage(server, 13, 7);
        }
    }

    @Test
    void aCompactionEstimateCannotStandInForTheSubsequentAnswerReceipt(@TempDir Path root) throws IOException {
        String first = usage(counts(11, 7), counts(11, 7));
        String estimate = counts(0, 0, 0, 0).replace("\"totalTokens\":0", "\"totalTokens\":100");
        String compact = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"contextCompaction","id":"c"}}}
                """;
        String summary = usage(counts(22, 14, 4, 6), counts(11, 7)) + usage(counts(22, 14, 4, 6), estimate);
        var wire = new FakeProcess();
        try (var server = wire.openTurn(root)) {
            wire.send(first + compact + summary + compact.replace("item/started", "item/completed") + FINAL + DONE);
            checkUsage(server, -1, -1);
        }
    }

    @Test
    void failedTurnRequiresItsOwnEvidenceEvenIfTheThreadHasBilledWork(@TempDir Path root) throws IOException {
        String first = usage(counts(11, 7), counts(11, 7));
        String zero = counts(0, 0, 0, 0);
        String unchanged = usage(counts(11, 7), zero);
        String second = usage(counts(32, 14, 4, 6), counts(21, 7));
        String retry = """
                {"method":"error","params":{"threadId":"T","turnId":"B","willRetry":true}}
                """;
        String stop = """
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"B","status":"failed","error":{"codexErrorInfo":"usageLimitExceeded"}}}}
                """;
        for (String events : List.of(unchanged, second, second + retry, second + unchanged)) {
            var wire = new FakeProcess();
            try (var server = wire.openTurn(root)) {
                wire.send(first + FINAL + DONE);
                checkUsage(server, 11, 7);
                wire.send("{\"id\":4,\"result\":{\"turn\":{\"id\":\"B\"}}}\n");
                server.startTurn("again", "high");
                wire.send(first + events.replace("\"A\"", "\"B\"") + stop);
                var failure = server.awaitCompletion(Duration.ofSeconds(2), ignored -> {});
                assertEquals(CodexAppServer.FailureKind.USAGE_LIMIT, failure.failureKind());
                assertEquals(events.equals(second) || events.equals(second + retry), failure.acceptedBeforeFailure());
                assertEquals(-1, failure.inputTokens());
                assertEquals(-1, failure.outputTokens());
            }
        }
    }

    @Test
    void policyCapacityIsTemporaryOnlyForAnExplicitNonRetryingFailure(@TempDir Path root) throws IOException {
        String terminal = """
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"failed","error":{"codexErrorInfo":%s}}}}
                """;
        String notification = """
                {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":%s,"error":{"codexErrorInfo":"policyCapacityUnavailable"}}}
                """;
        for (String events : List.of(terminal.formatted("\"policyCapacityUnavailable\""),
                notification.formatted(false) + terminal.formatted("null"))) {
            var wire = new FakeProcess();
            try (var server = wire.openTurn(root)) {
                wire.send(events);
                var failure = server.awaitCompletion(Duration.ofSeconds(2), ignored -> {});
                assertEquals(CodexAppServer.FailureKind.TEMPORARY, failure.failureKind());
                assertEquals(CodexAppServer.ConnectionFailure.NONE, failure.connectionFailure());
                assertFalse(failure.acceptedBeforeFailure());
                assertEquals(-1, failure.inputTokens());
                assertEquals(-1, failure.outputTokens());
            }
        }
        var wire = new FakeProcess();
        try (var server = wire.openTurn(root)) {
            wire.send(notification.formatted(true) + terminal.formatted("\"other\""));
            assertEquals(CodexAppServer.FailureKind.FAILED,
                    server.awaitCompletion(Duration.ofSeconds(2), ignored -> {}).failureKind());
        }
    }

    @Test
    void earlierCountsAloneCannotCoverNewWorkAfterSteerOrRetry(@TempDir Path root) throws IOException {
        String first = usage(counts(11, 7), counts(11, 7));
        String next = usage(counts(32, 14, 4, 6), counts(21, 7));
        for (boolean steer : List.of(false, true)) {
            for (boolean updated : List.of(false, true)) {
                var wire = new FakeProcess();
                try (var server = wire.openTurn(root)) {
                    wire.send(first + (steer ? """
                            {"id":4,"result":{"turnId":"A"}}
                            """ : """
                            {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":true}}
                            """));
                    if (steer) server.steer("Correction");
                    wire.send(FINAL + (updated ? next : first) + DONE);
                    checkUsage(server, updated ? 32 : -1, updated ? 14 : -1);
                }
            }
        }
    }

    @Test
    void missingOrUnmatchedUsageCannotBeInferredFromTextOrLaterNotifications(@TempDir Path root)
            throws IOException {
        var wire = new FakeProcess();
        try (var server = wire.openTurn(root)) {
            String frame = usage(counts(11, 7), counts(11, 7));
            wire.send(frame.replace("\"A\"", "\"A \"") + frame.replace("\"T\"", "\"t\"")
                    + frame.replace("thread/tokenUsage/updated", "account/rateLimits/updated")
                    + frame.replace("thread/tokenUsage/updated", "item/agentMessage/delta")
                    + FINAL + DONE + frame);
            checkUsage(server, -1, -1);
            wire.send("{\"id\":4,\"result\":{\"turn\":{\"id\":\"B\"}}}\n");
            server.startTurn("again", "high");
            wire.send((frame + FINAL + DONE).replace("\"A\"", "\"B\""));
            checkUsage(server, -1, -1);
        }
        var legacy = new FakeProcess();
        try (var server = legacy.openTurn(root)) {
            legacy.send(FINAL + DONE);
            checkUsage(server, -1, -1);
        }
    }

    @Test
    void resumingWithoutThePreviousTotalNeverAttributesThreadHistoryToOneProposal(@TempDir Path root)
            throws IOException {
        var wire = new FakeProcess();
        try (var server = new CodexAppServer(new CodexStdio(wire), root)) {
            wire.thread(root, "readOnly");
            server.resumeThread("T", "chosen");
            wire.send("{\"id\":2,\"result\":{\"turn\":{\"id\":\"A\"}}}\n");
            server.startTurn("again", "high");
            wire.send(FINAL + usage(counts(200, 80), counts(11, 7)) + DONE);
            checkUsage(server, -1, -1);
        }
    }

    @Test
    void malformedOrContradictoryCountersStayUnknownWithoutDiscardingTheProposal(@TempDir Path root)
            throws IOException {
        String first = counts(11, 7);
        String valid = usage(first, first);
        for (String bad : List.of(usage(first, "null"), usage("{}", first),
                valid.replace("\"last\"", "\"other\""), valid.replace("11", "\"11\""),
                valid.replace("11", "11.0"), valid.replace("11", "9223372036854775808"),
                valid.replace("18", "17"), valid.replace("Tokens\":2", "Tokens\":-1"),
                valid.replace("Tokens\":3", "Tokens\":8"), valid.replace("Tokens\":2", "Tokens\":12"),
                valid.replace("\"last\"", "\"modelContextWindow\":-5,\"last\""),
                usage(first, counts(12, 7)), valid + usage(first, counts(9, 5)),
                valid + usage(counts(10, 7), counts(10, 7)),
                valid + usage(counts(13, 8), counts(12, 7)))) {
            var wire = new FakeProcess();
            try (var server = wire.openTurn(root)) {
                wire.send(bad + FINAL + valid + DONE);
                checkUsage(server, -1, -1);
            }
        }
    }

    @Test
    void slowFirstLaunchStillRequiresTheExactCliVersion() throws IOException {
        for (boolean expected : List.of(true, false)) {
            FakeProcess probe = new FakeProcess() {
                @Override public boolean waitFor(Duration timeout) {
                    assertEquals(Duration.ofSeconds(90), timeout);
                    return timeout.compareTo(Duration.ofSeconds(16)) >= 0;
                }
            };
            probe.send("codex-cli " + (expected ? CodexAppServer.REQUIRED_VERSION : "0.1.0") + "\n");
            probe.messages.close();
            if (expected) CodexProcess.checkVersion(probe);
            else assertThrows(IOException.class, () -> CodexProcess.checkVersion(probe));
            assertFalse(probe.isAlive());
        }
    }

    @Test
    void cancellationBeforeOrAtTheEndOfTheProbePreventsServerStartup(@TempDir Path root) throws IOException {
        var missing = new ProcessBuilder(root.resolve("absent").toString());
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class, () -> CodexProcess.checkVersion(missing));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        FakeProcess probe = new FakeProcess() {
            @Override public void destroy() {
                super.destroy();
                Thread.currentThread().interrupt();
            }
        };
        probe.send("codex-cli " + CodexAppServer.REQUIRED_VERSION + "\n");
        probe.messages.close();
        try {
            assertThrows(InterruptedIOException.class, () -> CodexProcess.checkVersion(probe));
            assertTrue(Thread.currentThread().isInterrupted());
            assertFalse(probe.isAlive());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void requiresTheExactValidatedReleaseInBothCliAndServer() throws IOException {
        String version = CodexAppServer.REQUIRED_VERSION;
        String prefix = "Mathematical Days with Dr. Lævateinn/";
        CodexProcess.verifyVersion("codex-cli " + version + "\r\n");
        CodexAppServer.verifyUserAgent(prefix + version + " (Windows; x86_64)");
        for (String other : List.of("0.1.0", "1.0.0", version + "-alpha.1", version + "1", "")) {
            assertThrows(IOException.class, () -> CodexProcess.verifyVersion("codex-cli " + other));
            assertThrows(IOException.class, () -> CodexAppServer.verifyUserAgent(prefix + other + " (Windows)"));
        }
        assertThrows(IOException.class, () -> CodexAppServer.verifyUserAgent("another/" + version + " (Windows)"));
    }

    @Test
    void confirmsNativeRetryLimitsWithoutAcceptingCoercedOrOverflowingValues() throws IOException {
        var provider = JSON.createObjectNode().put("request_max_retries", 4).put("stream_max_retries", 5);
        CodexProcess.verifyRetryPolicy(provider);
        for (String field : List.of("request_max_retries", "stream_max_retries")) {
            var invalid = provider.deepCopy();
            invalid.remove(field);
            assertThrows(IOException.class, () -> CodexProcess.verifyRetryPolicy(invalid));
            int expected = provider.path(field).intValue();
            for (long bad : List.of(0L, -1L, 9L - expected, (1L << 32) + expected)) {
                invalid.put(field, bad);
                assertThrows(IOException.class, () -> CodexProcess.verifyRetryPolicy(invalid));
            }
            invalid.put(field, Integer.toString(expected));
            assertThrows(IOException.class, () -> CodexProcess.verifyRetryPolicy(invalid));
        }
    }

    @Test
    void launchesWithDedicatedDirectoriesAndNoShellSecrets(@TempDir Path root) throws IOException {
        Path exe = Files.createFile(root.resolve("codex.exe"));
        assertTrue(exe.toFile().setExecutable(true));
        var builder = CodexProcess.prepare(exe, root, "sample-token");
        var probe = CodexProcess.diagnosticCommand(builder, "--version");
        assertEquals(List.of(exe.toString(), "--version"), probe.command());
        assertEquals(builder.directory(), probe.directory());
        assertFalse(probe.environment().containsKey("ACCESS_TOKEN"));
        assertFalse(probe.environment().containsKey("OPENAI_API_KEY"));
        assertEquals(builder.environment().get("CODEX_HOME"), probe.environment().get("CODEX_HOME"));
        assertFalse(builder.command().toString().contains("sample-token"));
        assertTrue(builder.command().contains("cli_auth_credentials_store='ephemeral'"));
        assertTrue(builder.command().containsAll(List.of("stdio://", "shell_environment_policy.inherit='none'",
                "features.shell_tool=false", "features.code_mode=false", "sandbox_mode='read-only'")));
        String provider = "model_providers." + CodexProcess.PROVIDER + ".";
        assertTrue(builder.command().containsAll(List.of(provider + "request_max_retries=4",
                provider + "stream_max_retries=5")));
        var env = builder.environment();
        assertFalse(env.containsKey("PATH"));
        assertFalse(env.containsKey("OPENAI_API_KEY"));
        assertEquals("sample-token", env.get("ACCESS_TOKEN"));
        assertEquals(root.toRealPath().resolve("codex-home"), Path.of(env.get("CODEX_HOME")));
        assertEquals(root.toRealPath().resolve("work"), builder.directory().toPath());
        Files.createFile(builder.directory().toPath().resolve("untrusted.txt"));
        assertThrows(IOException.class, () -> CodexProcess.prepare(exe, root, "sample-token"));
        Files.delete(builder.directory().toPath().resolve("untrusted.txt"));
        Files.createFile(Path.of(env.get("CODEX_HOME"), "config.toml"));
        assertThrows(IOException.class, () -> CodexProcess.prepare(exe, root, "sample-token"));
        assertThrows(IOException.class, () -> CodexProcess.verify(JSON.createObjectNode()));
    }

    @Test
    void rejectsEphemeralOrUnconfirmedThreadsBeforeAnyTurn(@TempDir Path root) throws IOException {
        for (var thread : List.of(Map.of("id", "T", "ephemeral", true), Map.of("id", "T"),
                Map.of("id", "T", "ephemeral", "false"), Map.of("id", "T", "ephemeral", 0),
                Map.of("id", "T", "ephemeral", JSON.nullNode()))) {
            for (String kind : List.of("plain", "round", "chat", "resume")) {
                var wire = new FakeProcess();
                try (var server = new CodexAppServer(new CodexStdio(wire), root)) {
                    wire.thread(root, thread, Map.of("type", "readOnly"), 1);
                    assertThrows(IOException.class, () -> {
                        switch (kind) {
                            case "plain" -> server.startThread("chosen");
                            case "round" -> server.startRoundThread("chosen", "instructions");
                            case "chat" -> server.startChatThread("chosen", "instructions", 0, 0);
                            case "resume" -> server.resumeThread("T", "chosen");
                        }
                    }, kind + " " + thread);
                    assertFalse(wire.isAlive());
                    if (!kind.equals("resume")) assertEquals(BooleanNode.FALSE, wire.sent(0).at("/params/ephemeral"));
                    assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(1));
                }
            }
        }
    }

    @Test
    void isolatedRoundRequiresPersistenceWithoutMixingInputIntoBaseInstructions(@TempDir Path root)
            throws IOException {
        var wire = new FakeProcess();
        try (var server = new CodexAppServer(new CodexStdio(wire), root)) {
            wire.thread(root, "readOnly");
            String instructions = "  Approved rules\n第二行\n";
            String paper = "\n  Synthetic draft.\n";
            assertEquals("T", server.startRoundThread("chosen", instructions));
            var thread = wire.sent(0);
            assertEquals("thread/start", thread.path("method").textValue());
            assertEquals(instructions, thread.at("/params/baseInstructions").textValue());
            assertEquals(BooleanNode.FALSE, thread.at("/params/ephemeral"));
            assertEquals("read-only", thread.at("/params/sandbox").textValue());
            assertEquals("never", thread.at("/params/approvalPolicy").textValue());
            assertFalse(thread.toString().contains("Synthetic draft"));
            wire.send("{\"id\":2,\"result\":{\"turn\":{\"id\":\"A\"}}}\n");
            server.startTurn(paper, "high");
            var turn = wire.sent(1);
            assertEquals("turn/start", turn.path("method").textValue());
            assertEquals(1, turn.at("/params/input").size());
            assertEquals(paper, turn.at("/params/input/0/text").textValue());
            assertEquals("high", turn.at("/params/effort").textValue());
            assertEquals("readOnly", turn.at("/params/sandboxPolicy/type").textValue());
            assertFalse(turn.at("/params/sandboxPolicy/networkAccess").asBoolean(true));
            assertFalse(turn.toString().contains("Approved rules"));
        }
    }

    @Test
    void steersFiltersOtherTurnsAndDeniesRequestsDuringStreaming(@TempDir Path root) throws IOException {
        var wire = new FakeProcess();
        try (var server = new CodexAppServer(new CodexStdio(wire), root)) {
            wire.thread(root, "readOnly");
            assertEquals("T", server.startThread("chosen"));
            assertEquals("thread/start", wire.sent(0).path("method").asText());
            assertEquals(BooleanNode.FALSE, wire.sent(0).at("/params/ephemeral"));
            wire.send("""
                    {"method":"item/commandExecution/requestApproval","id":"cmd"}
                    {"method":"item/fileChange/requestApproval","id":8}
                    {"method":"item/permissions/requestApproval","id":9}
                    {"method":"unknown/action","id":10}
                    {"id":2,"result":{"turn":{"id":"A"}}}
                    """);
            assertEquals("A", server.startTurn("Read this", "xhigh"));
            assertEquals("decline", wire.reply("cmd").at("/result/decision").asText());
            assertEquals("decline", wire.reply("8").at("/result/decision").asText());
            assertEquals("{}", wire.reply("9").at("/result/permissions").toString());
            assertEquals(-32601, wire.reply("10").at("/error/code").asInt());
            wire.send("""
                    {"method":"item/agentMessage/delta","params":{"threadId":"other","turnId":"A","delta":"private"}}
                    {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"old","status":"completed"}}}
                    {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"草稿"}}
                    {"id":3,"result":{"turnId":"A"}}
                    {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","text":"终稿"}}}
                    {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed"}}}
                    """);
            server.steer("Follow up");
            assertEquals("A", wire.sent(6).at("/params/expectedTurnId").asText());
            var preview = new StringBuilder();
            var result = server.awaitCompletion(Duration.ofSeconds(2), preview::append);
            assertTrue(result.successful());
            assertEquals("草稿", preview.toString());
            assertEquals("终稿", result.text());
            assertThrows(IllegalStateException.class, server::interrupt);
        }
    }

    @Test
    void resumesAndNeverPromotesInterruptedOrFailedText(@TempDir Path root) throws IOException {
        var wire = new FakeProcess();
        try (var server = new CodexAppServer(new CodexStdio(wire), root)) {
            wire.thread(root, "readOnly");
            assertEquals("T", server.resumeThread("T", "chosen"));
            assertEquals("thread/resume", wire.sent(0).get("method").asText());
            assertFalse(wire.sent(0).path("params").has("ephemeral"));
            wire.send("""
                    {"id":2,"result":{"turn":{"id":"A"}}}
                    {"id":3,"result":{}}
                    {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"unfinished"}}
                    {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"interrupted"}}}
                    """);
            server.startTurn("Task", "high");
            server.interrupt();
            assertEquals("turn/interrupt", wire.sent(2).get("method").asText());
            assertEquals("A", wire.sent(2).at("/params/turnId").asText());
            var interrupted = server.awaitCompletion(Duration.ofSeconds(2), ignored -> {});
            assertFalse(interrupted.successful());
            assertEquals("", interrupted.text());
            wire.send("""
                    {"id":4,"result":{"turn":{"id":"B"}}}
                    {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"B","delta":"half"}}
                    {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"B","status":"failed"}}}
                    """);
            server.startTurn("Retry", "medium");
            var failed = server.awaitCompletion(Duration.ofSeconds(2), ignored -> {});
            assertFalse(failed.successful());
            assertEquals("", failed.text());
        }
    }

    @Test
    void rejectsWeakerSandboxAndNeverPrintsServerErrors(@TempDir Path root) throws IOException {
        var wire = new FakeProcess();
        try (var server = new CodexAppServer(new CodexStdio(wire), root)) {
            wire.send("""
                    {"id":1,"error":{"code":-32600,"message":"sensitive detail"}}
                    """);
            var error = assertThrows(IOException.class, () -> server.startThread("chosen"));
            assertFalse(error.getMessage().contains("sensitive detail"));
        }
        var unsafe = new FakeProcess();
        try (var server = new CodexAppServer(new CodexStdio(unsafe), root)) {
            unsafe.thread(root, "workspaceWrite");
            assertThrows(IOException.class, () -> server.startThread("chosen"));
            assertFalse(unsafe.isAlive());
        }
    }

    @Test
    void malformedReadOnlyAcknowledgmentsCloseNewAndResumedThreads(@TempDir Path root) throws IOException {
        for (boolean resume : List.of(false, true)) {
            for (String policy : List.of("{}", "{\"type\":\"readOnly\",\"networkAccess\":\"unrestricted\"}",
                    "{\"type\":\"readOnly\",\"networkAccess\":0}", "{\"type\":\"readOnly\",\"networkAccess\":null}",
                    "{\"type\":\"readOnly\",\"networkAccess\":true}")) {
                var wire = new FakeProcess();
                try (var server = new CodexAppServer(new CodexStdio(wire), root)) {
                    wire.thread(root, Map.of("id", "T", "ephemeral", false), JSON.readTree(policy), 1);
                    assertThrows(IOException.class, () -> {
                        if (resume) server.resumeThread("T", "chosen");
                        else server.startThread("chosen");
                    });
                    assertFalse(wire.isAlive());
                }
            }
        }
    }

    @Test
    void finishingAnAnswerStartedBeforeASteerDoesNotFulfillTheNewInstruction(@TempDir Path root) throws Exception {
        String start = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","text":""}}}
                """;
        String delta = """
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"m","delta":"旧条件下的结论"}}
                """;
        for (String first : List.of(start, delta)) {
            var wire = new FakeProcess();
            try (var server = wire.openTurn(root)) {
                wire.send(first + """
                        {"id":4,"result":{"turnId":"A"}}
                        """ + delta + FINAL + DONE);
                server.steer("请改用非严格不等式并核对等号成立的情形");
                var answer = server.awaitCompletion(Duration.ofSeconds(2), ignored -> {});
                assertEquals(CodexAppServer.FailureKind.NO_FINAL_ANSWER, answer.failureKind());
                assertEquals("", answer.text());
            }
        }
        var wire = new FakeProcess();
        try (var server = wire.openTurn(root)) {
            wire.send(start + """
                    {"id":4,"result":{"turnId":"A"}}
                    """ + start.replace("\"m\"", "\"n\"")
                    + FINAL.replace("\"m\"", "\"n\"").replace("old answer", "等号情形") + FINAL + DONE);
            server.steer("请补充等号情形");
            assertEquals("等号情形", server.awaitCompletion(Duration.ofSeconds(2), ignored -> {}).text());
        }
    }

    @Test
    void repeatedSteerRequiresANewFinalAfterTheLastAcknowledgement(@TempDir Path root) throws IOException {
        var wire = new FakeProcess();
        try (var server = wire.openTurn(root)) {
            wire.send("""
                    {"id":4,"result":{"turnId":"A"}}
                    """ + FINAL);
            server.steer("First instruction");
            wire.send("""
                    {"method":"item/commandExecution/requestApproval","id":"check","params":{"threadId":"T","turnId":"A","itemId":"x","startedAtMs":1}}
                    {"id":5,"result":{"turnId":"A"}}
                    {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"unfinished"}}
                    """ + DONE);
            server.steer("Second instruction");
            assertEquals("decline", wire.reply("check").at("/result/decision").textValue());
            var completion = server.awaitCompletion(Duration.ofSeconds(2), ignored -> {});
            assertEquals(CodexAppServer.FailureKind.NO_FINAL_ANSWER, completion.failureKind());
            assertEquals("", completion.text());
        }
    }

    @Test
    void aNewAnswerAfterBothSteersSurvivesDelayedEventConsumption(@TempDir Path root) throws Exception {
        var wire = new FakeProcess();
        try (var server = wire.openTurn(root)) {
            var preview = new CompletableFuture<String>();
            var release = new CompletableFuture<Void>();
            var waiting = new FutureTask<>(() -> server.awaitCompletion(Duration.ofSeconds(5), text -> {
                preview.complete(text);
                release.join();
            }));
            Thread.startVirtualThread(waiting);
            try {
                wire.send("""
                        {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"preview"}}
                        """);
                assertEquals("preview", preview.get(2, TimeUnit.SECONDS));
                wire.send("""
                        {"id":4,"result":{"turnId":"A"}}
                        """ + FINAL);
                server.steer("First instruction");
                wire.send("""
                        {"id":5,"result":{"turnId":"A"}}
                        """ + FINAL.replace("old answer", "new answer") + DONE);
                server.steer("Second instruction");
            } finally {
                release.complete(null);
            }
            assertEquals("new answer", waiting.get(2, TimeUnit.SECONDS).text());
        }
    }

    @Test
    void completionRacingARejectedSteerCannotCommitTheOldAnswer(@TempDir Path root) throws IOException {
        var wire = new FakeProcess();
        try (var server = wire.openTurn(root)) {
            wire.send(FINAL + DONE + """
                    {"id":4,"error":{"code":-32600,"message":"turn ended"}}
                    """);
            assertThrows(IOException.class, () -> server.steer("Change the proposal"));
            var completion = server.awaitCompletion(Duration.ofSeconds(2), ignored -> {});
            assertFalse(completion.successful());
            assertEquals("", completion.text());
        }
    }

    @Test
    void cancellationWinsAgainstAnAlreadyQueuedSuccessfulTerminal(@TempDir Path root) throws IOException {
        var wire = new FakeProcess();
        try (var server = wire.openTurn(root)) {
            wire.send(FINAL + DONE + """
                    {"id":4,"result":{}}
                    """);
            server.interrupt();
            var completion = server.awaitCompletion(Duration.ofSeconds(2), ignored -> {});
            assertEquals(CodexAppServer.FailureKind.INTERRUPTED, completion.failureKind());
            assertEquals("", completion.text());
        }
    }

    @Test
    void terminalBeforeSteerAcknowledgementCannotHangOrPublish(@TempDir Path root) throws Exception {
        var wire = new FakeProcess();
        try (var server = wire.openTurn(root)) {
            var steer = new FutureTask<>(() -> assertThrows(IOException.class, () -> server.steer("Correction")));
            Thread.startVirtualThread(steer);
            wire.steerSent.get(2, TimeUnit.SECONDS);
            var waiting = new FutureTask<>(() -> server.awaitCompletion(Duration.ofSeconds(2), ignored -> {}));
            Thread.startVirtualThread(waiting);
            try {
                wire.send(FINAL + DONE);
                assertFalse(waiting.get(2, TimeUnit.SECONDS).successful());
            } finally {
                wire.send("""
                        {"id":4,"result":{"turnId":"A"}}
                        """);
            }
            steer.get(2, TimeUnit.SECONDS);
        }
    }

    @Test
    void terminalDuringCancellationDoesNotWaitForInterruptAcknowledgement(@TempDir Path root) throws Exception {
        var wire = new FakeProcess();
        try (var server = wire.openTurn(root)) {
            var interrupt = new FutureTask<Void>(() -> {
                server.interrupt();
                return null;
            });
            Thread.startVirtualThread(interrupt);
            wire.interruptSent.get(2, TimeUnit.SECONDS);
            var waiting = new FutureTask<>(() -> server.awaitCompletion(Duration.ofSeconds(2), ignored -> {}));
            Thread.startVirtualThread(waiting);
            try {
                wire.send(FINAL + DONE);
                var result = waiting.get(2, TimeUnit.SECONDS);
                assertEquals(CodexAppServer.FailureKind.INTERRUPTED, result.failureKind());
                assertEquals("", result.text());
            } finally {
                wire.send("""
                        {"id":4,"result":{}}
                        """);
                interrupt.get(2, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void interruptCanFinishBeforeAnOutstandingSteer(@TempDir Path root) throws Exception {
        var wire = new FakeProcess();
        try (var server = wire.openTurn(root)) {
            var steer = new FutureTask<>(() -> assertThrows(CodexExchangeException.class,
                    () -> server.steer("Correction")));
            Thread.startVirtualThread(steer);
            wire.steerSent.get(2, TimeUnit.SECONDS);
            var interrupt = new FutureTask<Void>(() -> {
                server.interrupt();
                return null;
            });
            Thread.startVirtualThread(interrupt);
            wire.interruptSent.get(2, TimeUnit.SECONDS);
            wire.send("""
                    {"id":5,"result":{}}
                    """ + FINAL + DONE);
            interrupt.get(2, TimeUnit.SECONDS);
            assertFalse(steer.isDone());
            assertEquals(CodexAppServer.FailureKind.INTERRUPTED,
                    server.awaitCompletion(Duration.ofSeconds(2), ignored -> {}).failureKind());
            wire.send("""
                    {"id":4,"error":{"code":-32600,"message":"private"}}
                    """);
            assertEquals(Reason.REJECTED, steer.get(2, TimeUnit.SECONDS).reason());
        }
    }

    @Test
    void closureAndExpiryWakeAllOutstandingRequestsAndTheEventConsumer() throws Exception {
        checkShutdown(Reason.CLOSED);
        checkShutdown(Reason.DEADLINE);
    }

    private static void checkShutdown(Reason reason) throws Exception {
        var wire = new FakeProcess();
        try (var rpc = new CodexStdio(wire)) {
            var steer = new FutureTask<>(() -> assertThrows(CodexExchangeException.class,
                    () -> rpc.request("turn/steer", Map.of())));
            var interrupt = new FutureTask<>(() -> assertThrows(CodexExchangeException.class,
                    () -> rpc.request("turn/interrupt", Map.of())));
            var terminal = new FutureTask<>(() -> assertThrows(CodexExchangeException.class,
                    () -> rpc.event(TimeUnit.SECONDS.toNanos(30))));
            Thread.startVirtualThread(steer);
            wire.steerSent.get(2, TimeUnit.SECONDS);
            Thread.startVirtualThread(interrupt);
            wire.interruptSent.get(2, TimeUnit.SECONDS);
            Thread.startVirtualThread(terminal);
            if (reason == Reason.CLOSED) {
                rpc.close();
            } else {
                assertEquals(reason, assertThrows(CodexExchangeException.class, () -> rpc.event(0)).reason());
            }
            for (var pending : List.of(steer, interrupt, terminal)) {
                assertEquals(reason, pending.get(2, TimeUnit.SECONDS).reason());
            }
            assertFalse(wire.isAlive());
            assertEquals(reason, assertThrows(CodexExchangeException.class,
                    () -> rpc.request("thread/start", Map.of("ephemeral", false))).reason());
        }
    }

    @Test
    void localCloseRetiresTheActiveTurnEvenWithAQueuedAnswer(@TempDir Path root) throws IOException {
        var wire = new FakeProcess();
        try (var server = wire.openTurn(root)) {
            wire.send(FINAL + DONE);
            server.close();
            assertThrows(IllegalStateException.class, server::interrupt);
            assertThrows(IllegalStateException.class, () -> server.awaitCompletion(Duration.ofSeconds(2), ignored -> {}));
            assertFalse(wire.isAlive());
        }
    }

    @Test
    void anUnsolicitedReplyCannotConfirmAFutureRequest() throws Exception {
        var wire = new FakeProcess();
        try (var rpc = new CodexStdio(wire)) {
            wire.write("""
                    {"id":1,"result":{}}
                    """ + DONE);
            assertEquals(Reason.MISMATCH, assertThrows(CodexExchangeException.class,
                    () -> rpc.event(TimeUnit.SECONDS.toNanos(2))).reason());
            assertThrows(CodexExchangeException.class, () -> rpc.request("turn/start", Map.of()));
            assertFalse(wire.requestSent.isDone());
        }
    }

    @Test
    void deniedToolAndDisconnectAfterFinalStillRequireTerminalEvidence(@TempDir Path root) throws IOException {
        var wire = new FakeProcess();
        try (var server = wire.openTurn(root)) {
            wire.send("""
                    {"id":"file","method":"item/fileChange/requestApproval","params":{"threadId":"T","turnId":"A","itemId":"x","startedAtMs":1}}
                    """ + FINAL);
            wire.destroy();
            var lost = assertThrows(CodexExchangeException.class,
                    () -> server.awaitCompletion(Duration.ofSeconds(2), ignored -> {}));
            assertEquals(Stage.COMPLETION, lost.stage());
            assertEquals(Reason.PROCESS_EXITED, lost.reason());
            assertEquals("decline", wire.reply("file").at("/result/decision").textValue());
        }
    }

    @Test
    void rejectsOnlyMatchingErrorsAndNeverEchoesUnknownFrames() throws Exception {
        var cases = Map.of(
                "{\"id\":1,\"error\":{\"code\":-1,\"message\":\"private\"}}", Reason.REJECTED,
                "{\"id\":2,\"error\":{\"code\":-1,\"message\":\"private\"}}", Reason.MISMATCH,
                "{\"id\":18446744073709551617,\"result\":{}}", Reason.MISMATCH,
                "{\"id\":1,\"error\":{\"message\":\"private\"}}", Reason.MALFORMED,
                "{\"id\":1,\"result\":{},\"error\":{\"code\":-1,\"message\":\"private\"}}", Reason.MALFORMED,
                "{\"id\":1,\"id\":1,\"result\":{}}", Reason.MALFORMED,
                "{\"id\":1,\"result\":{}} {}", Reason.MALFORMED,
                "{\"id\":1,\"result\":\"private\"}", Reason.MALFORMED,
                "{private", Reason.MALFORMED);
        for (var frame : cases.entrySet()) {
            var wire = new FakeProcess();
            try (var rpc = new CodexStdio(wire)) {
                var error = replyFailure(wire, rpc, frame.getKey() + "\n");
                assertEquals(Stage.REPLY, error.stage());
                assertEquals(frame.getValue(), error.reason());
                assertFalse(error.toString().contains("private"));
                assertEquals(null, error.getCause());
            }
        }
    }

    @Test
    void otherRpcMethodsNeverReportTurnInputLength() throws Exception {
        var wire = new FakeProcess();
        try (var rpc = new CodexStdio(wire)) {
            wire.send("""
                    {"id":1,"error":{"code":-32602,"message":"Input exceeds the maximum length of 1048576 characters."}}
                    """);
            var error = assertThrows(CodexExchangeException.class,
                    () -> rpc.request("thread/start", Map.of("ephemeral", false)));
            assertEquals(Reason.REJECTED, error.reason());
            assertFalse(error.inputTooLong());
        }
    }

    @Test
    void missingAcknowledgementAndUnknownTerminalAreNeverARejection(@TempDir Path root) throws Exception {
        var beforeReply = new FakeProcess();
        try (var rpc = new CodexStdio(beforeReply)) {
            var lost = replyFailure(beforeReply, rpc, null);
            assertEquals(Stage.REPLY, lost.stage());
            assertEquals(Reason.PROCESS_EXITED, lost.reason());
        }
        var unknown = new FakeProcess();
        try (var server = unknown.openTurn(root)) {
            unknown.send(FINAL + DONE.replace("\"completed\"", "\"private\""));
            var failure = assertThrows(CodexExchangeException.class,
                    () -> server.awaitCompletion(Duration.ofSeconds(2), ignored -> {}));
            assertEquals(Stage.COMPLETION, failure.stage());
            assertEquals(Reason.MALFORMED, failure.reason());
            assertFalse(failure.toString().contains("private"));
        }
    }

    private static CodexExchangeException replyFailure(FakeProcess wire, CodexStdio rpc, String reply) throws Exception {
        var pending = new FutureTask<>(() -> assertThrows(CodexExchangeException.class,
                () -> rpc.request("turn/start", Map.of("secret", "private"))));
        Thread.startVirtualThread(pending);
        wire.requestSent.get(2, TimeUnit.SECONDS);
        if (reply == null) wire.destroy();
        else wire.write(reply);
        return pending.get(2, TimeUnit.SECONDS);
    }

    @Test
    void ambiguousTurnAcknowledgementStopsTheServerWithoutWaitingForACompletion(@TempDir Path root)
            throws IOException {
        var wire = new FakeProcess();
        try (var server = new CodexAppServer(new CodexStdio(wire), root)) {
            wire.thread(root, "readOnly");
            server.startThread("chosen");
            wire.send("""
                    {"id":2,"result":{"turn":{"status":"inProgress","items":[]}}}
                    """);
            var failure = assertThrows(CodexExchangeException.class, () -> server.startTurn("Read", "high"));
            assertEquals(Stage.REPLY, failure.stage());
            assertEquals(Reason.MALFORMED, failure.reason());
            assertFalse(wire.isAlive());
            assertThrows(IllegalStateException.class, () -> server.awaitCompletion(Duration.ZERO, ignored -> {}));
        }
    }

    @Test
    void timedOutOrRejectedPreviewCannotResumeFromAlreadyQueuedFrames(@TempDir Path root) throws IOException {
        for (boolean timedOut : List.of(true, false)) {
            var wire = new FakeProcess();
            try (var server = wire.openTurn(root)) {
                wire.send("""
                        {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"m","delta":"private"}}
                        """ + FINAL + DONE);
                if (timedOut) {
                    var failure = assertThrows(CodexExchangeException.class,
                            () -> server.awaitCompletion(Duration.ZERO, ignored -> {}));
                    assertEquals(Reason.DEADLINE, failure.reason());
                } else {
                    assertThrows(IllegalArgumentException.class, () -> server.awaitCompletion(Duration.ofSeconds(2),
                            ignored -> { throw new IllegalArgumentException("Preview refused"); }));
                }
                assertThrows(IllegalStateException.class, () -> server.awaitCompletion(Duration.ofSeconds(2), ignored -> {}));
                assertFalse(wire.isAlive());
            }
        }
    }

    @Test
    void closingOnlyStdoutDoesNotProveThatTheChildExited() throws IOException {
        var wire = new FakeProcess();
        try (var rpc = new CodexStdio(wire)) {
            wire.messages.close();
            var lost = assertThrows(CodexExchangeException.class, () -> rpc.event(TimeUnit.SECONDS.toNanos(2)));
            assertEquals(Reason.DISCONNECTED, lost.reason());
            assertEquals(Reason.DISCONNECTED, assertThrows(CodexExchangeException.class, rpc::requireConnected).reason());
        }
    }

    @Test
    void failedWriteReportsOnlyAConfirmedChildExit() throws IOException {
        for (boolean exited : List.of(false, true)) {
            var wire = new FakeProcess() {
                @Override public OutputStream getOutputStream() {
                    return new OutputStream() {
                        @Override public void write(int value) throws IOException {
                            if (exited) destroy();
                            throw new IOException("private failure");
                        }
                    };
                }
            };
            try (var rpc = new CodexStdio(wire)) {
                var lost = assertThrows(CodexExchangeException.class, () -> rpc.send(Map.of("method", "initialized")));
                assertEquals(Stage.WRITE, lost.stage());
                assertEquals(exited ? Reason.PROCESS_EXITED : Reason.WRITE_FAILED, lost.reason());
                assertFalse(lost.toString().contains("private"));
                assertEquals(null, lost.getCause());
            }
        }
    }

    @Test
    void terminalDeadlineAndLocalClosureAreDistinct(@TempDir Path root) throws IOException {
        var wire = new FakeProcess();
        try (var server = wire.openTurn(root)) {
            var failure = assertThrows(CodexExchangeException.class,
                    () -> server.awaitCompletion(Duration.ZERO, ignored -> {}));
            assertEquals(Stage.COMPLETION, failure.stage());
            assertEquals(Reason.DEADLINE, failure.reason());
        }
        var local = new CodexStdio(new FakeProcess());
        local.close();
        assertEquals(Reason.CLOSED, assertThrows(CodexExchangeException.class, () -> local.event(1)).reason());
    }

    @Test
    void successfulAndPartialAnswersAreRedactedInDiagnostics() {
        var answer = new CodexAppServer.Completion("completed", "private");
        assertEquals("private", answer.text());
        assertFalse(answer.toString().contains("private"));
        var frame = new CodexStdio.Frame(4, JSON.createObjectNode().put("delta", "private"));
        assertFalse(frame.toString().contains("private"));
    }

    static class FakeProcess extends Process {
        private final Pipe pipe = Pipe.open();
        private final InputStream input = Channels.newInputStream(pipe.source());
        private final OutputStream messages = Channels.newOutputStream(pipe.sink());
        private final ArrayDeque<String> script = new ArrayDeque<>();
        private int outstanding;
        private final CompletableFuture<Void> requestSent = new CompletableFuture<>();
        private final CompletableFuture<Void> interruptSent = new CompletableFuture<>();
        private final CompletableFuture<Void> steerSent = new CompletableFuture<>();
        private final ByteArrayOutputStream output = new ByteArrayOutputStream() {
            private int flushed;

            @Override
            public void flush() throws IOException {
                if (count == flushed) return;
                var last = JSON.readTree(buf, flushed, count - flushed);
                flushed = count;
                if (!last.has("method") || !last.has("id")) return;
                synchronized (FakeProcess.this) {
                    outstanding++;
                    drain();
                }
                requestSent.complete(null);
                if ("turn/interrupt".equals(last.path("method").textValue())) {
                    interruptSent.complete(null);
                }
                if ("turn/steer".equals(last.path("method").textValue())) {
                    steerSent.complete(null);
                }
            }
        };
        private final AtomicBoolean alive = new AtomicBoolean(true);

        FakeProcess() throws IOException {
        }

        // Deliver scripted acknowledgements only after a client request, preserving event order.
        synchronized void send(String frames) throws IOException {
            frames.lines().forEach(script::add);
            drain();
        }

        private void drain() throws IOException {
            while (!script.isEmpty()) {
                String line = script.getFirst();
                if (line.startsWith("{")) {
                    var frame = JSON.readTree(line);
                    if (frame.has("id") && !frame.has("method")) {
                        if (outstanding == 0) return;
                        outstanding--;
                    }
                }
                write(script.removeFirst() + "\n");
            }
        }

        private void write(String frames) throws IOException {
            messages.write(frames.getBytes(StandardCharsets.UTF_8));
            messages.flush();
        }

        void thread(Path root, String mode) throws IOException {
            thread(root, mode, 1);
        }

        CodexAppServer openTurn(Path root) throws IOException {
            var rpc = new CodexStdio(this);
            String name = "Mathematical Days with Dr. Lævateinn";
            send(JSON.writeValueAsString(Map.of("id", 1, "result", Map.of(
                    "userAgent", name + "/" + CodexAppServer.REQUIRED_VERSION + " (synthetic)"))) + "\n");
            var handshake = rpc.request("initialize", Map.of("clientInfo", Map.of("name", name, "version", "test")));
            CodexAppServer.verifyUserAgent(handshake.get("userAgent").textValue());
            rpc.send(Map.of("method", "initialized"));
            var server = new CodexAppServer(rpc, root);
            thread(root, "readOnly", 2);
            server.startThread("chosen");
            send("""
                    {"id":3,"result":{"turn":{"id":"A"}}}
                    """);
            server.startTurn("Proposal", "high");
            return server;
        }

        private void thread(Path root, String mode, int id) throws IOException {
            thread(root, Map.of("id", "T", "ephemeral", false), Map.of("type", mode), id);
        }

        private void thread(Path root, Map<String, ?> thread, Object sandbox, int id) throws IOException {
            send(JSON.writeValueAsString(Map.of("id", id, "result", Map.of(
                    "thread", thread, "model", "chosen", "modelProvider", CodexProcess.PROVIDER,
                    "cwd", root.toString(), "approvalPolicy", "never", "sandbox", sandbox))) + "\n");
        }

        JsonNode sent(int index) throws IOException {
            return JSON.readTree(output.toString(StandardCharsets.UTF_8).lines().toList().get(index));
        }

        JsonNode reply(String id) throws IOException {
            for (String line : output.toString(StandardCharsets.UTF_8).lines().toList()) {
                JsonNode frame = JSON.readTree(line);
                if (!frame.has("method") && id.equals(frame.path("id").asText())) {
                    return frame;
                }
            }
            throw new AssertionError("Missing reply " + id);
        }

        @Override public InputStream getInputStream() { return input; }
        @Override public OutputStream getOutputStream() { return output; }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public boolean isAlive() { return alive.get(); }
        @Override public int waitFor() { return 0; }
        @Override public int exitValue() { return 0; }

        @Override
        public void destroy() {
            if (alive.getAndSet(false)) {
                try {
                    messages.close();
                } catch (IOException error) {
                    throw new AssertionError(error);
                }
            }
        }
    }
}
