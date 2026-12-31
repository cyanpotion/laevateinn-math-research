package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofSources;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Loopback Responses peer for one synthetic paper. All routing, tool calls and receipts use the desktop path. */
public final class ResponsesJourney implements AutoCloseable {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String MODEL = "gpt-6-astra";
    enum AuthorGrant { WORKSPACE, WITH_ATTACHMENTS }

    record Call(String name, Map<String, ?> arguments, Consumer<String> check) {
        /** Only a running trial may insert a poll before the next planned workspace operation. */
        Call after(String output) {
            if (name.equals("apply_patch_and_check")) {
                assertTrue(output.startsWith("patched\n"), output);
                output = output.substring("patched\n".length());
            }
            if ((name.equals("apply_patch_and_check") || name.equals("write_stdin"))
                    && output.startsWith("session_id=")) {
                String id = output.lines().findFirst().orElseThrow().substring("session_id=".length());
                assertEquals(id, UUID.fromString(id).toString());
                if (name.equals("write_stdin")) assertEquals(arguments.get("session_id"), id);
                return new Call("write_stdin", Map.of("session_id", id, "chars", "",
                        "yield_time_ms", 30_000, "end_input", false), check);
            }
            check.accept(output);
            return null;
        }
    }
    private record Post(UUID request, int step, boolean independent) {}

    private final HttpServer server;
    final ResearchSession room;
    private final String id;
    private final UUID owner;
    private final String source;
    private final String repairSource;
    private final ProofSources files;
    private final AuthorGrant authorGrant;
    private final List<Post> posts = new ArrayList<>();
    private final List<Integer> turns = new ArrayList<>();
    private final ArrayDeque<Call> calls = new ArrayDeque<>();
    private int trialPolls;
    private volatile ResearchPilot.Channel script;
    private volatile AssertionError failure;
    private String answer;
    private boolean independent;
    private boolean evidence;

    public static void selectDirect(Path profile) throws IOException {
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
    }

    public ResponsesJourney(Path home, Path profile, String id, String source, ProofSources files, String repairSource)
            throws Exception {
        this(home, profile, id, source, files, repairSource, AuthorGrant.WITH_ATTACHMENTS);
    }

