package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
final class CodexResearchToolsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration WAIT = Duration.ofSeconds(12);
    private static final String CALL = """
            {"method":"item/tool/call","id":0,"params":{"threadId":"T","turnId":"A","namespace":"research_tools","callId":"call_1","tool":"fixture_prefix","arguments":{"number":2}}}
            """;
    private static final String ANSWER = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"M","phase":"final_answer","text":"finished"}}}
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;
    @TempDir Path root;

    private static ResearchTools grant(ResearchTools.Handler handler) throws IOException {
        var schema = JSON.readTree("""
                {"type":"object","properties":{"number":{"type":"integer"}},"required":["number"],"additionalProperties":false}
                """);
        return new ResearchTools(List.of(new ResearchTools.Definition("fixture_prefix", "Test prefix", schema)), handler);
    }

    @Test void oversizedPagesNeverSkipTheUnreadMiddleOrFollowAnEmbeddedOffset() {
        var args = JSON.createObjectNode();
        String first = "🙂".repeat(9999) + "甲";
        String full = first + "𝔸".repeat(2200) + "\n[next offset=99999999]";
        for (String tool : List.of("read_file", "read_evidence")) {
            assertEquals(first + "\n[next offset=40000]", CodexResearchTools.page(tool, args.put("offset", 30000), full));
            assertEquals(first + "\n[next offset=10000]", CodexResearchTools.page(tool, args.putNull("offset"), full));
            String fits = "🙂".repeat(12000);
            assertSame(fits, CodexResearchTools.page(tool, args, fits));
        }
        assertSame(full, CodexResearchTools.page("run_shell", args, full));
        assertTrue(CodexResearchTools.page("read_files", args, full).contains("original offset"));
    }

    private static void start(CodexAppServer server) throws IOException {
        server.startRoundThread("chosen", "Synthetic instructions.");
        server.startTurn("Synthetic question.", "high");
    }

    @Test void onlyAnExplicitEphemeralRoundCanUseTheGrant() throws Exception {
        var tools = grant((_, _) -> fail("Unexpected execution"));
        try (var wire = new SyntheticCodexPipe(); var server = wire.open(root, CALL + ANSWER)) {
            start(server);
            assertThrows(IllegalStateException.class, () -> server.enableResearchTools(tools));
            assertTrue(server.awaitCompletion(WAIT, _ -> {}).successful());
            assertFalse(wire.sent(0).path("params").has("dynamicTools"));
            assertEquals(-32601, wire.sent(2).at("/error/code").intValue());
        }
        try (var wire = new SyntheticCodexPipe(); var server = wire.open(root, "", true)) {
            server.enableChatCitations();
            assertThrows(IllegalStateException.class, () -> server.enableResearchTools(tools));
        }
        try (var wire = new SyntheticCodexPipe(); var server = wire.open(root, ANSWER)) {
            server.enableResearchTools(tools);
            assertThrows(IOException.class, () -> server.startThread("chosen"));
            assertThrows(IOException.class, () -> server.resumeThread("old", "chosen"));
            start(server);
            assertTrue(server.awaitCompletion(WAIT, _ -> {}).successful());
            assertThrows(IllegalStateException.class, () -> server.startTurn("next", "high"));
        }
    }

    @Test void anApprovedProofInventoryCanExceedTheDefaultJacksonStringLength() throws Exception {
        int length = Math.min(ResearchTools.REPLY_BUFFER, JSON.getFactory().streamReadConstraints().getMaxStringLength() + 1);
        String inventory = "a".repeat(length - 1) + "z";
        var normal = grant((_, _) -> fail("Unexpected execution"));
        var proof = new ResearchTools(normal.definitions(), (_, _) -> fail("Unexpected execution"), true);
        // Whitespace asks the synthetic pipe to pass the notification straight through to the real decoder.
        try (var wire = new SyntheticCodexPipe(); var server = wire.open(root, " " + ANSWER.replace("finished", inventory))) {
            server.enableResearchTools(proof);
            start(server);
            var result = server.awaitCompletion(WAIT, _ -> {});
            assertTrue(result.successful());
            assertEquals(length, result.text().length());
            assertTrue(inventory.equals(result.text()));
        }
    }

    @Test void decoderPreservesRpcIdsAndRedactsLocalErrorsAndDuplicateCalls() throws Exception {
        var count = new AtomicInteger();
        var tools = grant((name, args) -> {
            assertEquals("fixture_prefix", name);
            assertEquals(2, args.path("number").intValue());
            if (count.incrementAndGet() == 2) throw new IOException("local path must stay private");
            return "summary";
        });
        var duplicate = CALL.replace("\"id\":0", "\"id\":\"other\"");
        var failure = CALL.replace("\"id\":0", "\"id\":2").replace("call_1", "call_2");
        try (var wire = new SyntheticCodexPipe(); var server = wire.open(root, CALL + duplicate + failure + ANSWER)) {
            server.enableResearchTools(tools);
            start(server);
            var result = server.awaitCompletion(WAIT, _ -> {});
            assertTrue(result.successful());
            assertEquals("finished", result.text());
            assertEquals(2, count.get());
            var group = wire.sent(0).at("/params/dynamicTools/0");
            assertEquals("namespace", group.path("type").textValue());
            assertEquals("research_tools", group.path("name").textValue());
            var spec = group.at("/tools/0");
            assertEquals("function", spec.path("type").textValue());
            assertEquals(tools.definitions().getFirst().inputSchema(), spec.path("inputSchema"));
            assertEquals(0, wire.sent(2).path("id").intValue());
            assertEquals("summary", wire.sent(2).at("/result/contentItems/0/text").textValue());
            assertEquals("other", wire.sent(3).path("id").textValue());
            assertFalse(wire.sent(3).at("/result/success").asBoolean(true));
            assertEquals(2, wire.sent(4).path("id").intValue());
            assertFalse(wire.sent(4).at("/result/success").asBoolean(true));
            assertFalse(wire.sent(4).toString().contains("private"));
        }
    }

    @Test void rejectsUnrelatedOrMalformedCallsAndOtherLocalTools() throws Exception {
        var count = new AtomicInteger();
        for (var wrong : List.of(CALL.replace("\"T\"", "\"foreign\""), CALL.replace("\"A\"", "\"old\""),
                CALL.replace("fixture_prefix", "exec_command"), CALL.replace("research_tools", "foreign"),
                CALL.replace("\"research_tools\"", "null"),
                CALL.replace("{\"number\":2}", "[]"), """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"commandExecution"}}}
                """)) {
            try (var wire = new SyntheticCodexPipe(); var server = wire.open(root, wrong + ANSWER)) {
                server.enableResearchTools(grant((_, _) -> "result" + count.incrementAndGet()));
                start(server);
                var result = server.awaitCompletion(WAIT, _ -> {});
                assertEquals(CodexAppServer.FailureKind.UNEXPECTED_TOOL, result.failureKind());
                assertEquals(0, count.get());
            }
        }
    }

    @Test void interruptCanReachTheServerWhileAHandlerIsWaiting() throws Exception {
        var entered = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        try (var wire = new SyntheticCodexPipe(); var server = wire.open(root, CALL)) {
            server.enableResearchTools(grant((_, _) -> {
                entered.countDown();
                try {
                    return new CountDownLatch(1).await(10, TimeUnit.SECONDS) ? "unexpected" : "timeout";
                } finally {
                    stopped.countDown();
                }
            }));
            start(server);
            var collecting = new FutureTask<>(() -> server.awaitCompletion(WAIT, _ -> {}));
            Thread.startVirtualThread(collecting);
            assertTrue(entered.await(4, TimeUnit.SECONDS));
            wire.send("""
                    {"id":3,"result":{}}
                    {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"interrupted"}}}
                    """);
            server.interrupt();
            assertEquals("turn/interrupt", wire.sent(2).path("method").asText());
            assertTrue(stopped.await(3, TimeUnit.SECONDS));
            assertEquals(CodexAppServer.FailureKind.INTERRUPTED, collecting.get(3, TimeUnit.SECONDS).failureKind());
        }
    }

    @Test void disconnectDuringAToolCannotAcceptAQueuedAnswer() throws Exception {
        var entered = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        try (var wire = new SyntheticCodexPipe(); var server = wire.open(root, CALL)) {
            server.enableResearchTools(grant((_, _) -> {
                entered.countDown();
                try {
                    new CountDownLatch(1).await();
                    return "late result";
                } finally {
                    stopped.countDown();
                }
            }));
            start(server);
            var collecting = new FutureTask<>(() -> assertThrows(CodexExchangeException.class,
                    () -> server.awaitCompletion(WAIT, _ -> {})));
            Thread.startVirtualThread(collecting);
            assertTrue(entered.await(4, TimeUnit.SECONDS));
            wire.send(ANSWER);
            wire.destroy();
            var failure = collecting.get(3, TimeUnit.SECONDS);
            assertEquals(CodexExchangeException.Stage.COMPLETION, failure.stage());
            assertEquals(CodexExchangeException.Reason.PROCESS_EXITED, failure.reason());
            assertTrue(stopped.await(3, TimeUnit.SECONDS));
            assertTrue(server.pendingTurn().isEmpty());
        }
    }

    @Test void stalledToolReplySharesTheTurnDeadline() throws Exception {
        var sink = new PipedOutputStream();
        var wire = new CodexAppServerTest.FakeProcess() {
            @Override public OutputStream getOutputStream() { return sink; }
        };
        // A single byte fits. With no reader the rest of the reply cannot flush.
        try (var pipe = new PipedInputStream(sink, 1); var rpc = new CodexStdio(wire)) {
            var tools = new CodexResearchTools(grant((_, _) -> "ready"));
            rpc.enableResearchTools(tools);
            var request = JSON.readTree(CALL);
            var replying = new FutureTask<>(() -> assertThrows(CodexExchangeException.class,
                    () -> tools.reply(rpc, request, System.nanoTime() + TimeUnit.SECONDS.toNanos(1), () -> true)));
            Thread.startVirtualThread(replying);
            var failure = replying.get(5, TimeUnit.SECONDS);
            assertEquals(1, pipe.available());
            assertEquals(CodexExchangeException.Stage.WRITE, failure.stage());
            assertEquals(CodexExchangeException.Reason.DEADLINE, failure.reason());
            assertFalse(wire.isAlive());
        }
    }

    @Test void handlerSharesTheTurnDeadlineAndCannotReturnALateResult() throws Exception {
        var stopped = new CountDownLatch(1);
        try (var wire = new SyntheticCodexPipe(); var server = wire.open(root, CALL + ANSWER)) {
            server.enableResearchTools(grant((_, _) -> {
                try {
                    new CountDownLatch(1).await();
                    return "late result";
                } finally {
                    stopped.countDown();
                }
            }));
            start(server);
            var failure = assertThrows(CodexExchangeException.class,
                    () -> server.awaitCompletion(Duration.ofSeconds(1), _ -> {}));
            assertEquals(CodexExchangeException.Reason.DEADLINE, failure.reason());
            assertTrue(stopped.await(3, TimeUnit.SECONDS));
            assertTrue(server.pendingTurn().isEmpty());
        }
    }

    private static final String FUNCTION = """
            data: {"type":"response.output_item.added","output_index":0,"item":{"type":"function_call","namespace":"research_tools","id":"fc_1","call_id":"call_1","name":"fixture_prefix","arguments":"","status":"in_progress"}}

            data: {"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","namespace":"research_tools","id":"fc_1","call_id":"call_1","name":"fixture_prefix","arguments":"{\\"number\\":2}","status":"completed"}}

            """;
    private static final String MESSAGE = """
            data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"msg_1","role":"assistant","phase":"final_answer","content":[]}}

            data: {"type":"response.output_item.done","output_index":0,"item":{"type":"message","id":"msg_1","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":"finished"}]}}

            """;

    @Test @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void nativeCoordinatorKeepsItsHistoryButCallsOnlyTheCurrentWorkspace() throws Exception {
        var requests = new CopyOnWriteArrayList<JsonNode>();
        var handled = new CopyOnWriteArrayList<String>();
        CodexRoundProbeTest.runLocal(root, exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                int n = requests.size();
                String response = n % 2 == 1 ? FUNCTION.replace("call_1", "call_" + n).replace("fc_1", "fc_" + n)
                        : MESSAGE.replace("msg_1", "msg_" + n).replace("finished", "reply-" + n);
                CodexRoundProbeTest.stream(exchange, """
                        data: {"type":"response.created","response":{"id":"resp_%d","status":"in_progress"}}

                        %sdata: {"type":"response.completed","response":{"id":"resp_%d","status":"completed","output":[]}}

                        """.formatted(n, response, n));
            }
        }, server -> {
            server.enableResearchTools(grant((_, _) -> fail("Schema registration cannot dispatch tools")));
            server.startCoordinatorThread("gpt-5.4", 128_000, 0);
            for (String step : List.of("first", "next")) {
                var workspace = grant((_, _) -> {
                    handled.add(step);
                    return "workspace-" + step;
                });
                assertThrows(IllegalStateException.class, () -> server.startTurn("unapproved", "high"));
                server.startCoordinatorTurn("Rules " + step, "Input " + step, "high", workspace);
                assertEquals(step.equals("first") ? "reply-2" : "reply-4",
                        server.awaitCompletion(WAIT, _ -> {}).text());
            }
        });
        assertEquals(List.of("first", "next"), handled);
        assertEquals(4, requests.size());
        assertTrue(requests.get(1).toString().contains("workspace-first"));
        var followUp = requests.get(2);
        assertTrue(followUp.toString().contains("reply-2"));
        var input = followUp.path("input");
        var rule = input.get(input.size() - 2);
        assertEquals("developer", rule.path("role").textValue());
        assertTrue(rule.at("/content/0/text").textValue().contains("Rules next"));
        assertEquals("Input next", input.get(input.size() - 1).at("/content/0/text").textValue());
        assertEquals("workspace-next", requests.getLast().path("input").valueStream()
                .filter(item -> "function_call_output".equals(item.path("type").asText()))
                .toList().getLast().path("output").textValue());
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void nativeToolAndHostedSearchCanCoexistInOneRoundWithoutAnyShell() throws Exception {
        var received = new CopyOnWriteArrayList<JsonNode>();
        var count = new AtomicInteger();
        CodexRoundProbeTest.runLocal(root, true, exchange -> {
            try (exchange) {
                received.add(JSON.readTree(exchange.getRequestBody()));
                int n = received.size();
                String body = """
                        data: {"type":"response.created","response":{"id":"resp_%d","status":"in_progress"}}

                        %sdata: {"type":"response.completed","response":{"id":"resp_%d","status":"completed","output":[]}}

                        """.formatted(n, n == 1 ? FUNCTION : MESSAGE, n);
                byte[] bytes = body.getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        }, server -> {
            server.enableResearchTools(grant((name, args) -> {
                count.incrementAndGet();
                return name + "-" + args.path("number").intValue();
            }));
            assertThrows(IllegalStateException.class, server::enableChatCitations);
            server.startRoundThread("gpt-6-astra", "Use only the synthetic example.");
            server.startTurn("Synthetic question.", "high");
            var result = server.awaitCompletion(WAIT, _ -> {});
            assertEquals("finished", result.text(), result.toString());
        });
        assertEquals(1, count.get());
        assertEquals(2, received.size());
        for (var request : received) {
            int search = 0, functions = 0;
            for (var entry : request.path("tools")) {
                switch (entry.path("type").asText()) {
                    case "web_search" -> search++;
                    case "namespace" -> {
                        if ("message_user".equals(entry.path("name").asText())) continue;
                        assertEquals("research_tools", entry.path("name").asText());
                        assertEquals(1, entry.path("tools").size());
                        assertEquals("function", entry.at("/tools/0/type").asText());
                        assertEquals("fixture_prefix", entry.at("/tools/0/name").asText());
                        functions++;
                    }
                    default -> fail("Unexpected tool");
                }
            }
            assertEquals(1, search);
            assertEquals(1, functions);
        }
        var output = received.getLast().path("input").valueStream()
                .filter(item -> "function_call_output".equals(item.path("type").asText())).findFirst().orElseThrow();
        assertEquals("call_1", output.path("call_id").asText());
        assertEquals("fixture_prefix-2", output.path("output").asText());
    }
}
