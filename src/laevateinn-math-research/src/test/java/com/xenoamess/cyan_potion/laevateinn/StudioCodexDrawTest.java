package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.ConnectionFailure;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.FailureKind;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Reason;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Stage;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent.FailureDiagnostic;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw.DrawProblem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** A single reserved topic search, with in-memory Codex stdio and no native executable. */
@Timeout(30)
class StudioCodexDrawTest {
    private static final String PAGE = "https://example.org/cube";
    private static final String OPEN = """
            {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"w"}}}
            {"method":"rawResponseItem/completed","params":{"threadId":"T","turnId":"A","item":{"type":"web_search_call","id":"w","status":"completed","action":{"type":"open_page","url":"%1$s"}}}}
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"w","action":{"type":"openPage","url":"%1$s"}}}}
            """;
    private static final String ANSWER = """
            {"cutoff":"2026-01-01","candidates":[{"title":"Independent sets in the cube",
            "question":"How many independent sets does the cube graph have?","field":"图论","source":"%s",
            "overlap":"clear","evidence":"第 2 页给出立方图的定义。","confidence":"中","decision":"未入选",
            "reason":"需复核","condition":"核对推广","points":[4,4,4,4,4,4,4,4]}]}
            """.formatted(PAGE).strip();

    @TempDir Path home;
    private final SyntheticCodexCheck server = new SyntheticCodexCheck();
    private final StudioDraw.Output output = new StudioDraw.Output();
    private ResearchSession room;
    private Path rules;
    private UUID owner;
    private boolean approved = true;
    private int launches;

