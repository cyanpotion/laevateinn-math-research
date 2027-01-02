package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexApprovals.Decision;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexApprovals.Display;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexApprovals.Kind;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexApprovals.Prompt;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Status;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(40)
class CodexApprovalsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String END = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"done"}}}
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;
    private static final String EXEC = """
            {"id":9,"method":"item/commandExecution/requestApproval","params":{"threadId":"T","turnId":"A","itemId":"C","command":"echo sample","cwd":"work"}}
            """;
    private static final String PATCH = """
            {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"fileChange","status":"inProgress","id":"P","changes":[{"path":"sample.txt","kind":{"type":"add"},"diff":"sample"}]}}}
            {"id":"p","method":"item/fileChange/requestApproval","params":{"threadId":"T","turnId":"A","itemId":"P"}}
            """;
    private static final String GRANT = """
            {"id":"r","method":"item/permissions/requestApproval","params":{"threadId":"T","turnId":"A","itemId":"R","cwd":"work","permissions":{"network":null,"fileSystem":{"read":["sample.txt"]}}}}
            """;
    private static final String LEGACY = """
            {"id":"old","method":"execCommandApproval","params":{"conversationId":"T","callId":"c","command":["echo","sample"],"cwd":"work"}}
            {"id":"file","method":"applyPatchApproval","params":{"conversationId":"T","callId":"p","fileChanges":{"sample.txt":{"type":"add","content":"sample"}}}}
            """;
    @TempDir Path root;

    private CodexAppServer open(CodexAppServerTest.FakeProcess wire, Display display, String frames) throws IOException {
        return open(wire, display, "", frames);
    }

    private CodexAppServer open(CodexAppServerTest.FakeProcess wire, Display display,
                                String early, String frames) throws IOException {
        var server = new CodexAppServer(new CodexStdio(wire), root);
        server.questions(display, CodexQuestions.Send::run);
        wire.send(JSON.writeValueAsString(Map.of("id", 1, "result", Map.of("thread", Map.of("id", "T",
                "ephemeral", false), "model", "chosen", "modelProvider", CodexProcess.PROVIDER,
                "cwd", root.toString(), "approvalPolicy", "untrusted", "approvalsReviewer", "user",
                "sandbox", Map.of("type", "readOnly")))) + "\n" + early + """
                {"id":2,"result":{"turn":{"id":"A"}}}
                """ + frames);
        server.startChatThread("chosen", "Test instructions", 128_000, 0);
        server.startTurn("Question", "high");
        return server;
    }

    @Test void explicitRepliesAreOnceOnlyAndNeverPersisted() throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        var seen = new ArrayList<Kind>();
        try (var server = open(wire, card -> {
            var p = card.approval();
            assertTrue(p.approvable());
            seen.add(p.kind());
            assertTrue(p.details().contains("sample"));
            assertFalse(card.submit(List.of()));
            assertTrue(p.respond(Decision.APPROVE_ONCE));
            assertEquals(Status.SENT, card.status());
            assertTrue(p.details().isEmpty());
            assertFalse(p.respond(Decision.APPROVE_ONCE));
        }, EXEC + EXEC + PATCH + GRANT + """
                {"method":"item/commandExecution/outputDelta","params":{"threadId":"T","turnId":"A","itemId":"C","delta":"sample"}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"id":"C","type":"commandExecution","status":"completed","exitCode":0}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"id":"P","type":"fileChange","status":"completed"}}}
                """ + END)) {
            assertEquals("done", server.awaitCompletion(Duration.ofSeconds(3), _ -> {}).text());
            assertEquals(List.of(Kind.COMMAND, Kind.FILE_CHANGE, Kind.PERMISSIONS), seen);
            assertEquals("read-only", wire.sent(0).at("/params/sandbox").textValue());
            var config = wire.sent(0).at("/params/config");
            assertFalse(config.has("shell_environment_policy.inherit"));
            assertFalse(config.has("shell_environment_policy.exclude"));
            if (config.has("shell_environment_policy.set")) {
                assertEquals(JSON.valueToTree(Map.of("SystemRoot", System.getenv("SystemRoot"))),
                        config.path("shell_environment_policy.set"));
            }
            assertEquals("untrusted", wire.sent(1).at("/params/approvalPolicy").textValue());
            assertEquals("accept", wire.reply("9").at("/result/decision").textValue());
            assertEquals("accept", wire.reply("p").at("/result/decision").textValue());
            assertEquals(JSON.readTree("""
                    {"scope":"turn","permissions":{"fileSystem":{"read":["sample.txt"]}}}
                    """), wire.reply("r").path("result"));
        }
    }

    @Test void approveDeclineAndCancelBothWireDialects() throws Exception {
        for (var decision : Decision.values()) {
            var wire = new CodexAppServerTest.FakeProcess();
            var prompts = new ArrayList<Prompt>();
            try (var server = open(wire, card -> {
                var prompt = card.approval();
                prompts.add(prompt);
                assertTrue(prompt.approvable());
                assertTrue(prompt.respond(decision));
                assertEquals(decision == Decision.APPROVE_ONCE ? Status.SENT : Status.DISMISSED, card.status());
            }, LEGACY + EXEC + PATCH + GRANT + END)) {
                assertEquals("done", server.awaitCompletion(Duration.ofSeconds(3), _ -> {}).text());
                assertEquals(5, prompts.size());
                assertEquals(5, prompts.stream().map(Prompt::id).distinct().count());
                var legacy = switch (decision) {
                    case APPROVE_ONCE -> JSON.readTree("\"approved\"");
                    case DECLINE -> JSON.readTree("{\"denied\":{\"rejection\":\"denied\"}}");
                    case CANCEL -> JSON.readTree("\"abort\"");
                };
                assertEquals(legacy, wire.reply("old").at("/result/decision"));
                assertEquals(legacy, wire.reply("file").at("/result/decision"));
                String value = switch (decision) {
                    case APPROVE_ONCE -> "accept";
                    case DECLINE -> "decline";
                    case CANCEL -> "cancel";
                };
                assertEquals(value, wire.reply("9").at("/result/decision").textValue());
                assertEquals(value, wire.reply("p").at("/result/decision").textValue());
                assertEquals("turn", wire.reply("r").at("/result/scope").textValue());
                assertEquals(decision != Decision.APPROVE_ONCE, wire.reply("r").at("/result/permissions").isEmpty());
            }
        }
    }

    @Test void callbacksForOneParentRemainSeparateAndNeverCreateARule() throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        var kinds = new ArrayList<Kind>();
        var variants = """
                {"id":"n","method":"item/commandExecution/requestApproval","params":{"threadId":"T","turnId":"A","itemId":"C","approvalId":"n0","networkApprovalContext":{"host":"sample.invalid","protocol":"https"},"proposedNetworkPolicyAmendments":[{"action":"allow","host":"sample.invalid"}]}}
                {"id":"s","method":"item/commandExecution/requestApproval","params":{"threadId":"T","turnId":"A","itemId":"C","kind":"writeStdin","approvalId":"s0","cwd":"work","command":"write_stdin --session-id 1 sample"}}
                {"id":"h","method":"item/commandExecution/requestApproval","params":{"threadId":"T","turnId":"A","itemId":"H","kind":"humanCommand","cwd":"work","command":"echo sample","additionalPermissions":{"network":{"enabled":true}}}}
                """;
        try (var server = open(wire, card -> {
            var p = card.approval();
            kinds.add(p.kind());
            assertEquals("once", p.scope());
            assertTrue(p.details().contains("sample"));
            assertTrue(p.respond(Decision.APPROVE_ONCE));
        }, variants + END)) {
            assertEquals("done", server.awaitCompletion(Duration.ofSeconds(3), _ -> {}).text());
            assertEquals(List.of(Kind.NETWORK, Kind.WRITE_STDIN, Kind.HUMAN_COMMAND), kinds);
            for (var id : List.of("n", "s", "h"))
                assertEquals(JSON.readTree("{\"decision\":\"accept\"}"), wire.reply(id).get("result"));
        }
    }

    @Test void turnGrantCannotCoverAnAdjacentPathOrAMoveOutOfTheDirectory() {
        var permissions = new CodexTurnPermissions();
        var request = JSON.createObjectNode().put("cwd", root.toString()).put("environmentId", "local");
        var grant = JSON.createObjectNode();
        var allowed = root.resolve("allowed");
        grant.putObject("fileSystem").putArray("write").add(allowed.toString());
        var changes = JSON.createArrayNode();
        var change = changes.addObject().put("path", allowed.resolve("file").toString()).put("diff", "change");
        var kind = change.putObject("kind").put("type", "update");
        assertFalse(permissions.covers(changes));
        permissions.granted(request, grant);
        assertTrue(permissions.covers(changes));
        kind.put("move_path", root.resolve("elsewhere").toString());
        assertFalse(permissions.covers(changes));
        kind.put("move_path", allowed.resolve("second").toString());
        assertTrue(permissions.covers(changes));
        change.put("path", root.resolve("allowed-suffix").resolve("file").toString());
        assertFalse(permissions.covers(changes));
        change.put("path", allowed.resolve("..").resolve("elsewhere").toString());
        assertFalse(permissions.covers(changes));
    }

    @Test void preAcknowledgementPreviewCannotSupplyAFutureApproval() throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        var lines = PATCH.lines().toList();
        try (var server = open(wire, card -> {
            var p = card.approval();
            assertEquals(Kind.FILE_CHANGE, p.kind());
            assertFalse(p.approvable());
            assertTrue(p.details().isEmpty());
            assertFalse(p.respond(Decision.APPROVE_ONCE));
            assertTrue(p.respond(Decision.DECLINE));
        }, lines.getFirst() + "\n", lines.getLast() + "\n" + END)) {
            assertEquals("done", server.awaitCompletion(Duration.ofSeconds(3), _ -> {}).text());
            assertEquals("decline", wire.reply("p").at("/result/decision").textValue());
        }
    }

    @Test void staleResolvedReplacedAndFinishedRequestsCannotRevive() throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        var prompts = new ArrayList<Prompt>();
        String stale = EXEC.replace("9,", "30,").replace("\"A\"", "\"other\"")
                + LEGACY.replace("\"T\"", "\"other\"");
        try (var server = open(wire, c -> prompts.add(c.approval()), stale + EXEC + PATCH + GRANT + """
                {"method":"item/fileChange/patchUpdated","params":{"threadId":"T","turnId":"A","itemId":"P","changes":[]}}
                {"method":"serverRequest/resolved","params":{"threadId":"T","requestId":9}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"fileChange","id":"P","status":"declined"}}}
                """ + END)) {
            assertEquals("done", server.awaitCompletion(Duration.ofSeconds(3), _ -> {}).text());
            assertEquals(3, prompts.size());
            for (var prompt : prompts) {
                assertEquals(Status.EXPIRED, prompt.status());
                assertTrue(prompt.details().isEmpty());
                assertFalse(prompt.respond(Decision.APPROVE_ONCE));
            }
            assertTrue(wire.reply("old").at("/result/decision/denied").isObject());
            assertEquals("decline", wire.reply("30").at("/result/decision").textValue());
            assertEquals("decline", wire.reply("p").at("/result/decision").textValue());
            assertThrows(AssertionError.class, () -> wire.reply("9"));
            assertThrows(AssertionError.class, () -> wire.reply("r"));
        }
    }

    @Test void interruptedOrRevokedAuthorityCannotWriteAnApproval() throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        var current = new AtomicBoolean(true);
        var seen = new AtomicReference<Prompt>();
        try (var server = open(wire, card -> {
            var p = card.approval();
            seen.set(p);
            current.set(false);
            assertFalse(p.respond(Decision.APPROVE_ONCE));
        }, EXEC)) {
            assertThrows(IOException.class, () -> server.awaitCompletion(Duration.ofSeconds(3), _ -> {}, current::get));
            assertEquals(Status.EXPIRED, seen.get().status());
            assertFalse(wire.isAlive());
            assertThrows(AssertionError.class, () -> wire.reply("9"));
        }
    }

    @Test void disablingTheSwitchRetiresTheChildEvenWhileItIsWaiting() throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        var stop = new AtomicReference<Runnable>();
        var display = new Display() {
            @Override public void accept(CodexQuestions.Card card) { fail("No prompt expected"); }
            @Override public void watch(Runnable callback) { assertTrue(stop.compareAndSet(null, callback)); }
            @Override public void unwatch(Runnable callback) { assertTrue(stop.compareAndSet(callback, null)); }
        };
        try (var server = open(wire, display, "")) {
            stop.get().run();
            assertNull(stop.get());
            assertFalse(wire.isAlive());
            assertFalse(server.connected());
        }
    }

    @Test void completedChangeMustMatchThePreviewThePlayerApproved() throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        String changed = PATCH.lines().findFirst().orElseThrow().replace("item/started", "item/completed")
                .replace("inProgress", "completed").replace("sample.txt", "other.txt");
        try (var server = open(wire, c -> assertTrue(c.approval().respond(Decision.APPROVE_ONCE)),
                PATCH + changed + "\n" + END)) {
            assertEquals(CodexAppServer.FailureKind.UNEXPECTED_TOOL,
                    server.awaitCompletion(Duration.ofSeconds(3), _ -> {}).failureKind());
            assertEquals("accept", wire.reply("p").at("/result/decision").textValue());
        }
    }

    @Test void aDeclinedProposalCannotAuthorizeOutputOrExecution() throws Exception {
        for (String evidence : List.of("""
                {"method":"item/commandExecution/outputDelta","params":{"threadId":"T","turnId":"A","itemId":"C","delta":"text"}}
                """, """
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"id":"C","type":"commandExecution","status":"completed","exitCode":0}}}
                """)) {
            var wire = new CodexAppServerTest.FakeProcess();
            try (var server = open(wire, c -> assertTrue(c.approval().respond(Decision.DECLINE)), EXEC + evidence + END)) {
                assertEquals(CodexAppServer.FailureKind.UNEXPECTED_TOOL,
                        server.awaitCompletion(Duration.ofSeconds(3), _ -> {}).failureKind());
            }
        }
    }

    @Test void unsupportedScopesAndSecretArgumentsAreRefuseOnly() throws Exception {
        for (var command : List.of("echo --password sample", "echo --token sample",
                "echo https://name:sample@host", "echo eyJaa.bbb.ccc", "example\u202e sample", "key --api-key=test")) {
            var params = JSON.readTree(EXEC.replace("echo sample", command)).path("params");
            var request = CodexApprovalRequest.parse(CodexApprovalRequest.EXEC, params, null);
            assertTrue(request.details().isEmpty());
            assertEquals("decline", JSON.valueToTree(request.reply(JSON.readTree("9"),
                    Decision.APPROVE_ONCE)).at("/result/decision").textValue());
        }
        var wire = new CodexAppServerTest.FakeProcess();
        var refused = new ArrayList<Kind>();
        String missingPatch = PATCH.lines().toList().getLast() + "\n";
        String secret = LEGACY.lines().findFirst().orElseThrow().replace("\"echo\"", "\"--token\"") + "\n";
        try (var server = open(wire, card -> {
            var p = card.approval();
            assertFalse(p.approvable());
            assertTrue(p.details().isEmpty());
            assertFalse(p.respond(Decision.APPROVE_ONCE));
            assertTrue(p.respond(Decision.DECLINE));
            refused.add(p.kind());
        }, missingPatch + secret + GRANT.replace("\"network\":null", "\"future\":true") +
                EXEC.replace("\"cwd\":", "\"availableDecisions\":[\"acceptForSession\"],\"cwd\":") + END)) {
            assertEquals("done", server.awaitCompletion(Duration.ofSeconds(3), _ -> {}).text());
            assertEquals(List.of(Kind.FILE_CHANGE, Kind.COMMAND, Kind.PERMISSIONS, Kind.COMMAND), refused);
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void stockServerRequestsApprovalForATemporaryPatch() throws Exception {
        var posts = new CopyOnWriteArrayList<JsonNode>();
        var kinds = new ArrayList<Kind>();
        CodexRoundProbeTest.runLocal(root, exchange -> {
            try (exchange) {
                posts.add(JSON.readTree(exchange.getRequestBody()));
                CodexRoundProbeTest.stream(exchange, posts.size() == 1 ? call(1, "apply_patch",
                        "*** Begin Patch\n*** Add File: sample.txt\n+example\n*** End Patch\n")
                        : CodexWebSearchProbeTest.chatResponse("done", null, null));
            }
        }, server -> {
            server.questions((Display) card -> {
                var prompt = card.approval();
                kinds.add(prompt.kind());
                assertTrue(prompt.details().contains("sample.txt"));
                assertTrue(prompt.respond(Decision.APPROVE_ONCE));
            }, CodexQuestions.Send::run);
            server.startChatThread("gpt-5.4", "Synthetic local patch.", 128_000, 0);
            server.startTurn("Work locally.", "high");
            assertEquals("done", server.awaitCompletion(Duration.ofSeconds(25), _ -> {}).text());
        });
        assertEquals(2, posts.size());
        assertEquals(List.of(Kind.FILE_CHANGE), kinds, () -> posts.get(1).path("input").toString());
        assertEquals("example", Files.readString(root.resolve("work/sample.txt")).strip());
        assertTrue(Files.notExists(root.resolve("codex-home/.sandbox-bin/codex.exe")));
    }

    @Test @Timeout(90) @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void writerCanKeepItsToolsDeclineACommandAndGrantOnlyTheRequestedDirectory() throws Exception {
        var posts = new CopyOnWriteArrayList<JsonNode>();
        var kinds = new ArrayList<Kind>();
        var grant = new ResearchTools(List.of(new ResearchTools.Definition("local_test", "Fixture",
                JSON.createObjectNode().put("type", "object"))), (_, _) -> fail("Unexpected workspace call"));
        CodexRoundProbeTest.runLocal(root, exchange -> {
            try (exchange) {
                posts.add(JSON.readTree(exchange.getRequestBody()));
                CodexRoundProbeTest.stream(exchange, switch (posts.size()) {
                    case 1 -> call(1, "exec_command", """
                            {"cmd":"echo sample > unapproved.txt"}""");
                    case 2 -> call(2, "exec_command", """
                            {"cmd":"echo sample > confirmed.txt"}""");
                    case 3 -> call(3, "request_permissions", """
                            {"permissions":{"file_system":{"write":["sample"]}},"reason":"Local sample directory"}""");
                    case 4 -> call(4, "apply_patch",
                            "*** Begin Patch\n*** Add File: sample/nested.txt\n+example\n*** End Patch\n");
                    default -> CodexWebSearchProbeTest.chatResponse("done", null, null);
                });
            }
        }, server -> {
            server.enableResearchTools(grant);
            server.questions((Display) card -> {
                var prompt = card.approval();
                kinds.add(prompt.kind());
                if (prompt.kind() == Kind.PERMISSIONS) {
                    assertEquals("turn", prompt.scope());
                    assertTrue(prompt.details().contains("sample"));
                    assertTrue(prompt.respond(Decision.APPROVE_ONCE));
                } else {
                    assertEquals(Kind.COMMAND, prompt.kind());
                    boolean approve = prompt.details().contains("confirmed.txt");
                    assertTrue(approve || prompt.details().contains("unapproved.txt"));
                    assertTrue(prompt.respond(approve ? Decision.APPROVE_ONCE : Decision.DECLINE));
                }
            }, CodexQuestions.Send::run);
            server.startCoordinatorThread("gpt-5.4", 128_000, 0);
            server.startCoordinatorTurn("Local test.", "Work locally.", "high", grant);
            var answer = server.awaitCompletion(Duration.ofSeconds(60), _ -> {});
            assertEquals("done", answer.text(), answer::toString);
        });
        assertEquals(5, posts.size());
        assertEquals(List.of(Kind.COMMAND, Kind.COMMAND, Kind.PERMISSIONS), kinds);
        assertTrue(posts.getFirst().path("tools").toString().contains("research_tools"));
        var receipt = posts.get(3).path("input").valueStream().filter(i -> i.has("output")).toList().getLast();
        var grantResult = JSON.readTree(receipt.path("output").textValue());
        assertEquals("turn", grantResult.path("scope").textValue());
        assertEquals(root.resolve("work/sample"), Path.of(grantResult.at("/permissions/file_system/write/0").textValue()));
        assertFalse(Files.exists(root.resolve("work/unapproved.txt")));
        assertTrue(Files.size(root.resolve("work/confirmed.txt")) > 0);
        assertEquals("example", Files.readString(root.resolve("work/sample/nested.txt")).strip());
        assertTrue(Files.notExists(root.resolve("codex-home/.sandbox-bin/codex.exe")));
    }

    private static String call(int n, String tool, String arguments) {
        boolean custom = "apply_patch".equals(tool);
        String field = custom ? "input" : "arguments";
        var added = JSON.createObjectNode().put("type", custom ? "custom_tool_call" : "function_call")
                .put("id", "fc_" + n).put("call_id", "call_" + n).put("name", tool)
                .put(field, "").put("status", "in_progress");
        var done = added.deepCopy().put(field, arguments).put("status", "completed");
        return """
                data: {"type":"response.created","response":{"id":"resp_%d","status":"in_progress"}}

                data: {"type":"response.output_item.added","output_index":0,"item":%s}

                data: {"type":"response.output_item.done","output_index":0,"item":%s}

                data: {"type":"response.completed","response":{"id":"resp_%d","status":"completed","output":[]}}

                """.formatted(n, added, done, n);
    }
}
