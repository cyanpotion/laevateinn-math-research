package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.BooleanNode;
import com.xenoamess.cyan_potion.laevateinn.ResponsesJourney.AuthorGrant;
import com.xenoamess.cyan_potion.laevateinn.ResponsesJourney.Call;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofSources;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Request;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic app-server frames for the desktop's Codex draw and automatic-research adapters. */
public final class CodexJourney {
    public record Reply(String text, ProofSources files) {
        public Reply(String text) { this(text, null); }
    }

    @FunctionalInterface public interface Script {
        Reply answer(Request request, int step) throws IOException;
    }

    private record Turn(SyntheticCodexCheck server, Request request, int step, List<Call> calls) { }
    private final List<Turn> turns = new ArrayList<>();
    private final ResearchSession room;
    private final UUID owner;
    private final ChatGptAccounts accounts;
    private final String source;
    private final String repairSource;
    private final AuthorGrant authorGrant;
    private String solution;

    public static ResearchSession open(Path home, Path profile) throws IOException {
        return new ResearchSession(home, profile, false, SyntheticAdvisor.open(home, profile, 0));
    }

    public CodexJourney(ResearchSession room, String source, String repairSource) throws Exception {
        this(room, source, repairSource, AuthorGrant.WITH_ATTACHMENTS);
    }

    CodexJourney(ResearchSession room, String source, String repairSource, AuthorGrant authorGrant) throws Exception {
        this.authorGrant = authorGrant;
        this.room = room;
        this.source = source;
        this.repairSource = repairSource;
        room.accounts.refresh.close();
        owner = room.advisor.addAccount("合成研究账号");
        room.advisor.login(owner);
        assertTrue(room.advisor.followPriority());
        room.advisor.seedModels(room.advisor.profiles().getFirst(), List.of(new Model("chosen", "Test", List.of("high"))));
        room.advisor.select("chosen", "high");
        accounts = SyntheticAccounts.restore(room.profile, ignored -> SyntheticAccounts.Refresh.OK);
        accounts.select(owner);
    }

    static String page(String url) {
        return """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"w"}}}
                {"method":"rawResponseItem/completed","params":{"threadId":"T","turnId":"A","item":{"type":"web_search_call","id":"w","status":"completed","action":{"type":"open_page","url":"%1$s"}}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"w","action":{"type":"openPage","url":"%1$s"}}}}
                """.formatted(url);
    }

    private List<Call> calls(Request request, int step, ProofSources files, int attempt, boolean evidence) {
        boolean blind = request.independent()
                && ResponsesJourney.citationAudit(step, request.search(), request.message().instructions());
        assertEquals(!request.independent() || evidence || blind, request.tools() != null);
        if (request.tools() != null) {
            assertEquals(request.independent(), request.tools().readOnlyReview());
            assertEquals(blind, request.tools().citationReview());
        }
        if (request.independent()) {
            assertNull(files);
            return evidence ? List.of(ResponsesJourney.readEvidence(solution)) : List.of();
        }
        assertEquals(step == 4, files != null);
        if (files != null) {
            assertTrue(request.message().instructions().contains("research_tools.write_file"));
            solution = files.solution();
        }
        var calls = ResponsesJourney.workspace(request.message().input(), files, repairSource != null, attempt);
        if (evidence) calls.add(ResponsesJourney.readEvidence(solution));
        return calls;
    }

