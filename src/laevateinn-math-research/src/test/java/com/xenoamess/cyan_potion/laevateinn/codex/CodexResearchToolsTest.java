package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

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

    private static final long FORTY_MINUTES = Duration.ofMinutes(40).toNanos();
    private static final String PROOF_TEXT = "  证明进度 𝔸\r\n  line two\n";

    private static ResearchTools proofGrant(ResearchTools.Handler handler) throws IOException {
        var fixture = grant(handler).definitions().getFirst();
        var check = new ResearchTools.Definition("apply_patch_and_check", "Test Lean check", fixture.inputSchema());
        return new ResearchTools(List.of(fixture, check), handler, true, true);
    }

    private static JsonNode reply(CodexResearchTools tools, CodexStdio rpc, CodexAppServerTest.FakeProcess wire,
                                  String turn, int id) throws IOException {
        var request = (ObjectNode) JSON.readTree(CALL);
        request.put("id", id);
        request.withObject("/params").put("turnId", turn).put("callId", "call_" + id);
        assertEquals(CodexResearchTools.Reply.HANDLED,
                tools.reply(rpc, request, System.nanoTime() + WAIT.toNanos(), () -> true));
        return wire.reply(Integer.toString(id)).required("result");
    }

    private static void assertProofReply(JsonNode result, String original, boolean reminder) {
        assertTrue(result.required("success").booleanValue());
        var parts = result.required("contentItems");
        assertEquals(reminder ? 2 : 1, parts.size());
        assertEquals("inputText", parts.at("/0/type").textValue());
        assertEquals(original, parts.at("/0/text").textValue());
        if (reminder) {
            assertEquals("inputText", parts.at("/1/type").textValue());
            String text = parts.at("/1/text").asText();
            assertTrue(text.contains("INCOMPLETE"));
            assertTrue(text.contains("lean/claims.json"));
        }
    }

    @Test void onlyTheCurrentCoordinatorCanReturnAnInstructionImageAlongsideWorkspaceTools() throws Exception {
        var path = root.resolve("private.png");
        ImageIO.write(new BufferedImage(3, 4, BufferedImage.TYPE_INT_RGB), "png", path.toFile());
        var image = ChatDocument.file(path);
        var group = UUID.randomUUID();
        var tools = new CodexResearchTools(grant((_, _) -> "ordinary")
                .withInstructionFiles(id -> group.equals(id) ? List.of(image) : List.of(), () -> true));
        var wire = new CodexAppServerTest.FakeProcess();
        try (var rpc = new CodexStdio(wire)) {
            rpc.enableResearchTools(tools);
            assertFalse(tools.chatAttachments());
            var request = (ObjectNode) JSON.readTree(CALL);
            request.withObject("/params").put("tool", "read_research_attachment").putObject("arguments")
                    .put("group", group.toString()).put("document", 1).put("format", "image").putNull("cursor")
                    .putArray("pages").add(1);
            assertEquals(CodexResearchTools.Reply.HANDLED,
                    tools.reply(rpc, request, System.nanoTime() + WAIT.toNanos(), () -> true));
            var parts = wire.reply("0").at("/result/contentItems");
            assertEquals("inputText", parts.at("/0/type").textValue());
            assertEquals(1, JSON.readTree(parts.at("/0/text").textValue()).at("/0/image").intValue());
            assertEquals("inputImage", parts.at("/1/type").textValue());
            assertEquals(image.image(1), parts.at("/1/imageUrl").textValue());
            // A new wire ID cannot reuse the attachment's model callId, even for another tool.
            var repeated = (ObjectNode) JSON.readTree(CALL);
            repeated.put("id", 1);
            assertEquals(CodexResearchTools.Reply.DUPLICATE,
                    tools.reply(rpc, repeated, System.nanoTime() + WAIT.toNanos(), () -> true));
            assertFalse(wire.reply("1").at("/result/success").asBoolean(true));
            assertProofReply(reply(tools, rpc, wire, "A", 2), "ordinary", false);
            tools.release();
            tools.bind(grant((_, _) -> "new").withInstructionFiles(_ -> List.of(), () -> true));
            request.put("id", 3);
            assertEquals(CodexResearchTools.Reply.HANDLED,
                    tools.reply(rpc, request, System.nanoTime() + WAIT.toNanos(), () -> true));
            assertEquals(1, wire.reply("3").at("/result/contentItems").size());
        }
    }

    @Test void proofReminderUsesToolReturnTimeOncePerTurnAndRestartsAtBind() throws Exception {
        var now = new AtomicLong(Duration.ofHours(2).toNanos());
        var first = proofGrant((_, _) -> {
            now.incrementAndGet();
            return PROOF_TEXT;
        });
        var tools = new CodexResearchTools(first, now::get);
        var wire = new CodexAppServerTest.FakeProcess();
        try (var rpc = new CodexStdio(wire)) {
            rpc.enableResearchTools(tools);
            // The second call crosses the boundary while the handler is running.
            now.addAndGet(FORTY_MINUTES - 2);
            assertProofReply(reply(tools, rpc, wire, "A", 1), PROOF_TEXT, false);
            assertProofReply(reply(tools, rpc, wire, "A", 2), PROOF_TEXT, true);
            now.addAndGet(FORTY_MINUTES);
            assertProofReply(reply(tools, rpc, wire, "A", 3), PROOF_TEXT, false);

            tools.release();
            now.addAndGet(FORTY_MINUTES);
            tools.bind(proofGrant((_, _) -> "next turn"));
            assertProofReply(reply(tools, rpc, wire, "B", 4), "next turn", false);
            now.addAndGet(FORTY_MINUTES + 1);
            assertProofReply(reply(tools, rpc, wire, "B", 5), "next turn", true);
            tools.release();
            tools.bind(new ResearchTools(first.definitions(), (_, _) -> "editor", true));
            now.addAndGet(FORTY_MINUTES + 1);
            assertProofReply(reply(tools, rpc, wire, "C", 6), "editor", false);
        }
    }

    @Test void failedToolDoesNotSendOrConsumeTheProofReminder() throws Exception {
        var now = new AtomicLong();
        var calls = new AtomicInteger();
        var tools = new CodexResearchTools(proofGrant((_, _) -> {
            if (calls.incrementAndGet() == 1) throw new IOException("Unavailable");
            return PROOF_TEXT;
        }), now::get);
        var wire = new CodexAppServerTest.FakeProcess();
        try (var rpc = new CodexStdio(wire)) {
            rpc.enableResearchTools(tools);
            now.addAndGet(FORTY_MINUTES + 1);
            var failure = reply(tools, rpc, wire, "A", 1);
            assertFalse(failure.required("success").booleanValue());
            assertEquals(0, failure.path("contentItems").size());
            assertFalse(failure.toString().contains("INCOMPLETE"));
            assertProofReply(reply(tools, rpc, wire, "A", 2), PROOF_TEXT, true);
        }
    }

    @Test void trialToolsAndInventoryAloneNeverTriggerAProofSubmissionReminder() throws Exception {
        ResearchTools.Handler handler = (_, _) -> PROOF_TEXT;
        var inventoryOnly = new ResearchTools(grant(handler).definitions(), handler, true);
        var checkOnly = new ResearchTools(proofGrant(handler).definitions(), handler, false);
        var rehearsal = new ResearchTools(proofGrant(handler).definitions(), handler, true);
        for (var grant : List.of(inventoryOnly, checkOnly, rehearsal)) {
            var now = new AtomicLong();
            var tools = new CodexResearchTools(grant, now::get);
            var wire = new CodexAppServerTest.FakeProcess();
            try (var rpc = new CodexStdio(wire)) {
                rpc.enableResearchTools(tools);
                now.addAndGet(FORTY_MINUTES + 1);
                assertProofReply(reply(tools, rpc, wire, "A", 1), PROOF_TEXT, false);
            }
        }
    }

    @Test void oversizedPagesNeverSkipTheUnreadMiddleOrFollowAnEmbeddedOffset() {
        var args = JSON.createObjectNode();
        String first = "🙂".repeat(11_994) + "甲";
        String full = first + "𝔸".repeat(2200) + "\n[next offset=99999999]";
        for (String tool : List.of("read_file", "read_evidence")) {
            assertEquals(first + "\n[next offset=41995]", CodexResearchTools.page(tool, args.put("offset", 30000), full));
            assertEquals(first + "\n[next offset=11995]", CodexResearchTools.page(tool, args.putNull("offset"), full));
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

    @Test void onlyAFreshApprovedRoundCanUseTheGrant() throws Exception {
        var tools = grant((_, _) -> fail("Unexpected execution"));
        try (var wire = new SyntheticCodexPipe(); var server = wire.open(root, CALL + ANSWER)) {
            start(server);
            assertThrows(IllegalStateException.class, () -> server.enableResearchTools(tools));
            assertTrue(server.awaitCompletion(WAIT, _ -> {}).successful());
            assertFalse(wire.sent(0).path("params").has("dynamicTools"));
            assertEquals(BooleanNode.FALSE, wire.sent(2).at("/result/success"));
            assertEquals("Research tool unavailable", wire.sent(2).at("/result/errorMessage").textValue());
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
            assertEquals(BooleanNode.FALSE, wire.sent(0).at("/params/ephemeral"));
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
            assertTrue(failure.completedTool());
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
            assertFalse(failure.completedTool());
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
    void nativeCoordinatorCanReadAnImageSubmittedAfterTheTurnStarted() throws Exception {
        var requests = new CopyOnWriteArrayList<JsonNode>();
        var path = root.resolve("private-name.png");
        ImageIO.write(new BufferedImage(4, 3, BufferedImage.TYPE_INT_RGB), "png", path.toFile());
        var picture = ChatDocument.file(path);
        var group = UUID.randomUUID();
        var args = JSON.createObjectNode().put("group", group.toString()).put("document", 1)
                .put("format", "auto").putNull("cursor");
        args.putArray("pages").add(1);
        var call = FUNCTION.replace("fixture_prefix", "read_research_attachment")
                .replace(JSON.writeValueAsString("{\"number\":2}"), JSON.writeValueAsString(args.toString()));
        var submitted = new CopyOnWriteArrayList<ChatDocument>();
        CodexRoundProbeTest.runLocal(root.resolve("server"), exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                int n = requests.size();
                if (n == 1) submitted.add(picture);
                CodexRoundProbeTest.stream(exchange, """
                        data: {"type":"response.created","response":{"id":"resp_%d","status":"in_progress"}}

                        %sdata: {"type":"response.completed","response":{"id":"resp_%d","status":"completed","output":[]}}

                        """.formatted(n, n == 1 ? call : MESSAGE, n));
            }
        }, server -> {
            var tools = grant((_, _) -> fail()).withInstructionFiles(id -> group.equals(id) ? submitted : List.of(),
                    () -> true);
            server.enableResearchTools(tools);
            server.startCoordinatorThread("gpt-5.4", 128_000, 0);
            server.startCoordinatorTurn("Read submitted materials only.", "Check the image.", "high", tools);
            assertEquals("finished", server.awaitCompletion(WAIT, _ -> {}).text());
        });
        assertEquals(2, requests.size());
        assertFalse(requests.getFirst().toString().contains("data:image"));
        assertFalse(requests.getLast().toString().contains("private-name.png"));
        var output = requests.getLast().path("input").valueStream()
                .filter(item -> "function_call_output".equals(item.path("type").asText())).findFirst().orElseThrow();
        assertEquals("call_1", output.path("call_id").textValue());
        assertEquals("input_text", output.at("/output/0/type").textValue());
        assertEquals("input_image", output.at("/output/1/type").textValue());
        assertEquals(picture.image(1), output.at("/output/1/image_url").textValue());
    }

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