    ResponsesJourney(Path home, Path profile, String id, String source, ProofSources files, String repairSource,
                     AuthorGrant authorGrant) throws Exception {
        this.authorGrant = authorGrant;
        this.id = id;
        this.source = source;
        this.repairSource = repairSource;
        this.files = files;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", this::respond);
        var advisor = SyntheticAdvisor.remembered(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        try {
            server.start();
            room.accounts.refresh.close();
            assertEquals(Notebook.Harness.DIRECT, room.notebook.harness(id).orElseThrow());
            assertTrue(advisor.followPriority());
            var selected = advisor.profiles().stream().filter(p -> p.selected()).findFirst().orElseThrow();
            owner = selected.id();
            advisor.seedModels(selected, List.of(new Model(MODEL, "Test", List.of("xhigh"))));
            advisor.select(MODEL, "xhigh");
            StudioGoal.save(profile, id, "35");
        } catch (Exception | Error error) {
            close();
            throw error;
        }
    }

    public ResearchPilot.Channel channel(ResearchPilot.Channel script) throws IOException {
        useScript(script);
        var stage = room.notebook.run(id).orElseThrow().step();
        var channel = new StudioChannel(room, id, room.profile, 35, stage);
        assertEquals(StudioExecution.Mode.DIRECT, channel.mode());
        return channel;
    }

    void useScript(ResearchPilot.Channel script) {
        if (this.script != null) this.script.close();
        this.script = script;
    }

    /** Both synthetic providers issue the same real workspace operations and inspect each tool's exact result. */
    static List<Call> workspace(String input, ProofSources files, boolean repair, int attempt) {
        var calls = new ArrayList<Call>();
        int length = Math.min(input.codePointCount(0, input.length()), 64);
        int end = input.offsetByCodePoints(0, length);
        String prefix = input.substring(0, end) + (end == input.length() ? "" : "\n[next offset=" + length + "]");
        calls.add(new Call("read_file", Map.of("path", "request.txt", "offset", 0, "length", length),
                result -> assertEquals(prefix, result)));
        if (files == null) return calls;
        assertTrue(attempt == 1 || repair && attempt == 2);
        String version = System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        calls.add(new Call("run_shell", Map.of("command", "lean --version"),
                result -> assertTrue(result.startsWith("exit=0\nLean (version " + version + ","), result)));
        String path = "lean/Solution.lean";
        String tactic = "rw [Nat.add_mul, Nat.one_mul]";
        String broken = files.solution().replace(tactic, "rfl");
        boolean failFirst = repair && attempt == 1;
        if (!files.claims().isEmpty()) {
            if (attempt == 1) calls.add(new Call("write_file", Map.of("path", "lean/claims.json",
                    "content", files.claims()), result -> assertEquals("saved", result)));
            else calls.add(readBack("lean/claims.json", files.claims()));
        }
        if (attempt == 1) {
            calls.add(new Call("write_file", Map.of("path", "lean/Challenge.lean", "content", files.challenge()),
                    result -> assertEquals("saved", result)));
            calls.add(new Call("write_file", Map.of("path", path, "content", failFirst ? broken : files.solution()),
                    result -> assertEquals("saved", result)));
        } else {
            calls.add(readBack("lean/Challenge.lean", files.challenge()));
            calls.add(readBack(path, broken));
            String header = files.solution().lines().findFirst().orElseThrow();
            String patch = "*** Begin Patch\n*** Update File: " + path + "\n@@\n " + header
                    + "\n-  rfl\n+  " + tactic + "\n*** End Patch";
            calls.add(new Call("apply_patch_and_check", Map.of("patch", patch),
                    result -> assertEquals("exit=0", result.strip())));
            calls.add(readBack(path, files.solution()));
            return calls;
        }
        calls.add(new Call("run_shell", Map.of("command", "lean " + path), result -> {
            if (failFirst) {
                assertTrue(result.startsWith("exit=1\n"), result);
                assertTrue(result.contains("Solution.lean:2:") && result.contains("rfl"), result);
            } else assertEquals("exit=0", result.strip());
        }));
        return calls;
    }

    private static Call readBack(String path, String content) {
        return new Call("read_file", Map.of("path", path, "offset", 0, "length", 1024),
                result -> assertEquals(content, result));
    }

    static boolean expectsEvidence(ResearchRun run, UUID request, String instructions) {
        if (run.step() != 5 && !(run.step() == 6 && instructions.contains("仅补审"))) return false;
        var calls = run.pending().calls();
        if (!request.equals(calls.independent()) && !request.equals(calls.coordinator())) return false;
        boolean current = !run.skipped().contains(4) && run.history().stream().anyMatch(e -> e.step() == 4
                && e.action() == ResearchRun.Action.PASS && e.report().revision().equals(run.pending().revision()));
        assertEquals(current, instructions.contains("research_tools.read_evidence"));
        return current;
    }

    static boolean citationAudit(int step, boolean search, String instructions) {
        return step == 6 && search && !instructions.contains("仅补审");
    }

    static Call readEvidence(String solution) {
        assertNotNull(solution);
        return new Call("read_evidence", Map.of("path", "Solution.lean", "offset", 0, "length", solution.length()),
                result -> assertEquals(solution, result));
    }

    static void checkTools(JsonNode definitions, String schema, boolean independent, boolean evidence,
                           boolean typeset, boolean citation) {
        checkTools(definitions, schema, independent, evidence, typeset, citation, AuthorGrant.WITH_ATTACHMENTS);
    }

    static void checkTools(JsonNode definitions, String schema, boolean independent, boolean evidence,
                           boolean typeset, boolean citation, AuthorGrant grant) {
        var expected = new ArrayList<String>();
        if (!independent) {
            expected.addAll(List.of("apply_patch", "list_files", "read_file", "read_files",
                    "run_shell", "search_files", "write_file", "exec_command", "write_stdin", "stop_command",
                    "run_experiment", "apply_patch_and_check", "list_commands"));
            if (grant == AuthorGrant.WITH_ATTACHMENTS) expected.add("read_research_attachment");
        }
        if (evidence) expected.add("read_evidence");
        if (citation || evidence && !independent) {
            expected.add("publication_updates");
            var update = definitions.valueStream().filter(d -> "publication_updates".equals(d.path("name").asText()))
                    .findFirst().orElseThrow().path(schema);
            assertFalse(update.path("additionalProperties").asBoolean(true));
            assertEquals(List.of("doi"), update.path("required").valueStream().map(JsonNode::asText).toList());
            assertEquals(1, update.path("properties").size());
            assertEquals("string", update.at("/properties/doi/type").asText());
        }
        assertEquals(expected.stream().sorted().toList(),
                definitions.valueStream().map(tool -> tool.path("name").asText()).sorted().toList());
        if (evidence) {
            var reader = definitions.valueStream().filter(t -> "read_evidence".equals(t.path("name").asText()))
                    .findFirst().orElseThrow();
            assertEquals(typeset
                            ? List.of("Challenge.lean", "Solution.lean", "article.txt", "build.json", "claims.json",
                                    "execution.json", "pages.txt")
                            : List.of("Challenge.lean", "Solution.lean", "claims.json", "execution.json"),
                    reader.path(schema).at("/properties/path/enum").valueStream().map(JsonNode::asText).sorted().toList());
        }
    }

    private synchronized ObjectNode next(UUID request, JsonNode body) throws Exception {
        var run = room.notebook.run(id).orElseThrow();
        int step = run.step();
        int number = posts.size() + 1;
        assertEquals(MODEL, body.path("model").asText());
        assertEquals("xhigh", body.at("/reasoning/effort").asText());
        var input = body.path("input");
        boolean search = body.path("tools").valueStream().anyMatch(t -> "web_search".equals(t.path("type").asText()));
        var tools = body.path("tools").valueStream().filter(t -> "namespace".equals(t.path("type").asText())
                && "research_tools".equals(t.path("name").asText())).findFirst();
        boolean referenceOpinion = false;
        if (input.size() == 1) {
            assertTrue(calls.isEmpty());
            var reserved = run.pending().calls();
            // The opinion follows both reserved roles in the same attempt and has its own request ID.
            referenceOpinion = step == 6 && !request.equals(reserved.independent())
                    && !request.equals(reserved.coordinator());
            independent = reserved != null ? referenceOpinion || request.equals(reserved.independent())
                    : step == 4 && tools.isEmpty();
            if (reserved != null && !independent) assertEquals(reserved.coordinator(), request);
            turns.add(step);
            var message = new Message(body.path("instructions").textValue(), input.at("/0/content").textValue());
            if (referenceOpinion || step == 4 && independent) {
                assertEquals((referenceOpinion ? 2 : 1) * (repairSource == null ? 1 : 2), run.pending().number());
                assertTrue(body.path("tools").isEmpty());
                assertTrue(message.input().lines().anyMatch(line -> line.matches("executionSha256=[0-9a-f]{64}")));
            }
            if (!independent) {
                if (step == 4) assertTrue(message.instructions().contains("research_tools.write_file"));
                calls.addAll(workspace(message.input(), step == 4 ? files : null, repairSource != null,
                        run.pending().number()));
            }
            evidence = expectsEvidence(run, request, message.instructions());
            if (evidence) calls.add(readEvidence(files.solution()));
            answer = script.send(request, message, search && (step != 5 || independent), independent, step);
        } else {
            var previous = input.get(input.size() - 1);
            assertEquals("function_call_output", previous.path("type").textValue());
            assertEquals("call_" + (number - 1), previous.path("call_id").textValue());
            var poll = calls.remove().after(previous.path("output").textValue());
            if (poll != null) {
                assertEquals(4, step);
                assertFalse(independent);
                calls.addFirst(poll);
                trialPolls++;
            }
        }
        boolean citation = citationAudit(step, search, body.path("instructions").asText());
        assertEquals(!independent || evidence || citation, tools.isPresent());
        assertEquals((search ? 1 : 0) + (tools.isPresent() ? 1 : 0), body.path("tools").size());
        boolean typeset = evidence && room.notebook.store().readBuildRecord(id,
                room.notebook.store().open(id).versions().size(), 64 * 1024).isPresent();
        tools.ifPresent(namespace -> checkTools(namespace.path("tools"), "parameters", independent, evidence,
                typeset, citation, authorGrant));
        assertEquals(step <= 3 || step == 5 || step == 6 && !referenceOpinion, search);
        if (step == 5) assertEquals(independent, "required".equals(body.path("tool_choice").asText()));
        posts.add(new Post(request, step, independent));
        var response = JSON.createObjectNode().put("id", "resp_" + number).put("status", "completed");
        response.putObject("usage").put("input_tokens", number).put("output_tokens", 2).put("total_tokens", number + 2);
        var output = response.putArray("output");
        if (!calls.isEmpty()) {
            var call = calls.element();
            var function = tools.orElseThrow().path("tools").valueStream()
                    .filter(tool -> call.name().equals(tool.path("name").asText())).findFirst().orElseThrow();
            assertTrue(function.path("strict").asBoolean());
            function.at("/parameters/required").forEach(key -> assertTrue(call.arguments().containsKey(key.asText())));
            output.addObject().put("type", "reasoning").put("id", "rs_" + number)
                    .put("encrypted_content", "opaque_" + number).putArray("summary");
            output.addObject().put("type", "function_call").put("namespace", "research_tools")
                    .put("id", "fc_" + number).put("call_id", "call_" + number).put("name", call.name())
                    .put("status", "completed").put("arguments", JSON.writeValueAsString(call.arguments()));
        } else {
            if (search && (step != 5 || independent || run.pending().number() == 1)) {
                String url = switch (step) {
                    case 2, 3 -> "https://synthetic.invalid/evidence";
                    case 5 -> independent ? source : "https://synthetic.invalid/peer-review";
                    case 6 -> (repairSource == null ? source : repairSource) + "/history";
                    default -> source;
                };
                output.addObject().put("type", "web_search_call").put("status", "completed")
                        .putObject("action").put("type", "search").putArray("sources").addObject()
                        .put("type", "url").put("url", url);
            }
            output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                    .put("phase", "final_answer").putArray("content").addObject().put("type", "output_text").put("text", answer);
        }
        return response;
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            ObjectNode response;
            try {
                var request = UUID.fromString(exchange.getRequestHeaders().getFirst("X-Client-Request-Id"));
                response = next(request, JSON.readTree(exchange.getRequestBody()));
            } catch (Exception | AssertionError error) {
                if (failure == null) failure = new AssertionError("Unexpected research POST " + (posts.size() + 1), error);
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            var event = JSON.createObjectNode().put("type", "response.completed").put("sequence_number", 0);
            event.set("response", response);
            byte[] bytes = ("data: " + event + "\n\n").getBytes(UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    public synchronized void verifyRequests() {
        if (failure != null) throw failure;
    }

    public synchronized void verifyTurns() throws IOException {
        verifyRequests();
        var scratch = new ProofScratch(room.profile, id, Stage.revisionOf(room.notebook, id), owner.toString(), "DIRECT");
        assertEquals(new ProofScratch.Draft(files.challenge(), files.solution(), files.claims()), scratch.load().orElseThrow());
        boolean repair = repairSource != null;
        assertEquals(expectedTurns(repair), turns);
        String searches = StageHistory.read(room.profile, id, 5, owner.toString(), "DIRECT");
        assertTrue(searches.contains("已检索来源\nhttps://synthetic.invalid/peer-review"));
        var proof = new ArrayList<>(java.util.Collections.nCopies((repair ? 13 : 6) + trialPolls, false));
        proof.add(true);
        assertEquals(proof, posts.stream()
                .filter(post -> post.step() == 4).map(Post::independent).toList());
        // Both readers request the verified solution in each review. The coordinator also reads request.txt.
        assertEquals(List.of(true, true, false, false, false, true, true, false, false, false), posts.stream()
                .filter(post -> post.step() == 5).map(Post::independent).toList());
        assertEquals(repair ? List.of(false, false, true, false, false, false, false, true, false, false, true)
                        : List.of(false, false, true, false, false, true), posts.stream()
                .filter(post -> post.step() == 6).map(Post::independent).toList());
        assertEquals((repair ? 45 : 33) + trialPolls, posts.size());
        verifyLedger();
    }

    synchronized void verifyLedger() throws IOException {
        verifyRequests();
        assertTrue(calls.isEmpty());
        assertEquals(posts.size(), posts.stream().map(Post::request).distinct().count());
        var records = BudgetLog.load(room.profile).receipts();
        assertEquals(posts.size(), records.size());
        for (int i = 0; i < posts.size(); i++) {
            var post = posts.get(i);
            var receipt = records.get(i);
            assertEquals(BudgetLog.request(owner, id, post.step(), post.independent(), MODEL, post.request()), receipt.request());
            assertEquals(new ResearchBudget.Usage(ResearchBudget.Outcome.COMPLETED, i + 1, 2), receipt.usage());
            assertEquals("resp_" + (i + 1), BudgetLog.response(room.profile, post.request()).orElseThrow().responseId());
        }
    }

    static List<Integer> expectedTurns(boolean repair) {
        return repair ? List.of(1, 2, 3, 3, 4, 4, 4, 5, 5, 5, 5, 6, 6, 6, 6, 6, 6, 6, 7)
                : List.of(1, 2, 3, 3, 4, 4, 5, 5, 5, 5, 6, 6, 6, 6, 7);
    }

    @Override public void close() {
        server.stop(0);
        if (script != null) script.close();
        room.close();
    }
}