    private ResearchAgent bind(SyntheticCodexCheck server, UUID id, boolean search, int step, String answer,
                               List<Call> calls)
            throws IOException {
        String url = switch (step) {
            case 2, 3 -> "https://synthetic.invalid/evidence";
            case 6 -> (repairSource == null ? source : repairSource) + "/history";
            default -> source;
        };
        String counts = """
                {"inputTokens":40,"outputTokens":12,"cachedInputTokens":0,"reasoningOutputTokens":1,"totalTokens":52}""";
        String completion = """
                {"method":"thread/tokenUsage/updated","params":{"threadId":"T","turnId":"A","tokenUsage":{"total":%1$s,"last":%1$s}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":%2$s}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                """.formatted(counts, JSON.writeValueAsString(answer));
        var events = new StringBuilder(search ? page(url) : "");
        for (int i = 0; i < calls.size(); i++) {
            var call = calls.get(i);
            events.append(toolEvent(i, call));
            if (call.name().equals("apply_patch_and_check")) {
                int trial = i;
                server.beforeTurn = () -> server.pipe.afterTool(result -> {
                    int index = result.required("id").asInt();
                    if (index < trial) return "";
                    var poll = calls.get(index).after(result.at("/result/contentItems/0/text").textValue());
                    if (poll != null) calls.add(index + 1, poll);
                    return index + 1 < calls.size() ? toolEvent(index + 1, calls.get(index + 1)) : completion;
                });
                break;
            }
        }
        server.events = calls.stream().anyMatch(c -> c.name().equals("apply_patch_and_check"))
                ? events.toString() : events + completion;
        return server.bindRequest(accounts, owner, room.profile.resolve("unused"), room.profile.resolve("codex-runs"),
                id, room.notebook.rules(), "chosen", "high", search, ignored -> {});
    }

    static String toolEvent(int index, Call call) throws IOException {
        var params = Map.of("threadId", "T", "turnId", "A", "namespace", "research_tools",
                "callId", "call_" + index, "tool", call.name(), "arguments", call.arguments());
        return JSON.writeValueAsString(Map.of("method", "item/tool/call", "id", index, "params", params)) + "\n";
    }

