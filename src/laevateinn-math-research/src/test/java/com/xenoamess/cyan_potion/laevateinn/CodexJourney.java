package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofSources;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Request;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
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
import java.util.function.Consumer;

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

    private record Call(String tool, Map<String, ?> arguments, Consumer<String> check) { }
    private record Turn(SyntheticCodexCheck server, Request request, int step, List<Call> calls) { }
    private final List<Turn> turns = new ArrayList<>();
    private final ResearchSession room;
    private final UUID owner;
    private final ChatGptAccounts accounts;
    private final String source;

    public static ResearchSession open(Path home, Path profile) throws IOException {
        return new ResearchSession(home, profile, false, SyntheticAdvisor.open(home, profile, 0));
    }

    public CodexJourney(ResearchSession room, String source) throws Exception {
        this.room = room;
        this.source = source;
        room.accounts.refresh.close();
        owner = room.advisor.addAccount("合成研究账号");
        room.advisor.login(owner);
        assertTrue(room.advisor.followPriority());
        room.advisor.seedModels(room.advisor.profiles().getFirst(), List.of(new Model("chosen", "Test", List.of("high"))));
        room.advisor.select("chosen", "high");
        accounts = SyntheticAccounts.restore(room.profile, ignored -> SyntheticAccounts.Refresh.OK);
        accounts.select(owner);
    }

    private static String page(String url) {
        return """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"w"}}}
                {"method":"rawResponseItem/completed","params":{"threadId":"T","turnId":"A","item":{"type":"web_search_call","id":"w","status":"completed","action":{"type":"open_page","url":"%1$s"}}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"w","action":{"type":"openPage","url":"%1$s"}}}}
                """.formatted(url);
    }

    private static List<Call> calls(Request request, int step, ProofSources files) {
        assertEquals(!request.independent(), request.tools() != null);
        if (request.independent()) {
            assertNull(files);
            return List.of();
        }
        var calls = new ArrayList<Call>();
        String input = request.message().input();
        int length = Math.min(input.codePointCount(0, input.length()), 64);
        int end = input.offsetByCodePoints(0, length);
        String prefix = input.substring(0, end) + (end == input.length() ? "" : "\n[next offset=" + length + "]");
        calls.add(new Call("read_file", Map.of("path", "request.txt", "length", length),
                output -> assertEquals(prefix, output)));
        if (files != null) {
            assertEquals(4, step);
            assertTrue(request.message().instructions().contains("research_tools.write_file"));
            calls.add(new Call("run_shell", Map.of("command", "lean --version"),
                    output -> assertTrue(output.startsWith("exit=0\nLean (version "
                            + System.getProperty("laevateinn.test.nativeVersion", "4.37.1") + ","))));
            calls.add(new Call("write_file", Map.of("path", "lean/Challenge.lean", "content", files.challenge()),
                    output -> assertEquals("saved", output)));
            calls.add(new Call("write_file", Map.of("path", "lean/Solution.lean", "content", files.solution()),
                    output -> assertEquals("saved", output)));
            calls.add(new Call("run_shell", Map.of("command", "lean lean/Solution.lean"),
                    output -> assertEquals("exit=0", output.strip())));
        }
        return calls;
    }

    private ResearchAgent bind(SyntheticCodexCheck server, UUID id, boolean search, int step, String answer,
                               List<Call> calls)
            throws IOException {
        String url = switch (step) {
            case 2, 3 -> "https://synthetic.invalid/evidence";
            case 6 -> source + "/history";
            default -> source;
        };
        String counts = """
                {"inputTokens":40,"outputTokens":12,"cachedInputTokens":0,"reasoningOutputTokens":1,"totalTokens":52}""";
        var events = new StringBuilder(search ? page(url) : "");
        for (int i = 0; i < calls.size(); i++) {
            var call = calls.get(i);
            var params = Map.of("threadId", "T", "turnId", "A", "namespace", "research_tools",
                    "callId", "call_" + i, "tool", call.tool(), "arguments", call.arguments());
            events.append(JSON.writeValueAsString(Map.of("method", "item/tool/call", "id", i, "params", params)))
                    .append('\n');
        }
        server.events = events + """
                {"method":"thread/tokenUsage/updated","params":{"threadId":"T","turnId":"A","tokenUsage":{"total":%1$s,"last":%1$s}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":%2$s}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                """.formatted(counts, JSON.writeValueAsString(answer));
        return server.bindRequest(accounts, owner, room.profile.resolve("unused"), room.profile.resolve("codex-runs"),
                id, room.notebook.rules(), "chosen", "high", search, ignored -> {});
    }

    private static String checkWire(SyntheticCodexCheck server, String input, boolean search, List<Call> calls)
            throws IOException {
        assertFalse(server.pipe.isAlive());
        var thread = server.pipe.sent(0);
        assertEquals("thread/start", thread.path("method").textValue());
        assertTrue(thread.at("/params/ephemeral").asBoolean());
        assertEquals(search, thread.at("/params/experimentalRawEvents").asBoolean());
        var turn = server.pipe.sent(1);
        assertEquals("turn/start", turn.path("method").textValue());
        assertEquals(input, turn.at("/params/input/0/text").textValue());
        var tools = thread.at("/params/dynamicTools");
        if (calls.isEmpty()) assertTrue(tools.isMissingNode());
        else {
            assertEquals(1, tools.size());
            assertEquals("namespace", tools.at("/0/type").asText());
            assertEquals("research_tools", tools.at("/0/name").asText());
            assertEquals(List.of("apply_patch", "list_files", "read_file", "run_shell", "search_files", "write_file"),
                    tools.at("/0/tools").valueStream().map(function -> function.path("name").asText()).sorted().toList());
        }
        for (int i = 0; i < calls.size(); i++) {
            var result = server.pipe.sent(2 + i);
            assertEquals(i, result.path("id").asInt(-1));
            assertTrue(result.at("/result/success").asBoolean());
            calls.get(i).check().accept(result.at("/result/contentItems/0/text").textValue());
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
        assertNull(server.pipe);
        room.startDraw(1, output, progress -> draw.run(draw.preview(), progress));
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (room.drawing() && System.nanoTime() < end) {
            Thread.sleep(15);
            room.tick();
        }
        assertTrue(room.state().path("revealing").asBoolean(), () -> room.message);
        assertTrue(checkWire(server, draw.preview(), true, List.of()).contains("逐一实际打开"));
        for (String id : List.of("reveal_skip", "card_detail", "card_close", "start")) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
        }
        assertEquals(question, room.question);
        return room.paper.id();
    }

    public ResearchPilot.Channel channel(String id, int target, int firstStep, Script script) throws IOException {
        var provider = new CodexResearchProvider(request -> {
            var server = new SyntheticCodexCheck();
            var run = room.notebook.run(id).orElseThrow();
            int step = run.step();
            if (step == 6 && !request.search()) {
                assertTrue(request.independent());
                assertEquals(2, run.pending().number());
                assertNotEquals(run.pending().calls().coordinator(), request.id());
                assertNotEquals(run.pending().calls().independent(), request.id());
                assertTrue(request.message().input().lines()
                        .anyMatch(line -> line.matches("executionSha256=[0-9a-f]{64}")));
            }
            var answer = script.answer(request, step);
            var calls = calls(request, step, answer.files());
            turns.add(new Turn(server, request, step, calls));
            return bind(server, request.id(), request.search(), step, answer.text(), calls);
        }, room.network, true);
        StudioGoal.save(room.profile, id, Integer.toString(target));
        var channel = new StudioChannel(room, id, room.profile, target, firstStep, new ResearchRoutes(List.of(provider)));
        assertEquals(StudioExecution.Mode.CODEX, channel.mode());
        return channel;
    }

    public void verifyTurns(String id) throws IOException {
        var receipts = BudgetLog.load(room.profile).receipts();
        assertEquals(List.of(1, 2, 3, 3, 4, 4, 4, 5, 5, 5, 5, 6, 6, 6, 6, 7), turns.stream().map(Turn::step).toList());
        assertEquals(List.of(false, false, true), turns.stream().filter(turn -> turn.step() == 4)
                .map(turn -> turn.request().independent()).toList());
        var audit = turns.stream().filter(turn -> turn.step() == 6).map(Turn::request).toList();
        assertEquals(List.of(false, true, false, true), audit.stream().map(Request::independent).toList());
        assertEquals(List.of(true, true, true, false), audit.stream().map(Request::search).toList());
        assertEquals(turns.size(), turns.stream().map(turn -> turn.request().id()).distinct().count());
        assertEquals(turns.size(), receipts.size());
        for (var turn : turns) {
            var request = turn.request();
            assertEquals("chosen", request.model());
            assertEquals("high", request.effort());
            assertEquals(request.message().instructions(),
                    checkWire(turn.server(), request.message().input(), request.search(), turn.calls()));
            var expected = BudgetLog.request(owner, id, turn.step(), request.independent(), request.model(), request.id());
            var receipt = receipts.stream().filter(r -> r.request().equals(expected)).findFirst().orElseThrow();
            assertEquals(new ResearchBudget.Usage(ResearchBudget.Outcome.COMPLETED, 40, 12), receipt.usage());
        }
    }
}
