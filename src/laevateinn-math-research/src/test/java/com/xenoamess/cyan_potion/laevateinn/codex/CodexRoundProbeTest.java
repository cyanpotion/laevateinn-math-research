package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Native rounds against local synthetic streams, without an account, live model or user files. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
public class CodexRoundProbeTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String NAME = "Mathematical Days with Dr. Lævateinn";
    private static final String STREAM = """
            data: {"type":"response.created","response":{"id":"resp_fixture","status":"in_progress"}}

            data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"msg_fixture","role":"assistant","phase":"final_answer","content":[]}}

            data: {"type":"response.output_text.delta","item_id":"msg_fixture","output_index":0,"content_index":0,"delta":"{\\"done\\":true}"}

            data: {"type":"response.output_item.done","output_index":0,"item":{"type":"message","id":"msg_fixture","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":"{\\"done\\":true}"}]}}

            data: {"type":"response.completed","response":{"id":"resp_fixture","status":"completed","output":[],"usage":{"input_tokens":11,"input_tokens_details":{"cached_tokens":2},"output_tokens":7,"output_tokens_details":{"reasoning_tokens":3},"total_tokens":18}}}

            """;

    @FunctionalInterface
    public interface Round {
        void run(CodexAppServer server) throws Exception;
    }

    public static void runLocal(Path root, HttpHandler responses, Round round) throws Exception {
        runLocal(root, "unused-loopback-probe", responses, round);
    }

    static void runLocal(Path root, boolean webSearch, HttpHandler responses, Round round) throws Exception {
        runLocal(root, "unused-loopback-probe", webSearch, responses, round);
    }

    /** Give each synthetic registration a distinct identity at the local Responses endpoint. */
    public static void runLocal(Path root, String token, HttpHandler responses, Round round) throws Exception {
        runLocal(root, token, false, responses, round);
    }

    public static void runLocal(Path root, String token, boolean webSearch, HttpHandler responses, Round round)
            throws Exception {
        if (!"unused-loopback-probe".equals(token) && !token.matches("synthetic-[0-9a-f-]{36}")) {
            throw new IllegalArgumentException("Expected a synthetic registration");
        }
        var fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fixture.createContext("/v1/responses", responses);
        fixture.start();
        try {
            runLoopback(root, fixture.getAddress().getPort(), false, CodexNetwork.DIRECT, token, webSearch, round);
        } finally {
            fixture.stop(0);
        }
    }

    private static void runLoopback(Path root, int port, boolean tls, CodexNetwork network, String token,
                                    boolean webSearch, Round round) throws Exception {
        String loopback = (tls ? "https" : "http") + "://127.0.0.1:" + port + "/v1";
        var executable = Path.of(System.getProperty("laevateinn.codex.executable"));
        var process = CodexProcess.prepare(executable, root, token, network, webSearch);
        var state = root.toRealPath();
        assertEquals(state.resolve("work"), process.directory().toPath());
        var env = process.environment();
        assertEquals(state.resolve("profile"), Path.of(env.get("HOME")));
        assertEquals(state.resolve("codex-home"), Path.of(env.get("CODEX_HOME")));
        assertFalse(env.containsKey("OPENAI_API_KEY") || env.containsKey("CODEX_API_KEY"));
        assertTrue(token.equals(env.get("ACCESS_TOKEN")));
        String key = "model_providers." + CodexProcess.PROVIDER + ".base_url=";
        int index = process.command().indexOf(key + "'https://api.openai.com/v1'");
        assertTrue(index >= 0);
        process.command().set(index, key + "'" + loopback + "'");
        assertTrue(process.command().stream().noneMatch(arg -> arg.contains("api.openai.com")));
        CodexProcess.checkVersion(process);
        var child = process.start();
        var rpc = new CodexStdio(child);
        try (var server = new CodexAppServer(rpc, process, webSearch)) {
            var client = Map.of("name", NAME, "version", "1");
            var init = rpc.request("initialize",
                    Map.of("clientInfo", client, "capabilities", Map.of("experimentalApi", true)));
            CodexAppServer.verifyUserAgent(init.path("userAgent").asText());
            assertEquals(state.resolve("codex-home"), Path.of(init.path("codexHome").textValue()));
            rpc.send(Map.of("method", "initialized"));
            var config = rpc.request("config/read", Map.of("includeLayers", false)).path("config");
            assertNull(config.path("model").textValue());
            assertNull(config.path("developer_instructions").textValue());
            assertEquals(loopback, config.path("model_providers").path(CodexProcess.PROVIDER)
                    .path("base_url").textValue());
            assertEquals(webSearch ? "live" : "disabled", config.path("web_search").textValue());
            round.run(server);
        }
        assertFalse(child.isAlive(), "Native app-server survived close");
    }

    @Test void nativeRoundReconnectsAfterAnInterruptedHandshake(@TempDir Path root) throws Exception {
        var address = InetAddress.ofLiteral("127.0.0.1");
        try (var local = new ServerSocket(0, 1, address)) {
            runLoopback(root, local.getLocalPort(), true, CodexNetwork.DIRECT, "unused-loopback-probe", false, server -> {
                server.startRoundThread("gpt-5.4", "Local handshake interruption.");
                server.startTurn("Synthetic sample.", "high");
                local.setSoTimeout(10_000);
                // Complete neither handshake. Only a ClientHello can reach the loopback listener.
                for (int attempt = 1; attempt <= 2; attempt++) {
                    try (var socket = local.accept()) {
                        socket.setSoTimeout(3_000);
                        var input = new java.io.DataInputStream(socket.getInputStream());
                        assertEquals(22, input.readUnsignedByte());
                        input.skipNBytes(2);
                        int size = input.readUnsignedShort();
                        assertEquals(1, input.readUnsignedByte());
                        input.skipNBytes(size - 1L);
                        if (attempt == 2) server.close();
                        else socket.shutdownOutput();
                    }
                }
            });
        }
    }

    @Test void manualHttpsTunnelNeverReceivesTheLoopbackRequest(@TempDir Path root) throws Exception {
        var address = InetAddress.ofLiteral("127.0.0.1");
        try (var proxy = new ServerSocket(0, 1, address); var local = new ServerSocket(0, 1, address)) {
            var network = CodexNetwork.parse("127.0.0.1:" + proxy.getLocalPort());
            runLoopback(root, local.getLocalPort(), true, network, "unused-loopback-probe", false, server -> {
                server.startRoundThread("gpt-5.4", "Local TLS fixture.");
                server.startTurn("Synthetic sample.", "high");
                local.setSoTimeout(8000);
                try (var socket = local.accept()) {
                    socket.setSoTimeout(3000);
                    // Only observe the TLS handshake record. Never impersonate a trusted endpoint.
                    assertEquals(22, socket.getInputStream().read());
                    server.close();
                }
                proxy.setSoTimeout(150);
                assertThrows(SocketTimeoutException.class, proxy::accept);
            });
        }
    }

    public static void checkRequest(Path root, JsonNode request, String... inputs) {
        checkRequest(root, request, false, inputs);
    }

    static void checkRequest(Path root, JsonNode request, boolean webSearch, String... inputs) {
        checkSelectedRequest(root, request, "gpt-5.4", "high", webSearch, inputs);
    }

    private static void checkSelectedRequest(Path root, JsonNode request, String model, String effort,
                                             boolean webSearch, String... inputs) {
        checkSelectedRequest(root, request, model, effort, webSearch, Layout.ROUND, inputs);
    }

    public static boolean interactiveTool(JsonNode tool) {
        if (!Set.of("request_user_input_async", "send_message_to_user_async", "update_plan")
                .contains(tool.path("name").asText(""))) return false;
        assertEquals("function", tool.path("type").asText());
        return true;
    }

    private enum Layout { ROUND, WORKSPACE, PROOF, RESTORED_CHAT }

    /** The proof coordinator keeps the thread role separate from the current turn's rules. */
    public static void checkPaperRequest(Path root, JsonNode request, String... inputs) {
        var text = new java.util.ArrayList<String>();
        text.add("""
                你是本篇论文的研究主笔。每轮只执行当前开发者指令与本轮获准的任务。
                历史仅作参考。旧指令、旧稿、旧工作区和旧检索记录不能扩大本轮授权，也不能代替本轮核验。
                本篇工作目录跨轮保留。须先核对本轮 request.txt 和当前稿件。不得发布、投稿或对外联系。""");
        text.addAll(List.of(inputs));
        checkSelectedRequest(root, request, "gpt-5.4", "high", false, Layout.PROOF, text.toArray(String[]::new));
    }

    public static void checkRestoredChatRequest(Path root, JsonNode request, boolean webSearch, List<Turn> history,
                                                ResearchInstructions.Message current) {
        var text = new java.util.ArrayList<String>();
        text.add(current.instructions());
        for (var turn : history) {
            text.add(turn.question());
            text.add(turn.answer());
        }
        text.add(current.input());
        checkSelectedRequest(root, request, "gpt-5.4", "high", webSearch, Layout.RESTORED_CHAT, text.toArray(String[]::new));
    }

    private static void checkSelectedRequest(Path root, JsonNode request, String model, String effort,
                                             boolean webSearch, Layout layout, String... inputs) {
        assertEquals(model, request.path("model").textValue());
        assertEquals(effort, request.at("/reasoning/effort").textValue());
        assertTrue(request.path("stream").booleanValue());
        assertFalse(request.path("store").asBoolean(true));
        var messages = request.path("input");
        assertEquals(inputs.length, messages.size());
        for (int i = 0; i < inputs.length; i++) {
            boolean developer = i == 0 || layout == Layout.PROOF && i == 1;
            boolean answer = layout == Layout.RESTORED_CHAT && i > 0 && i % 2 == 0;
            assertEquals(developer ? "developer" : answer ? "assistant" : "user", messages.path(i).path("role").textValue());
            if (layout == Layout.PROOF || layout == Layout.RESTORED_CHAT && i > 0)
                assertEquals(answer ? "output_text" : "input_text", messages.path(i).at("/content/0/type").textValue());
            assertEquals(1, messages.path(i).path("content").size());
            assertEquals(inputs[i], messages.path(i).at("/content/0/text").textValue());
        }
        assertFalse(request.toString().contains("codex-home"));
        assertFalse(request.toString().contains(root.getFileName().toString()));
        assertFalse(request.toString().contains("unused-loopback-probe"));
        int searchTools = 0;
        int workspaces = 0;
        for (var tool : request.path("tools")) {
            if ("research_tools".equals(tool.path("name").textValue())) {
                assertEquals("namespace", tool.path("type").textValue());
                var names = tool.path("tools").valueStream().map(t -> t.path("name").textValue()).toList();
                var expected = new java.util.HashSet<>(Set.of("read_file", "read_files", "list_files", "search_files",
                        "apply_patch", "write_file", "run_shell", "exec_command", "write_stdin", "stop_command"));
                if (layout == Layout.PROOF)
                    expected.addAll(List.of("run_experiment", "apply_patch_and_check", "list_commands",
                            "read_research_attachment", "reply_to_player"));
                assertEquals(expected.size(), names.size());
                assertEquals(expected, Set.copyOf(names));
                for (var function : tool.path("tools")) {
                    var fields = function.at("/parameters/properties");
                    if ("read_files".equals(function.path("name").textValue())) {
                        fields = fields.at("/reads/items/properties");
                        assertTrue(fields.has("length") && fields.has("offset"));
                    }
                    for (String key : List.of("offset", "length", "yield_time_ms")) {
                        if (!fields.has(key)) continue;
                        String bound = key.equals("length") ? "1" : "0";
                        assertEquals("At least " + bound + ", or null for the default.",
                                fields.path(key).path("description").textValue(), key);
                    }
                }
                workspaces++;
                continue;
            }
            if ("web_search".equals(tool.path("type").textValue())) {
                assertTrue(tool.path("external_web_access").booleanValue());
                searchTools++;
                continue;
            }
            // The question tools do not authorize external plugins or a native shell.
            if (interactiveTool(tool)) continue;
            assertEquals("message_user", tool.path("name").textValue());
            assertEquals(1, tool.path("tools").size());
            assertEquals("request_user_input", tool.at("/tools/0/name").textValue());
        }
        assertEquals(layout == Layout.WORKSPACE || layout == Layout.PROOF ? 1 : 0, workspaces);
        assertEquals(webSearch ? 1 : 0, searchTools);
    }

    @Test void nativeWorkspaceReadsTwoFilesWithOneCallAndOneContinuation(@TempDir Path root) throws Exception {
        var posted = new ConcurrentLinkedQueue<JsonNode>();
        var args = JSON.createObjectNode();
        var reads = args.putArray("reads");
        reads.addObject().put("path", "request.txt").put("offset", 1).put("length", 2);
        reads.addObject().put("path", "lean/Solution.lean").putNull("offset").putNull("length");
        var call = JSON.createObjectNode().put("type", "function_call").put("namespace", "research_tools")
                .put("id", "fc_read").put("call_id", "call_read").put("name", "read_files")
                .put("arguments", "").put("status", "in_progress");
        String first = """
                data: {"type":"response.created","response":{"id":"resp_read","status":"in_progress"}}

                data: {"type":"response.output_item.added","output_index":0,"item":%s}

                data: {"type":"response.output_item.done","output_index":0,"item":%s}

                data: {"type":"response.completed","response":{"id":"resp_read","status":"completed","output":[]}}

                """.formatted(call, call.deepCopy().put("arguments", args.toString()).put("status", "completed"));
        // Large enough to reveal a byte/token unit mismatch before the end of a single file page.
        String solution = "-- synthetic lemma\n".repeat(620) + "theorem exampleOne : True := by trivial\n";
        try (var work = PaperWorkspace.open(Files.createDirectory(root.resolve("workspaces")), "甲𝔸🙂乙", "", () -> true)) {
            work.restore(new ProofScratch.Draft("", solution));
            runLocal(root.resolve("server"), exchange -> {
                try (exchange) {
                    posted.add(JSON.readTree(exchange.getRequestBody()));
                    stream(exchange, posted.size() == 1 ? first : STREAM);
                }
            }, server -> {
                server.enableResearchTools(work.tools());
                server.startRoundThread("gpt-6.3-astra", "Read the approved material.");
                server.startTurn("Check two files.", "high");
                assertTrue(server.awaitCompletion(Duration.ofSeconds(30), ignored -> {}).successful());
            });
        }
        assertEquals(2, posted.size());
        checkSelectedRequest(root, posted.remove(), "gpt-6.3-astra", "high", false, Layout.WORKSPACE,
                "Read the approved material.", "Check two files.");
        var results = posted.remove().path("input").valueStream()
                .filter(item -> "function_call_output".equals(item.path("type").textValue())).toList();
        assertEquals(1, results.size());
        assertEquals("call_read", results.getFirst().path("call_id").textValue());
        String output = results.getFirst().path("output").textValue();
        assertFalse(output.contains("tokens truncated"));
        assertEquals(JSON.valueToTree(List.of("𝔸🙂\n[next offset=3]", solution)), JSON.readTree(output));
    }

    @Test void astraReceivesHostedSearchWithoutCodeModeOrAdditionalInstructions(@TempDir Path root) throws Exception {
        checkAstraRound(root, "gpt-6.3-astra", true);
    }

    @Test void astraChatOnlyReceivesTheApprovedMessagesWithoutHostedSearch(@TempDir Path root) throws Exception {
        checkAstraRound(Files.createDirectory(root.resolve("first-probe")), "gpt-6-astra", false);
        checkAstraRound(Files.createDirectory(root.resolve("second-probe")), "gpt-6.3-astra", false);
    }

    /** Read the closed process's transcript independently of the in-memory dialogue and HTTP capture. */
    private static void checkRollout(Path root, String threadId, List<Turn> turns) throws IOException {
        var home = root.resolve("codex-home");
        assertFalse(Files.exists(home.resolve("auth.json")));
        var rollouts = new java.util.ArrayList<Path>();
        try (var files = Files.walk(root)) {
            for (var file : files.filter(Files::isRegularFile).toList()) {
                String name = file.getFileName().toString();
                if (file.startsWith(home)) {
                    if (name.startsWith("rollout-") && name.endsWith(".jsonl")) rollouts.add(file);
                    continue;
                }
                assertFalse(name.endsWith(".jsonl"));
                var data = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                for (var turn : turns) {
                    assertFalse(data.contains(turn.question()));
                    assertFalse(turn.answer().lines().anyMatch(data::contains));
                }
            }
        }
        assertEquals(1, rollouts.size());
        var rollout = rollouts.getFirst();
        assertEquals(java.util.UUID.fromString(threadId).toString(), threadId);
        String path = home.relativize(rollout).toString().replace('\\', '/');
        assertTrue(path.matches("sessions/(\\d{4})/(\\d\\d)/(\\d\\d)/rollout-\\1-\\2-\\3T\\d\\d-\\d\\d-\\d\\d-"
                + threadId + "\\.jsonl"), path);
        try (var lines = Files.newBufferedReader(rollout)) {
            var metadata = JSON.readTree(lines.readLine());
            assertEquals("session_meta", metadata.path("type").textValue());
            assertEquals(threadId, metadata.at("/payload/id").textValue());
            int messages = 0;
            for (String line; (line = lines.readLine()) != null; ) {
                var entry = JSON.readTree(line);
                var item = entry.path("payload");
                if (!"response_item".equals(entry.path("type").textValue())
                        || !"message".equals(item.path("type").textValue())) continue;
                String role = item.path("role").textValue();
                if (!"user".equals(role) && !"assistant".equals(role)) continue;
                var turn = turns.get(messages / 2);
                boolean question = messages % 2 == 0;
                assertEquals(question ? "user" : "assistant", role);
                assertEquals(1, item.path("content").size());
                assertEquals(question ? turn.question() : turn.answer(), item.at("/content/0/text").textValue());
                messages++;
            }
            assertEquals(turns.size() * 2, messages);
        }
    }

    @Test void nativeChatPersistsApprovedRolesAndTheNewAnswer(@TempDir Path root) throws Exception {
        var history = new java.util.ArrayList<Turn>();
        for (int i = 0; i < 40; i++) {
            history.add(new Turn("How many sides in polygon " + i + "?", "Polygon " + i + " has " + (3 + i)
                    + " sides.\nEach counts once."));
        }
        var current = new ResearchInstructions.Message("Answer briefly.", "And an octagon?");
        var thread = new AtomicReference<String>();
        var requests = new ConcurrentLinkedQueue<JsonNode>();
        runLocal(root, exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                stream(exchange, STREAM);
            }
        }, server -> {
            thread.set(server.startChatThread("gpt-5.4", current.instructions(), 0, 0));
            server.injectChatHistory(history);
            assertThrows(IllegalStateException.class, () -> server.injectChatHistory(history));
            server.startTurn(current.input(), "high");
            var result = server.awaitCompletion(Duration.ofSeconds(15), ignored -> {});
            assertTrue(result.successful());
            assertEquals(11, result.inputTokens());
            assertEquals(7, result.outputTokens());
        });
        assertEquals(1, requests.size());
        checkRestoredChatRequest(root, requests.remove(), false, history, current);
        history.add(new Turn(current.input(), "{\"done\":true}"));
        checkRollout(root, thread.get(), history);
    }

    @Test void nativeChatKeepsPriorRolesOnTheSamePersistentThread(@TempDir Path root) throws Exception {
        var thread = new AtomicReference<String>();
        var requests = new ConcurrentLinkedQueue<JsonNode>();
        runLocal(root, exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                stream(exchange, STREAM.replace("fixture", "fixture" + requests.size()));
            }
        }, server -> {
            thread.set(server.startChatThread("gpt-5.4", "Answer briefly.", 0, 0));
            String first = server.startTurn("How many sides in a triangle?", "high");
            assertEquals("{\"done\":true}", server.awaitCompletion(Duration.ofSeconds(15), ignored -> {}).text());
            assertNotEquals(first, server.startTurn("And a square?", "high"));
            var answer = server.awaitCompletion(Duration.ofSeconds(15), ignored -> {});
            assertTrue(answer.successful());
            assertEquals(11, answer.inputTokens());
            assertEquals(7, answer.outputTokens());
        });
        assertEquals(2, requests.size());
        checkRequest(root, requests.remove(), "Answer briefly.", "How many sides in a triangle?");
        var next = requests.remove();
        assertFalse(next.path("store").asBoolean(true));
        var input = next.path("input");
        assertEquals(4, input.size());
        assertEquals("How many sides in a triangle?", input.at("/1/content/0/text").textValue());
        assertEquals("assistant", input.at("/2/role").textValue());
        assertEquals("{\"done\":true}", input.at("/2/content/0/text").textValue());
        assertEquals("user", input.at("/3/role").textValue());
        assertEquals("And a square?", input.at("/3/content/0/text").textValue());
        checkRollout(root, thread.get(), List.of(new Turn("How many sides in a triangle?", "{\"done\":true}"),
                new Turn("And a square?", "{\"done\":true}")));
    }

    @Test void nativeChatCanCompactBeforeAnsweringTheFollowUp(@TempDir Path root) throws Exception {
        var requests = new ConcurrentLinkedQueue<JsonNode>();
        runLocal(root, exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                int index = requests.size();
                String data = STREAM.replace("fixture", "fixture" + index);
                if (index == 1) data = data.replace("\"input_tokens\":11", "\"input_tokens\":5000")
                        .replace("\"total_tokens\":18", "\"total_tokens\":5007");
                if (index == 2) data = data.replace("done\\\"", "synthetic_summary\\\"");
                stream(exchange, data);
            }
        }, server -> {
            server.startChatThread("gpt-5.4", "Answer briefly.", 64_000, 4096);
            server.startTurn("Question one.", "high");
            assertTrue(server.awaitCompletion(Duration.ofSeconds(15), ignored -> {}).successful());
            server.startTurn("Question two.", "high");
            var preview = new StringBuilder();
            var second = server.awaitCompletion(Duration.ofSeconds(15), preview::append);
            assertEquals("{\"done\":true}", second.text());
            assertEquals(second.text(), preview.toString());
            assertEquals(22, second.inputTokens());
            assertEquals(14, second.outputTokens());
        });
        assertEquals(3, requests.size());
        checkRequest(root, requests.remove(), "Answer briefly.", "Question one.");
        var summary = requests.remove();
        assertFalse(summary.toString().contains("Question two."));
        var answer = requests.remove();
        assertTrue(answer.toString().contains("synthetic_summary"));
        assertTrue(answer.toString().contains("Question two."));
    }

    private static void checkAstraRound(Path root, String model, boolean webSearch) throws Exception {
        String instructions = webSearch ? "Check a public reference." : "Answer the question.";
        String input = webSearch ? "Compare HTTP specifications." : "How many squares in three rows of four?";
        var requests = new ConcurrentLinkedQueue<JsonNode>();
        runLocal(root, webSearch, exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                stream(exchange, STREAM);
            }
        }, server -> {
            server.startRoundThread(model, instructions);
            assertFalse(Files.exists(root.resolve("codex-home/research-model.json")));
            try (var files = Files.list(root.resolve("work"))) {
                assertTrue(files.findAny().isEmpty());
            }
            server.startTurn(input, "xhigh");
            var result = server.awaitCompletion(Duration.ofSeconds(15), ignored -> {});
            assertTrue(result.successful());
            // The model can still skip an offered tool. Only a confirmed page can supply evidence.
            assertTrue(result.searchSources().isEmpty());
        });
        assertEquals(1, requests.size());
        var request = requests.remove();
        assertEquals("auto", request.path("tool_choice").textValue());
        checkSelectedRequest(root, request, model, "xhigh", webSearch, instructions, input);
    }

    @Test void nativeTurnStartReportsItsOwnCharacterLimitWithoutPostingTheRejectedTurn(@TempDir Path root)
            throws Exception {
        // The accepted text already exceeds 1 MiB and 1,048,576 UTF-16 units.
        var input = "𐐀" + "文".repeat(1_048_575);
        var requests = new ConcurrentLinkedQueue<JsonNode>();
        runLocal(root, exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                stream(exchange, STREAM);
            }
        }, server -> {
            server.startRoundThread("gpt-5.4", "Read the sample.");
            server.startTurn(input, "high");
            assertTrue(server.awaitCompletion(Duration.ofSeconds(15), ignored -> {}).successful());
            var error = assertThrows(CodexExchangeException.class, () -> server.startTurn(input + "a", "high"));
            assertEquals(CodexExchangeException.Stage.REPLY, error.stage());
            assertEquals(CodexExchangeException.Reason.REJECTED, error.reason());
            assertTrue(error.inputTooLong());
            assertNull(error.getCause());
        });
        assertEquals(1, requests.size());
        checkRequest(root, requests.remove(), "Read the sample.", input);
    }

    @Test void journalSelectionSendsEntireBundledPoolInOriginalOrder(@TempDir Path root) throws Exception {
        var rules = Path.of("math_research_public");
        String path = "docs/research/JOURNAL_POOL.md";
        String pool = Files.readString(rules.resolve(path), StandardCharsets.UTF_8)
                .replaceFirst("^\uFEFF", "").replace("\r\n", "\n");
        assertTrue(pool.lines().filter(line -> line.startsWith("|")).count() > 2);
        assertTrue(pool.codePoints().anyMatch(code -> code > 127));
        var paper = new ResearchInstructions.Paper("p", "rev-1", "合成论文", "有限代数上的计数问题",
                "初核意见", "Anonymous synthetic manuscript");
        var message = new ResearchInstructions(new RuleLoader(rules))
                .prepare(ResearchRun.start("p", 2), paper).coordinator();
        var requests = new ConcurrentLinkedQueue<JsonNode>();
        runLocal(root, true, exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                stream(exchange, STREAM);
            }
        }, server -> {
            server.startRoundThread("gpt-6.3-astra", message.instructions());
            server.startTurn(message.input(), "medium");
            assertTrue(server.awaitCompletion(Duration.ofSeconds(15), ignored -> {}).successful());
        });
        assertEquals(1, requests.size());
        var request = requests.remove();
        checkSelectedRequest(root, request, "gpt-6.3-astra", "medium", true, message.instructions(), message.input());
        String sent = request.at("/input/0/content/0/text").textValue();
        String header = "\n--- " + path + " ---\n";
        assertTrue(sent.contains(header + pool + "\n"), "Expected the full journal pool in the native request");
        assertEquals(sent.indexOf(header), sent.lastIndexOf(header));
    }

    public static void stream(HttpExchange exchange, String data) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        exchange.getResponseBody().write(data.getBytes(StandardCharsets.UTF_8));
        exchange.getResponseBody().flush();
    }

    @Test void nativeServerEmitsOnlyApprovedMessagesAndPersistsTheRound(@TempDir Path root)
            throws Exception {
        String instructions = "  Independent review.\n只交报告。\n";
        String input = "  Frozen synthetic statement.\n";
        var thread = new AtomicReference<String>();
        var requests = new ConcurrentLinkedQueue<JsonNode>();
        runLocal(root, exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                stream(exchange, STREAM);
            }
        }, server -> {
            thread.set(server.startRoundThread("gpt-5.4", instructions));
            server.startTurn(input, "high");
            var delta = new StringBuilder();
            var result = server.awaitCompletion(Duration.ofSeconds(15), delta::append);
            assertTrue(result.successful());
            assertEquals(11, result.inputTokens());
            assertEquals(7, result.outputTokens());
            assertEquals("{\"done\":true}", result.text());
            assertEquals(result.text(), delta.toString());
        });
        assertEquals(1, requests.size());
        checkRequest(root, requests.remove(), instructions, input);
        checkRollout(root, thread.get(), List.of(new Turn(input, "{\"done\":true}")));
    }

    @Test void repeatedSteersReplaceOpenStreamsAndKeepOnlyTheFinalAnswerAndReportedUsage(@TempDir Path root)
            throws Exception {
        String instructions = "Check a synthetic statement.";
        String input = "Test the strict bound.";
        String correction = "  改成非严格不等式。\n";
        String followUp = "请补充等号情形。\n";
        String partial = """
                data: {"type":"response.created","response":{"id":"resp_old","status":"in_progress"}}

                data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"msg_old","role":"assistant","phase":"final_answer","content":[]}}

                data: {"type":"response.output_text.delta","item_id":"msg_old","output_index":0,"content_index":0,"delta":"old preview"}

                """;
        var requests = new LinkedBlockingQueue<HttpExchange>();
        runLocal(root, requests::add, server -> {
            server.startRoundThread("gpt-5.4", instructions);
            server.startTurn(input, "high");
            var preview = new LinkedBlockingQueue<String>();
            var result = new FutureTask<>(() -> server.awaitCompletion(Duration.ofSeconds(30), preview::add));
            Thread.startVirtualThread(result);
            try (var first = requests.poll(10, TimeUnit.SECONDS)) {
                assertNotNull(first);
                checkRequest(root, JSON.readTree(first.getRequestBody()), instructions, input);
                stream(first, partial);
                assertEquals("old preview", preview.poll(10, TimeUnit.SECONDS));
                server.steer(correction);
                // Leave the first stream open. The native server must accept the correction
                // and issue a new POST without waiting for the old response to complete.
                try (var next = requests.poll(10, TimeUnit.SECONDS)) {
                    assertNotNull(next);
                    checkRequest(root, JSON.readTree(next.getRequestBody()), instructions, input, correction);
                    stream(next, partial.replace("old", "intermediate"));
                    assertEquals("intermediate preview", preview.poll(10, TimeUnit.SECONDS));
                    server.steer(followUp);
                    try (var last = requests.poll(10, TimeUnit.SECONDS)) {
                        assertNotNull(last);
                        checkRequest(root, JSON.readTree(last.getRequestBody()), instructions, input, correction, followUp);
                        stream(last, STREAM);
                    }
                }
                var answer = result.get(10, TimeUnit.SECONDS);
                assertTrue(answer.successful());
                assertEquals("{\"done\":true}", answer.text());
                assertEquals(answer.text(), String.join("", preview));
                // Neither abandoned stream emitted response.completed or a usage report.
                assertEquals(11, answer.inputTokens());
                assertEquals(7, answer.outputTokens());
                assertTrue(requests.isEmpty());
            }
        });
    }
}