    @BeforeEach void open() throws Exception {
        rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.createDirectory(rules.resolve("analysis"));
        var scorer = "analysis/review_topics.py";
        Files.copy(Path.of("math_research_public", scorer), rules.resolve(scorer));
        Files.writeString(rules.resolve("draw.md"), "Compare one synthetic cube graph.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"0":["draw.md","analysis/review_topics.py"]}}
                """);
        Path profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        owner = advisor.addAccount("合成单抽");
        advisor.login(owner);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("chosen", "Test", List.of("high"))));
        advisor.select("chosen", "high");
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private TopicDraw single(String evidence) throws Exception {
        return draw(1, evidence, output);
    }

    private TopicDraw draw(int target, String evidence, ResponseActivity preview) throws Exception {
        return draw(target, evidence, preview, ANSWER);
    }

    private TopicDraw draw(int target, String evidence, ResponseActivity preview, String answer) throws Exception {
        var accounts = SyntheticAccounts.restore(room.profile, id -> SyntheticAccounts.Refresh.OK);
        accounts.select(owner);
        String text = new ObjectMapper().writeValueAsString(answer);
        server.events = evidence + """
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"m","delta":%1$s}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":%1$s}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                """.formatted(text);
        var search = new StudioCodexDraw(room.advisor, room.network, () -> approved, preview, () -> {
            assertEquals(1, ++launches);
            return server.bindRequest(accounts, owner, home.resolve("unused"), home.resolve("state"), UUID.randomUUID(),
                    room.notebook.rules(), "chosen", "high", true, ignored -> {});
        });
        return new TopicDraw(room.notebook.topics(), owner, room.collection, target, "图论", Map.of(),
                room.notebook.topicShelf(), () -> approved, search, 2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void publicProgressNeverConsumesTheFinalDraftAndPartialDeltasAreCompletedOnce(boolean prefix) throws Exception {
        var events = new ArrayList<String>();
        var draft = new ArrayList<String>();
        var preview = new ResponseActivity() {
            @Override public void accept(String text) { draft.add(text); }
            @Override public void activity(Phase phase) { }
            @Override public void drawCommentary(String text) { events.add("note " + text); }
            @Override public void searchQuery(String query) { events.add("search " + query); }
            @Override public void openedPage(String url) { events.add("open " + url); }
        };
        var draw = draw(1, "", preview);
        var json = new ObjectMapper();
        String first = ANSWER.substring(0, 15);
        var stream = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"n","phase":"commentary"}}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"n","delta":"Compare "}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"n","phase":"commentary","text":"Compare cube graphs."}}}
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"s","action":{"type":"search","query":"cube graphs"}}}}
                {"method":"rawResponseItem/completed","params":{"threadId":"T","turnId":"A","item":{"type":"web_search_call","id":"s","status":"completed","action":{"type":"search","query":"raw arguments","sources":[{"url":"https://example.org/raw"}]}}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"s","action":{"type":"search","queries":["cube graphs","cube coloring","a@example.org"]}}}}
                """;
        String answer = """
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":%s}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                """.formatted(json.writeValueAsString(ANSWER));
        String partial = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer"}}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"m","delta":%s}}
                """.formatted(json.writeValueAsString(first));
        server.events = stream + OPEN.formatted(PAGE) + (prefix ? partial : "") + answer;
        var result = draw.run(draw.preview(), ignored -> {});
        assertEquals(1, result.batch().registered(), result.message());
        assertEquals(List.of("note Compare cube graphs.", "search cube graphs", "search cube coloring",
                "open " + PAGE), events);
        assertEquals(prefix ? List.of(first, ANSWER.substring(first.length())) : List.of(ANSWER), draft);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unphasedAnswerKeepsTheConfirmedPrefixAndAddsTheMissingSuffixOnce(boolean started) throws Exception {
        var draft = new ArrayList<String>();
        var draw = draw(1, "", new ResponseActivity() {
            @Override public void activity(Phase phase) { }
            @Override public void accept(String text) { draft.add(text); }
        });
        String start = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m"}}}
                """;
        String first = ANSWER.substring(0, 15);
        var json = new ObjectMapper();
        server.events = OPEN.formatted(PAGE) + (started ? start : "") + """
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"m","delta":%s}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","text":%s}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                """.formatted(json.writeValueAsString(first), json.writeValueAsString(ANSWER));
        var result = draw.run(draw.preview(), ignored -> {});
        assertEquals(1, result.batch().registered(), result.message());
        assertEquals(List.of(first, ANSWER.substring(first.length())), draft);
    }

    @Test void latePhasesKeepPublicNotesAndPartialAnswersOutOfTheCandidateJson() throws Exception {
        var notes = new ArrayList<String>();
        var draft = new ArrayList<String>();
        var preview = new ResponseActivity() {
            @Override public void accept(String text) { draft.add(text); }
            @Override public void activity(Phase phase) { }
            @Override public void drawCommentary(String text) { notes.add(text); }
        };
        var paragraph = "继续核对图的边界条件。".repeat(1024) + "仍需查阅原文。";
        var plan = draw(1, """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"n","text":""}}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"n","delta":"请联系 x@"}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"n","delta":"example.org"}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"n","phase":"commentary","text":"请联系 x@example.org"}}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"p","delta":"继续核对"}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"p","phase":"partial_answer","text":"%s"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"bad","phase":"partial_answer","text":"invalid","status":"incomplete"}}}
                """.formatted(paragraph) + OPEN.formatted(PAGE), preview);
        var result = plan.run(plan.preview(), ignored -> {});
        assertEquals(1, result.batch().registered(), result::message);
        assertEquals(List.of("请联系 （内容已隐藏）", paragraph), notes);
        assertEquals(List.of(ANSWER), draft);
    }

    @Test void privateOrForeignMessagesAndUnpairedPageEventsDoNotReachTheDraw() throws Exception {
        var events = new ArrayList<String>();
        var preview = new ResponseActivity() {
            @Override public void activity(Phase phase) { }
            @Override public void accept(String text) { events.add(text); }
            @Override public void drawCommentary(String text) { events.add(text); }
            @Override public void searchQuery(String query) { events.add(query); }
            @Override public void openedPage(String url) { events.add(url); }
        };
        var draw = draw(1, """
                {"method":"item/completed","params":{"threadId":"T","turnId":"B","item":{"type":"agentMessage","phase":"commentary","text":"other turn"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"reasoning","summary":["hidden"],"text":"never shown"}}}
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"c","phase":"commentary"}}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"c","delta":"mail me at "}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"c","delta":"example.test"}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"c","phase":"commentary","text":"mail me at x@example.test"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"d","phase":"commentary","text":"查  χ(G)\\nhttps://example.org/cube?q=hidden。"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"e","phase":"commentary","text":"查  χ(G)\\nhttps://example.org/cube?q=hidden。"}}}
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"missing"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"missing","action":{"type":"openPage","url":"https://example.org/missing"}}}}
                """ + OPEN.formatted("https://example.org/hidden?token=private"), preview);
        var result = draw.run(draw.preview(), ignored -> {});
        assertEquals(0, result.batch().registered());
        String note = "查  χ(G)\nhttps://example.org/cube。";
        assertEquals(List.of("mail me at （内容已隐藏）", note, note, ANSWER), events);
    }

    @Test void publicSummarySectionsAreShownOnceAndKeptOutOfTheAnswer() throws Exception {
        var events = new ArrayList<String>();
        var preview = new ResponseActivity() {
            @Override public void activity(Phase phase) { }
            @Override public void accept(String text) { events.add(text); }
            @Override public void drawSummary(String text) { events.add("summary " + text); }
        };
        var draw = draw(1, """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"reasoning","id":"r","summary":[],"content":["private"]}}}
                {"method":"item/reasoning/summaryPartAdded","params":{"threadId":"T","turnId":"A","itemId":"r","summaryIndex":0}}
                {"method":"item/reasoning/summaryTextDelta","params":{"threadId":"T","turnId":"A","itemId":"r","summaryIndex":0,"delta":"第一"}}
                {"method":"item/reasoning/summaryTextDelta","params":{"threadId":"X","turnId":"A","itemId":"r","summaryIndex":0,"delta":"foreign"}}
                {"method":"item/reasoning/summaryTextDelta","params":{"threadId":"T","turnId":"B","itemId":"r","summaryIndex":0,"delta":"foreign"}}
                {"method":"item/reasoning/summaryTextDelta","params":{"threadId":"T","turnId":"A","itemId":"r","summaryIndex":-1,"delta":"invalid"}}
                {"method":"item/reasoning/textDelta","params":{"threadId":"T","turnId":"A","itemId":"r","summaryIndex":0,"delta":"private"}}
                {"method":"item/reasoning/summaryTextDelta","params":{"threadId":"T","turnId":"A","itemId":"r","summaryIndex":0,"delta":"段"}}
                {"method":"item/reasoning/summaryPartAdded","params":{"threadId":"T","turnId":"A","itemId":"r","summaryIndex":1}}
                {"method":"item/reasoning/summaryTextDelta","params":{"threadId":"T","turnId":"A","itemId":"r","summaryIndex":1,"delta":"第二"}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"reasoning","id":"r","summary":["第一段","第二段"],"content":["private"]}}}
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"reasoning","id":"s","summary":[],"content":["private"]}}}
                {"method":"item/reasoning/summaryTextDelta","params":{"threadId":"T","turnId":"A","itemId":"s","summaryIndex":0,"delta":"第三段"}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"reasoning","id":"s","summary":[],"content":["private"]}}}
                """ + OPEN.formatted(PAGE), preview);
        draw.run(draw.preview(), ignored -> {});
        assertEquals(List.of("summary 第一段", "summary 第二段", "summary 第三段", ANSWER), events);
    }

    @Test void repeatedNativeSnapshotsReportOneTurnEvenWhenTheCandidateCannotBeVerified() throws Exception {
        var trace = new StudioDrawRequest(room.profile, output, true, 1);
        String counts = """
                {"inputTokens":91,"cachedInputTokens":22,"outputTokens":9,"reasoningOutputTokens":3,"totalTokens":100}""";
        String meter = """
                {"method":"thread/tokenUsage/updated","params":{"threadId":"T","turnId":"A","tokenUsage":{"total":%1$s,"last":%1$s}}}
                """.formatted(counts);
        var draw = draw(1, meter + meter, trace);
        var received = new ArrayList<ResponseActivity.DrawUsage>();
        trace.bind(draw.requestId(), received::add);
        var result = draw.run(draw.preview(), ignored -> {});
        assertEquals(0, result.batch().registered());
        assertEquals(1, launches);
        assertEquals(List.of(new ResponseActivity.DrawUsage(91, 9)), received);
        trace.drawUsage(new ResponseActivity.DrawUsage(500, 100));
        trace.finish();
        trace.drawUsage(new ResponseActivity.DrawUsage(500, 100));
        assertEquals(1, received.size());
    }

    @Test void nativeSupplementHasItsOwnThreadVisitsAndUsage() throws Exception {
        var accounts = SyntheticAccounts.restore(room.profile, id -> SyntheticAccounts.Refresh.OK);
        accounts.select(owner);
        var json = new ObjectMapper();
        var first = (ObjectNode) json.readTree(ANSWER);
        var second = (ObjectNode) json.readTree(ANSWER);
        String otherPage = "https://example.org/paths";
        var other = (ObjectNode) second.path("candidates").get(0);
        other.put("title", "Paths").put("question", "How many edges are in a path?")
                .put("source", otherPage).put("evidence", "第 3 页给出路径的定义。");
        // Both rows claim clearance, but the first request opened only the cube page.
        first.withArray("candidates").add(other.deepCopy());
        var requests = new ArrayList<UUID>();
        var meter = new ArrayList<ResponseActivity.DrawUsage>();
        var search = new StudioDrawSearch(10, TopicDraw.RETRY_FAILED_TOPICS, () -> approved, () -> false,
                count -> new StudioDrawRequest(room.profile, output, true, count), meter::add,
                (trace, request, digest) -> {
                    var id = trace.clientRequestId();
                    requests.add(id);
                    boolean batch = requests.size() == 1;
                    var nativeTurn = new SyntheticCodexCheck();
                    nativeTurn.events = OPEN.formatted(batch ? PAGE : otherPage) + """
                            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":%s}}}
                            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                            """.formatted(json.writeValueAsString((batch ? first : second).toString()));
                    var result = new StudioCodexDraw(room.advisor, room.network, () -> approved, trace,
                            () -> nativeTurn.bindRequest(accounts, owner, home.resolve("unused"), home.resolve("state"),
                                    id, room.notebook.rules(), "chosen", "high", true, ignored -> {})).draw(request, digest);
                    assertEquals("thread/start", nativeTurn.pipe.sent(0).path("method").textValue());
                    String input = nativeTurn.pipe.sent(1).at("/params/input/0/text").textValue();
                    assertTrue(input.contains(id.toString()));
                    if (!batch) {
                        assertTrue(input.contains("How many edges are in a path?"));
                        assertFalse(input.contains("Independent sets in the cube"));
                    }
                    return result;
                });
        var draw = new TopicDraw(room.notebook.topics(), owner, room.collection, 10, "图论", Map.of(),
                room.notebook.topicShelf(), search::authorized, search, TopicDraw.RETRY_FAILED_TOPICS, null, search::sources);
        search.bind(draw.requestId());
        var result = draw.run(draw.preview(), output::next);
        search.initial.finish(result.stop());
        assertEquals(2, requests.size(), result::message);
        assertEquals(draw.requestId(), requests.getFirst());
        assertNotEquals(requests.getFirst(), requests.getLast());
        assertEquals(List.of(PAGE), search.initial.searchSources());
        assertEquals(List.of(otherPage), search.sources().opened());
        assertEquals(2, meter.size());
        assertEquals(List.of(PAGE, otherPage), result.batch().cards().stream().map(card -> card.source()).toList());
        assertEquals(List.of(result.batch()), room.notebook.topics().batches());
    }

    @Test void onlyTheFinalAttemptSuppliesOpenedPagesEvenIfTheAnswerNamesAnotherSource() throws Exception {
        var trace = new StudioDrawRequest(room.profile, output, true, 1);
        var draw = draw(1, OPEN.formatted("https://example.org/old") + """
                {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":true,"error":{"message":"private"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"progress","phase":"commentary","text":"Checking the cube."}}}
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"q","query":"cube graph","action":null}}}
                """ + OPEN.formatted("https://example.org/open#page"), trace);
        trace.bind(draw.requestId());
        var result = draw.run(draw.preview(), ignored -> {});
        trace.finish();
        assertEquals(1, result.batch().registered(), result.message());
        assertEquals(List.of("https://example.org/open"), trace.searchSources());
        assertTrue(trace.searchReferences().isEmpty());
        var panel = new StudioDrawWait(1, System.nanoTime());
        assertEquals(ANSWER, output.drainTo(panel));
        assertTrue(panel.detailRevision() >= 4, "Previous search plus the current commentary, query and page");
        assertEquals(ANSWER, output.finishTranscript());
    }

    @Test void sameTurnReconnectCanRestartTheSameItemWithoutDuplicatingItsPrefix() throws Exception {
        String start = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":""}}}
                """;
        var draw = single(start + """
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"m","delta":"{\\"cutoff\\""}}
                {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":true,"error":{"message":"private"}}}
                """ + OPEN.formatted(PAGE) + start);
        var result = draw.run(draw.preview(), ignored -> {});
        assertEquals(1, launches);
        assertEquals(1, result.batch().cards().size(), result.message());
        assertEquals(ANSWER, output.finishTranscript());
    }

    @Test void aLostStreamShowsOnlyTheCategoryAndLeavesAnUnconfirmedReservationOnDisk() throws Exception {
        assertFailedTurn("{\"responseStreamDisconnected\":{\"httpStatusCode\":null}}", "检索回复传输中断");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "\"unknownCode\"", "{\"newError\":{\"httpStatusCode\":503}}"})
    void aFailedTurnWithoutKnownDetailsDoesNotInferAConnectionLossFromTheMessage(String info) throws Exception {
        assertFailedTurn(info, "Codex 报告检索失败，未提供可识别的原因");
    }

    private void assertFailedTurn(String info, String reason) throws Exception {
        var draw = single("");
        var json = new ObjectMapper();
        var frame = json.createObjectNode().put("method", "turn/completed");
        var turn = frame.putObject("params").put("threadId", "T")
                .putObject("turn").put("id", "A").put("status", "failed");
        var error = turn.putObject("error").put("message",
                "responseStreamDisconnected private " + owner + " https://private.invalid/?token=test");
        if (!info.isEmpty()) error.set("codexErrorInfo", json.readTree(info));
        server.events = frame + "\n";
        var result = draw.run(draw.preview(), output::next);
        assertEquals("本次没有完整审核记录。" + reason + "。本轮未确认，已停止。请先核对请求是否送达。", result.message());
        assertTrue(output.finishTranscript().isEmpty());
        assertEquals(0, result.batch().registered());
        assertEquals(1, result.batch().deficit());
        assertEquals("turn/start", server.pipe.sent(1).path("method").asText());
        assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(2));

        var reopened = new Notebook(home, room.profile, room.collection);
        assertTrue(reopened.topics().batches().isEmpty());
        assertTrue(reopened.topics().cards().isEmpty());
        var pending = new TopicDraw(reopened.topics(), owner, room.collection, 1, "图论", Map.of(),
                reopened.topicShelf(), () -> approved, request -> fail("Reopening cannot send a request"), 1);
        assertTrue(pending.preview().contains("可能已送达"));
        assertTrue(pending.preview().contains("仅发起 1 次检索"));
        assertNotEquals(draw.requestId(), pending.requestId());
        assertTrue(pending.preview().contains("请求编号 " + pending.requestId()));
        assertFalse(pending.preview().contains("private"));
        assertEquals(1, launches);
    }

    @Test void timeLimitsAndLocalRpcFailuresRemainDistinctFromServiceFailures() {
        assertEquals(DrawProblem.TIMEOUT, StudioCodexDraw.problem(FailureDiagnostic.Local.DEADLINE));
        assertEquals(DrawProblem.CODEX_RPC_TIMEOUT, StudioCodexDraw.problem(
                new FailureDiagnostic.Exchange(Stage.REPLY, Reason.DEADLINE)));
        assertEquals(DrawProblem.CODEX_RPC, StudioCodexDraw.problem(
                new FailureDiagnostic.Exchange(Stage.COMPLETION, Reason.DISCONNECTED)));
        assertEquals(DrawProblem.CODEX_REJECTED, StudioCodexDraw.problem(
                new FailureDiagnostic.Exchange(Stage.REPLY, Reason.REJECTED)));
        assertEquals(DrawProblem.INVALID_STREAM, StudioCodexDraw.problem(
                new FailureDiagnostic.Exchange(Stage.COMPLETION, Reason.MALFORMED)));
        assertEquals(DrawProblem.CONNECTION, StudioCodexDraw.problem(
                new FailureDiagnostic.Turn(FailureKind.FAILED, ConnectionFailure.STREAM_CONNECTION, 0)));
        assertEquals(DrawProblem.CODEX_SERVICE, StudioCodexDraw.problem(
                new FailureDiagnostic.Turn(FailureKind.TEMPORARY, ConnectionFailure.NONE, 503)));
        assertEquals(DrawProblem.CODEX_RESTRICTED, StudioCodexDraw.problem(
                new FailureDiagnostic.Turn(FailureKind.RATE_LIMIT, ConnectionFailure.NONE, 0)));
        assertEquals(DrawProblem.CONTEXT_WINDOW_EXCEEDED, StudioCodexDraw.problem(
                new FailureDiagnostic.Turn(FailureKind.CONTEXT_WINDOW_EXCEEDED, ConnectionFailure.NONE, 0)));
        assertEquals(DrawProblem.CODEX_SESSION_BUDGET, StudioCodexDraw.problem(
                new FailureDiagnostic.Turn(FailureKind.SESSION_BUDGET, ConnectionFailure.NONE, 0)));
        assertEquals(DrawProblem.CODEX_SANDBOX_ERROR, StudioCodexDraw.problem(
                new FailureDiagnostic.Turn(FailureKind.SANDBOX_ERROR, ConnectionFailure.NONE, 0)));
        assertEquals(DrawProblem.CODEX_TURN_FAILED, StudioCodexDraw.problem(
                new FailureDiagnostic.Turn(FailureKind.FAILED, ConnectionFailure.NONE, 0)));
        assertEquals(DrawProblem.UNKNOWN, StudioCodexDraw.problem(FailureDiagnostic.Local.OTHER));
    }

    @Test void nativeToolActivityReachesTheWaitingPanelBeforeAnyPublicText() throws Exception {
        var panel = new StudioDrawWait(1, System.nanoTime());
        var stages = new LinkedHashMap<Phase, String>();
        String started = """
                {"method":"turn/started","params":{"threadId":"T","turn":{"id":"A","status":"inProgress"}}}
                """;
        var draw = draw(1, started + OPEN.formatted(PAGE), new ResponseActivity() {
            @Override public void activity(Phase phase) {
                output.activity(phase);
                output.drainTo(panel);
                if (phase != Phase.HEARTBEAT) stages.putIfAbsent(phase, panel.stage());
                if (phase == Phase.SEARCHING || phase == Phase.SEARCHED) {
                    assertEquals("", output.drain());
                    assertTrue(panel.transcriptHeader(System.nanoTime()).contains("已等待"));
                    assertTrue(panel.activityDetail(System.nanoTime()).contains("等待公开正文"));
                }
            }

            @Override public void accept(String text) { output.accept(text); }
        });
        var result = draw.run(draw.preview(), progress -> {
            panel.progress(progress);
            output.next(progress);
        });
        assertEquals(1, result.batch().cards().size(), result.message());
        assertEquals(List.of(Phase.CONNECTING, Phase.CONNECTED, Phase.ACCEPTED, Phase.SEARCHING,
                Phase.SEARCHED, Phase.GENERATING, Phase.COMPLETED), List.copyOf(stages.keySet()));
        assertEquals("请求已启动", stages.get(Phase.ACCEPTED));
        assertEquals("网页检索工具正在工作", stages.get(Phase.SEARCHING));
        assertEquals("网页检索工具已完成一次操作", stages.get(Phase.SEARCHED));
        assertEquals("\n── " + panel.progress + " ──\n" + ANSWER, output.finishTranscript());
    }

    @Test void oneCodexRequestForASingleTargetCanDeliverTwoReviewedCards() throws Exception {
        var json = new ObjectMapper();
        var answer = (ObjectNode) json.readTree(ANSWER);
        var candidates = answer.withArray("candidates");
        var other = ((ObjectNode) candidates.get(0)).deepCopy();
        other.put("title", "Matchings in the cube").put("question", "How many perfect matchings does the cube have?");
        candidates.add(other);
        var draw = draw(1, OPEN.formatted(PAGE), output, answer.toString());
        var result = draw.run(draw.preview(), output::next);
        assertEquals(1, launches);
        assertEquals(1, result.batch().target());
        assertEquals("实际收录 2 张。", result.message());
        assertEquals(draw.requestId().toString(), result.batch().id());
        assertEquals(List.of("Independent sets in the cube", "Matchings in the cube"),
                result.batch().cards().stream().map(card -> card.title()).toList());
        assertTrue(result.batch().issues().isEmpty());
        assertEquals(draw.preview(), server.pipe.sent(1).at("/params/input/0/text").asText());
        assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(2));
        assertEquals(result.batch(), room.notebook.topics().latestReveal().orElseThrow());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 10})
    void oneVerifiedCandidateClosesTheAuthorizedSearchEvenBelowItsTarget(int target) throws Exception {
        var draw = draw(target, OPEN.formatted(PAGE), output);
        assertEquals(0, launches);
        var result = draw.run(draw.preview(), output::next);
        assertEquals(1, launches);
        assertEquals(target, result.batch().target());
        assertEquals("实际收录 1 张。", result.message());
        assertEquals(draw.requestId().toString(), result.batch().id());
        assertEquals(1, result.batch().cards().size(), result.message());
        assertEquals(PAGE, result.batch().cards().getFirst().source());
        var thread = server.pipe.sent(0).path("params");
        assertTrue(thread.path("experimentalRawEvents").asBoolean());
        assertEquals(BooleanNode.FALSE, thread.path("ephemeral"));
        var instructions = thread.path("baseInstructions").asText();
        assertTrue(instructions.contains("逐一实际打开"));
        assertTrue(instructions.contains("Compare one synthetic cube graph."));
        assertTrue(instructions.contains("web_search"));
        assertEquals(draw.preview(), server.pipe.sent(1).at("/params/input/0/text").asText());
        assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(2));
        assertTrue(output.drain().endsWith(ANSWER));
        assertTrue(output.finishTranscript().endsWith(ANSWER));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "http://127.0.0.1/private", "https://example.org/cube?token=private"})
    void textAloneOrAnUntrustedPageCannotAuthorizeReview(String page) throws Exception {
        var draw = single(page.isEmpty() ? "" : OPEN.formatted(page));
        var result = draw.run(draw.preview(), output::next);
        assertEquals(1, launches);
        var panel = new StudioDrawWait(1, System.nanoTime());
        assertTrue(output.drainTo(panel).endsWith(ANSWER));
        assertNotEquals("响应已结束", panel.stage());
        assertTrue(result.message().contains("未收到可核验的网页检索记录"), result.message());
        assertFalse(result.message().contains("private"));
        assertTrue(room.notebook.topics().cards().isEmpty());
        assertEquals(0, result.batch().registered());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void revokeGrantOrChangeRulesDuringStartup(boolean changeRules) throws Exception {
        var draw = single(OPEN.formatted(PAGE));
        server.beforeTurn = () -> {
            if (changeRules) assertDoesNotThrow(() -> Files.writeString(rules.resolve("draw.md"), "Changed."));
            else approved = false;
        };
        var result = draw.run(draw.preview(), output::next);
        assertEquals("thread/start", server.pipe.sent(0).path("method").asText());
        assertThrows(IndexOutOfBoundsException.class, () -> server.pipe.sent(1));
        assertTrue(output.finishTranscript().isEmpty());
        assertEquals(0, result.batch().registered());
    }

    @Test void missingRuntimeAndChangedRouteNeverSilentlyUseDirectSearch() throws Exception {
        assertThrows(StudioConsent.Unavailable.class, () -> StudioDraw.prepare(room, room.profile, 1, "图论", 1));
        // Only the local presence check is needed to open a preview. No endpoint or process is started.
        var bin = Files.createDirectories(home.resolve("runtime/codex").resolve(CodexAppServer.REQUIRED_VERSION)
                .resolve("bin"));
        Files.createFile(bin.resolve(java.io.File.separatorChar == '\\' ? "codex.exe" : "codex"));
        var draw = StudioDraw.prepare(room, room.profile, 1, "图论", 1);
        assertTrue(draw.description().startsWith("仅发起 1 轮检索，不自动补抽"));
        assertTrue(draw.description().contains("原版 Codex"));
        assertTrue(draw.description().contains("chosen · high"));
        assertFalse(draw.preview().contains("原版 Codex"));
        room.execution.save(StudioExecution.Feature.DRAW, StudioExecution.Mode.DIRECT);
        assertTrue(StudioDraw.prepare(room, room.profile, 1, "图论", 1).description().contains("Responses 直连"));
        room.execution.save(StudioExecution.Feature.DRAW, StudioExecution.Mode.CODEX);
        var rejected = draw.run(draw.preview(), ignored -> fail("A changed grant must stop before reservation"));
        assertTrue(rejected.message().contains("授权已变化"), rejected.message());
    }
}