    private String checkWire(SyntheticCodexCheck server, String input, boolean search, boolean independent,
                             List<Call> calls, boolean citation)
            throws IOException {
        assertFalse(server.pipe.isAlive());
        var thread = server.pipe.sent(0);
        assertEquals("thread/start", thread.path("method").textValue());
        assertEquals(BooleanNode.FALSE, thread.at("/params/ephemeral"));
        assertEquals(search, thread.at("/params/experimentalRawEvents").asBoolean());
        var turn = server.pipe.sent(1);
        assertEquals("turn/start", turn.path("method").textValue());
        assertEquals(input, turn.at("/params/input/0/text").textValue());
        var tools = thread.at("/params/dynamicTools");
        if (calls.isEmpty() && !(independent && citation)) assertTrue(tools.isMissingNode());
        else {
            assertEquals(1, tools.size());
            assertEquals("namespace", tools.at("/0/type").asText());
            assertEquals("research_tools", tools.at("/0/name").asText());
            boolean evidence = calls.stream().anyMatch(call -> call.name().equals("read_evidence"));
            ResponsesJourney.checkTools(tools.at("/0/tools"), "inputSchema", independent, evidence, true, citation,
                    authorGrant);
        }
        for (int i = 0; i < calls.size(); i++) {
            var result = server.pipe.sent(2 + i);
            assertEquals(i, result.path("id").asInt(-1));
            assertTrue(result.at("/result/success").asBoolean());
            var poll = calls.get(i).after(result.at("/result/contentItems/0/text").textValue());
            if (poll != null) assertEquals(poll, calls.get(i + 1));
        }
        assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(2 + calls.size()));
        return thread.at("/params/baseInstructions").textValue();
    }

    public String drawAndStart(String title, String question) throws Exception {
        assertTrue(room.execution.codex(StudioExecution.Feature.DRAW));
        var answer = JSON.createObjectNode().put("cutoff", "2026-01-01");
        answer.putArray("candidates").addObject().put("title", title).put("question", question)
                .put("field", "图论").put("source", source).put("evidence", "第 1 页只给出树的定义。")
                .put("overlap", "clear").put("confidence", "中").put("decision", "未入选")
                .put("reason", "需复核").put("condition", "核查更强结果")
                .putArray("points").add(4).add(4).add(4).add(4).add(4).add(4).add(4).add(4);
        var server = new SyntheticCodexCheck();
        var output = new StudioDraw.Output();
        var models = room.models.snapshot(room, "", 0);
        var search = new StudioCodexDraw(room.advisor, room.network, () -> models.valid(room), output,
                () -> bind(server, UUID.randomUUID(), true, 0, answer.toString(), List.of()));
        var draw = new TopicDraw(room.notebook.topics(), owner, room.collection, 1, "图论中的计数", Map.of(),
                room.notebook.topicShelf(), () -> models.valid(room), search, 1);
        room.execute("press", JSON.createObjectNode().put("id", "pool"));
        room.execute("press", JSON.createObjectNode().put("id", "deck_draw"));
        assertNull(server.pipe);
        room.startDraw(1, output, progress -> draw.run(draw.preview(), progress));
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (room.drawing() && System.nanoTime() < end) {
            Thread.sleep(15);
            room.tick();
        }
        assertTrue(room.state().path("revealing").asBoolean(), () -> room.message);
        assertTrue(checkWire(server, draw.preview(), true, false, List.of(), false).contains("逐一实际打开"));
        for (String id : List.of("reveal_skip", "draw_pool_back", "deck_row_0", "card_detail", "card_close", "start")) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
        }
        assertEquals(question, room.question);
        return room.paper.id();
    }

    public ResearchPilot.Channel channel(String id, int target, int firstStep, Script script) throws IOException {
        var provider = provider(id, script);
        StudioGoal.save(room.profile, id, Integer.toString(target));
        var channel = new StudioChannel(room, id, room.profile, target, firstStep, new ResearchRoutes(List.of(provider)));
        assertEquals(StudioExecution.Mode.CODEX, channel.mode());
        return channel;
    }

    CodexResearchProvider provider(String id, Script script) {
        return new CodexResearchProvider(request -> {
            var server = new SyntheticCodexCheck();
            var run = room.notebook.run(id).orElseThrow();
            int step = run.step();
            if (step == 6 && !request.search()) {
                assertTrue(request.independent());
                assertEquals(repairSource == null ? 2 : 4, run.pending().number());
                assertNotEquals(run.pending().calls().coordinator(), request.id());
                assertNotEquals(run.pending().calls().independent(), request.id());
                assertTrue(request.message().input().lines()
                        .anyMatch(line -> line.matches("executionSha256=[0-9a-f]{64}")));
            }
            var answer = script.answer(request, step);
            boolean evidence = ResponsesJourney.expectsEvidence(run, request.id(), request.message().instructions());
            var calls = calls(request, step, answer.files(), run.pending().number(), evidence);
            turns.add(new Turn(server, request, step, calls));
            return bind(server, request.id(), request.search(), step, answer.text(), calls);
        }, room.network, true);
    }

    public void verifyTurns(String id, ProofSources files) throws IOException {
        boolean repair = repairSource != null;
        var scratch = new ProofScratch(room.profile, id, Stage.revisionOf(room.notebook, id), owner.toString(), "CODEX");
        assertEquals(new ProofScratch.Draft(files.challenge(), files.solution()), scratch.load().orElseThrow());
        assertEquals(ResponsesJourney.expectedTurns(repair), turns.stream().map(Turn::step).toList());
        assertEquals(repair ? List.of(false, false, true) : List.of(false, true), turns.stream().filter(turn -> turn.step() == 4)
                .map(turn -> turn.request().independent()).toList());
        var audit = turns.stream().filter(turn -> turn.step() == 6).map(Turn::request).toList();
        assertEquals(repair ? List.of(false, true, false, false, true, false, true) : List.of(false, true, false, true),
                audit.stream().map(Request::independent).toList());
        assertEquals(repair ? List.of(true, true, true, true, true, true, false) : List.of(true, true, true, false),
                audit.stream().map(Request::search).toList());
        verifyLedger(id);
    }

    void verifyLedger(String id) throws IOException {
        var receipts = BudgetLog.load(room.profile).receipts();
        assertEquals(turns.size(), turns.stream().map(turn -> turn.request().id()).distinct().count());
        assertEquals(turns.size(), receipts.size());
        for (var turn : turns) {
            var request = turn.request();
            assertEquals("chosen", request.model());
            assertEquals("high", request.effort());
            assertEquals(request.message().instructions(),
                    checkWire(turn.server(), request.message().input(), request.search(), request.independent(), turn.calls(),
                            ResponsesJourney.citationAudit(turn.step(), request.search(), request.message().instructions())));
            var expected = BudgetLog.request(owner, id, turn.step(), request.independent(), request.model(), request.id());
            var receipt = receipts.stream().filter(r -> r.request().equals(expected)).findFirst().orElseThrow();
            assertEquals(new ResearchBudget.Usage(ResearchBudget.Outcome.COMPLETED, 40, 12), receipt.usage());
        }
    }
}
