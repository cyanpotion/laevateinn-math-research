package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static java.nio.charset.StandardCharsets.UTF_8;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class StudioDrawPreparationTest {
    @TempDir Path home;
    private HttpServer catalog;
    private final List<String> requests = new CopyOnWriteArrayList<>();

    private ResearchSession open(Path profile) throws IOException {
        new StudioExecution(profile).save(StudioExecution.Feature.DRAW, StudioExecution.Mode.DIRECT);
        return connect(profile);
    }

    private ResearchSession connect(Path profile) throws IOException {
        catalog = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        catalog.createContext("/", exchange -> {
            try (exchange) {
                requests.add(exchange.getRequestURI().getPath());
                byte[] response = """
                        {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                          "supported_reasoning_levels":["xhigh"]}]}
                        """.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        catalog.start();
        return new ResearchSession(home, profile, false,
                SyntheticAdvisor.open(home, profile, catalog.getAddress().getPort()));
    }

    @AfterEach void stop() {
        if (catalog != null) catalog.stop(0);
    }

    private void drawRules() throws IOException {
        var rules = home.resolve("math_research_public");
        Files.createDirectories(rules.resolve("analysis"));
        String scorer = "analysis/review_topics.py";
        Files.copy(Path.of("math_research_public", scorer), rules.resolve(scorer));
        Files.writeString(rules.resolve("draw.md"), "Check graph questions.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"0":["draw.md","analysis/review_topics.py"]}}
                """);
    }

    private enum Check { MATCH, WRONG_PAGE, STOPPED, SINGLE_REQUEST }

    @ParameterizedTest @EnumSource(Check.class)
    void checksOnlyTheUnverifiedQuestionAndKeepsTheReviewedOne(Check check) throws Exception {
        drawRules();
        var profile = home.resolve("player");
        var ids = new CopyOnWriteArrayList<String>();
        var prompts = new CopyOnWriteArrayList<String>();
        String known = "https://example.org/cube";
        String missing = "https://example.org/cycles";
        try (var room = open(profile)) {
            room.accounts.refresh.close();
            var owner = room.advisor.addAccount("合成账号");
            room.advisor.login(owner);
            room.advisor.selectAccount(owner);
            var approved = room.advisor.profiles().getFirst();
            catalog.createContext("/v1/responses", exchange -> {
                try (exchange) {
                    ids.add(exchange.getRequestHeaders().getFirst("X-Client-Request-Id"));
                    prompts.add(JSON.readTree(exchange.getRequestBody()).at("/input/0/content").asText());
                    boolean first = ids.size() == 1;
                    var answer = JSON.createObjectNode().put("cutoff", "2026-01-01");
                    var candidates = answer.putArray("candidates");
                    var row = JSON.createObjectNode().put("title", "Cube").put("question", "How many cube edges?")
                            .put("field", "图论").put("source", known).put("overlap", "clear")
                            .put("evidence", "第 2 页给出立方图定义。").put("localDecision", true)
                            .put("confidence", "中").put("condition", "核对边界").put("reason", "核对后作");
                    for (int i = 0; i < 8; i++) row.withArray("points").add(4);
                    if (first) candidates.add(row.deepCopy());
                    row.put("title", "Cycles").put("question", "How many even cycles?").put("source", missing);
                    if (first) {
                        row.put("overlap", "search_failed").put("evidence", "未读到原文");
                        var points = row.putArray("points");
                        for (int i = 0; i < 8; i++) points.addNull();
                    } else row.put("evidence", "核对第 4 页的偶圈定义和例子。");
                    candidates.add(row);
                    var event = JSON.createObjectNode().put("type", "response.completed");
                    var response = event.putObject("response").put("status", "completed").put("id", "resp_" + ids.size());
                    response.putObject("usage").put("input_tokens", 5).put("output_tokens", 3).put("total_tokens", 8);
                    var output = response.putArray("output");
                    output.addObject().put("type", "web_search_call").put("status", "completed")
                            .putObject("action").put("type", "search").put("query", "cycles");
                    output.addObject().put("type", "web_search_call").put("status", "completed")
                            .putObject("action").put("type", "open_page").put("url",
                                    first || check == Check.WRONG_PAGE ? known : missing);
                    output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                            .putArray("content").addObject().put("type", "output_text").put("text", answer.toString());
                    var bytes = ("data: " + event + "\n\n").getBytes(UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
            });
            var draw = StudioDraw.prepare(room, profile, 10, "图论",
                    check == Check.SINGLE_REQUEST ? 1 : TopicDraw.RETRY_FAILED_TOPICS);
            var result = draw.run(draw.preview(), progress -> {
                if (check == Check.STOPPED && progress.contains("补查原题"))
                    assertDoesNotThrow(() -> SyntheticAccounts.open(profile).markUsageLimited(owner));
            });
            assertEquals(2, result.batch().registered(), result::message);
            assertEquals("Cube", result.batch().cards().getFirst().title());
            assertEquals(check == Check.MATCH ? 2 : 1, result.batch().cards().size(), result::message);
            assertEquals(check == Check.MATCH ? 0 : 1, result.batch().failedSearchCount());
            assertEquals(check == Check.STOPPED, room.advisor.usageLimited());
            assertEquals(check == Check.STOPPED || check == Check.SINGLE_REQUEST ? 1 : 2, ids.size());
            assertEquals(ids.getFirst(), result.batch().id());
            assertEquals(Integer.toString(ids.size() * 8), room.accounts.chatUsage.card(approved));
            assertEquals(List.of(result.batch()), room.notebook.topics().batches());
            if (ids.size() == 2) {
                assertNotEquals(ids.getFirst(), ids.getLast());
                assertTrue(prompts.getLast().contains(ids.getLast()));
                assertTrue(prompts.getLast().contains("How many even cycles?"));
                assertFalse(prompts.getLast().contains("How many cube edges?"));
            }
            assertThrows(IOException.class, () -> draw.run(draw.preview(), ignored -> fail()));
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{\"input_tokens\":11,\"output_tokens\":7,\"total_tokens\":18}|18",
            "{\"input_tokens\":11}|已报 11",
            "{\"input_tokens\":11,\"output_tokens\":7,\"total_tokens\":19}|未知",
            "{}|未知"
    })
    void onlyTheDirectDrawTerminalReportsUsageAfterReconnect(String usage, String expected) throws Exception {
        drawRules();
        var profile = home.resolve("player");
        try (var room = open(profile)) {
            var owner = room.advisor.addAccount("合成注册");
            room.advisor.login(owner);
            room.advisor.selectAccount(owner);
            var approved = room.advisor.profiles().getFirst();
            var ids = new CopyOnWriteArrayList<String>();
            catalog.createContext("/v1/responses", exchange -> {
                try (exchange) {
                    exchange.getRequestBody().readAllBytes();
                    ids.add(exchange.getRequestHeaders().getFirst("X-Client-Request-Id"));
                    String frame = ids.size() == 1 ? """
                            data: {"type":"response.created","response":{"id":"resp_first","usage":{"input_tokens":999}}}

                            """ : """
                            data: {"type":"response.completed","response":{"id":"resp_next","status":"completed","output":[
                            data: {"type":"web_search_call","status":"completed","action":{"type":"search","query":"cube"}},
                            data: {"type":"message","role":"assistant","status":"completed","phase":"final_answer","content":[{"type":"output_text","text":"{}"}]}],"usage":%s}}

                            """.formatted(usage);
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    byte[] bytes = frame.getBytes(UTF_8);
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
            });
            var draw = StudioDraw.prepare(room, profile, 1, "图论", 1);
            assertEquals("", room.accounts.chatUsage.card(approved));
            var result = draw.run(draw.preview(), ignored -> {});
            assertEquals(2, ids.size(), result::message);
            assertEquals(ids.getFirst(), ids.getLast());
            assertTrue(room.advisor.profiles().getFirst().windows().isEmpty());
            assertEquals(expected, room.accounts.chatUsage.card(approved), result::message);
            assertTrue(room.accounts.chatUsage.detail(approved).contains("已收到抽卡回复 1 次"));
        }
    }

    @Test void directFailureAfterOneReconnectReportsTheActualAttemptAndDiscardsTheOldPreview() throws Exception {
        drawRules();
        var profile = home.resolve("player");
        try (var room = open(profile)) {
            var owner = room.advisor.addAccount("合成注册");
            room.advisor.login(owner);
            room.advisor.selectAccount(owner);
            var ids = new CopyOnWriteArrayList<String>();
            catalog.createContext("/v1/responses", exchange -> {
                try (exchange) {
                    exchange.getRequestBody().readAllBytes();
                    ids.add(exchange.getRequestHeaders().getFirst("X-Client-Request-Id"));
                    // The first stream ends mid-response. The second has a terminal protocol error.
                    String frame = ids.size() == 1 ? """
                            data: {"type":"response.created","sequence_number":0,"response":{"id":"resp_first"}}

                            data: {"type":"response.output_text.delta","sequence_number":1,"delta":"temporary text"}

                            """ : "data: invalid\n\n";
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    byte[] bytes = frame.getBytes(UTF_8);
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
            });
            var output = new StudioDraw.Output();
            var draw = StudioDraw.prepare(room, profile, 1, "图论", 1, output);
            assertTrue(ids.isEmpty());
            assertTrue(draw.description().contains("公开草稿和网页线索"));
            var result = draw.run(draw.preview(), output::next);
            assertEquals(2, ids.size(), result::message);
            assertNotNull(ids.getFirst());
            assertEquals(ids.getFirst(), ids.getLast());
            assertTrue(result.message().contains("已尝试自动接续 1 次，未补抽"), result::message);
            assertFalse(result.message().contains("未自动重发"));
            assertEquals("", room.accounts.chatUsage.card(room.advisor.profiles().getFirst()));
            assertEquals("", output.finishTranscript());
            assertTrue(room.notebook.topics().batches().isEmpty());
        }
    }

    @Test void aLegacyDirectDrawCannotBypassMissingCodex() throws Exception {
        var profile = home.resolve("player");
        new StudioExecution(profile).save(StudioExecution.Feature.DRAW, StudioExecution.Mode.DIRECT);
        Files.move(profile.resolve("execution/debug-modes.tsv"), profile.resolve("execution/modes.tsv"));
        try (var room = connect(profile)) {
            var owner = room.advisor.addAccount("合成注册");
            room.advisor.login(owner);
            room.advisor.selectAccount(owner);
            var denied = assertThrows(IOException.class, () -> StudioDraw.prepare(room, profile, 10, "图论", 1));
            assertTrue(denied.getMessage().contains("检查 Codex"), denied::getMessage);
            assertFalse(denied.getMessage().contains("直连"));
            assertEquals(List.of("/v1/models"), requests);
        }
    }

    @Test void registrationAloneCannotOpenAPreview() throws Exception {
        var profile = home.resolve("player");
        try (var room = open(profile)) {
            var before = room.notebook.topics().inventory();
            room.advisor.addAccount("合成注册");
            var denied = assertThrows(IOException.class, () -> StudioDraw.prepare(room, profile, 10, "概率论", 1));
            assertTrue(denied.getMessage().contains("授权"));
            assertEquals(before, room.notebook.topics().inventory());
            assertTrue(requests.isEmpty());
        }
    }

    @Test void aPauseInAnotherWindowBlocksANewPreview() throws Exception {
        var profile = home.resolve("player");
        try (var room = open(profile)) {
            var owner = room.advisor.addAccount("合成注册");
            room.advisor.login(owner);
            room.advisor.selectAccount(owner);
            SyntheticAccounts.open(profile).markUsageLimited(owner);
            assertThrows(IOException.class, () -> StudioDraw.prepare(room, profile, 10, "图论", 1));
            assertTrue(room.advisor.usageLimited());
            assertEquals(List.of("/v1/models"), requests);
        }
    }

    @Test void aRunningPaperKeepsItsLoginButCannotLendItToANewDraw() throws Exception {
        var profile = home.resolve("player");
        try (var room = open(profile)) {
            room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
            var owner = room.advisor.addAccount("原账号");
            var other = room.advisor.addAccount("新首选");
            room.advisor.login(owner);
            room.advisor.login(other);
            room.advisor.selectAccount(owner);
            try (var paper = new StudioChannel(room, "trees", profile, 70, 1)) {
                room.advisor.moveAccount(other, 0);
                assertTrue(paper.valid());
                var blocked = assertThrows(IOException.class, () -> StudioDraw.prepare(room, profile, 10, "图论", 1));
                assertTrue(blocked.getMessage().contains("首选"), blocked::getMessage);
                assertEquals(owner, room.advisor.selectedAccount().orElseThrow());
                assertTrue(paper.valid());
            }
            room.advisor.enableAccount(other, false);
            assertTrue(StudioDraw.prepare(room, profile, 10, "图论", 1).preview().contains("图论"));
            assertEquals(List.of("/v1/models"), requests);
        }
    }

    @Test void previewIgnoresLegacyWeightsAndAPauseStillStopsTheDraw() throws Exception {
        var profile = home.resolve("player");
        try (var room = open(profile)) {
            var owner = room.advisor.addAccount("合成注册");
            room.advisor.login(owner);
            room.advisor.selectAccount(owner);
            var legacy = profile.resolve("topic-weights.txt");
            Files.writeString(legacy, "选用==主方案\n方案==主方案\n图论=3\n概率论=2\n方案==备用\n代数");
            var before = room.notebook.topics().inventory();
            var draw = StudioDraw.prepare(room, profile, 10, "随机树", 2);
            assertTrue(draw.description().startsWith("整批检索一次，每题仅补查一次，不补抽"));
            assertTrue(draw.description().contains("共至多 2 次"));
            assertTrue(draw.description().contains("同一批、同一模型最多自动接续 5 次"));
            assertTrue(draw.description().contains("临时 HTTP 5xx 时可另重试 4 次"));
            assertTrue(draw.description().contains("可能额外消耗额度"));
            assertFalse(draw.description().contains("Codex"));
            String preview = draw.preview();
            assertFalse(preview.contains("自动接续"));
            assertTrue(preview.contains("目标 10 张，先检索整批，仅补查失败的原题"));
            assertTrue(preview.contains("含首轮最多 2 次请求"));
            assertTrue(preview.contains("可能多于或少于目标"));
            assertFalse(preview.contains("最多再检索"));
            assertTrue(preview.contains("随机树"));
            for (String local : List.of("weights", "targets", "权重", "配比", "图论", "概率论", "主方案", "备用", "代数",
                    "合成注册", owner.toString(), "same@example.test")) {
                assertFalse(preview.contains(local), local);
            }
            byte[] malformed = {(byte) 0xff};
            Files.write(legacy, malformed);
            assertEquals(preview, draw.preview());
            var changed = StudioDraw.prepare(room, profile, 10, "随机树", 1);
            assertArrayEquals(malformed, Files.readAllBytes(legacy));
            assertTrue(changed.preview().contains("随机树"));
            assertFalse(changed.preview().contains("weights"));
            assertNotEquals(preview.lines().findFirst(), changed.preview().lines().findFirst());
            assertThrows(IOException.class, () -> changed.run(preview, ignored -> fail()));

            SyntheticAccounts.open(profile).markUsageLimited(owner);
            var progress = new ArrayList<String>();
            var stopped = draw.run(preview, progress::add);
            assertTrue(progress.isEmpty(), progress.toString());
            assertTrue(stopped.message().startsWith("本次没有完整审核记录。"));
            assertTrue(stopped.message().contains("授权"));
            assertTrue(room.advisor.usageLimited());
            room.advisor.resumeAfterUsageCheck(owner);
            assertFalse(room.advisor.usageLimited());
            assertThrows(IOException.class, () -> draw.run(preview, ignored -> fail()));
            assertEquals(before, room.notebook.topics().inventory());
            assertEquals(List.of("/v1/models", "/v1/models"), requests);
        }
    }
}
