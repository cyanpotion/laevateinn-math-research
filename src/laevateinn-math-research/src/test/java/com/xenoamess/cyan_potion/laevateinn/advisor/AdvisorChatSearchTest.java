package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Choice;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent.MeteredRound;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class AdvisorChatSearchTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Choice CHAT = new Choice("discussion", "medium");
    private static final List<Turn> HISTORY = List.of(new Turn("聊聊图论。", "我们从树说起。"));
    private static final String SEARCH = """
            {"type":"web_search_call","status":"completed","action":{"type":"search","sources":[{"type":"url","url":"https://math.example.test/tree"}]}},""";
    private static final String REPLY = """
            data: {"type":"response.output_text.delta","delta":"预览"}

            data: {"type":"response.completed","response":{"status":"completed","usage":{"input_tokens":180,"output_tokens":23},"output":[%s{"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"终稿"}]}]}}

            """;
    private record Request(String authorization, JsonNode body) { }
    private final ConcurrentLinkedQueue<Request> requests = new ConcurrentLinkedQueue<>();
    private volatile boolean limit;
    private volatile boolean interruptFirst;
    private volatile String firstStream;
    private volatile int summaryPost;
    private int approvals;
    private HttpServer server;
    private Advisor advisor;
    private UUID owner;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            try (exchange) {
                String reply;
                int status = 200;
                if (exchange.getRequestURI().getPath().endsWith("/models")) {
                    reply = """
                            {"models":[{"slug":"gpt-6-astra","display_name":"Astra","visibility":"list"},
                            {"slug":"discussion","display_name":"Chat","visibility":"list","supported_reasoning_levels":["medium"],
                             "context_window":64000,"auto_compact_token_limit":1200}]}
                            """;
                } else {
                    var body = JSON.readTree(exchange.getRequestBody());
                    requests.add(new Request(exchange.getRequestHeaders().getFirst("Authorization"), body));
                    exchange.getResponseHeaders().set("x-codex-primary-used-percent", "21");
                    exchange.getResponseHeaders().set("x-codex-primary-window-minutes", "300");
                    if (limit) {
                        status = 429;
                        reply = "{\"error\":{\"code\":\"subscription_sharing_usage_limit_exceeded\"}}";
                    } else if (interruptFirst && requests.size() == 1) {
                        reply = "data: {\"type\":\"response.output_text.delta\",\"delta\":\"公开草稿\"}\n\n";
                    } else if (firstStream != null && requests.size() == 1) {
                        reply = firstStream;
                    } else if (requests.size() < summaryPost) {
                        status = 400;
                        reply = "{\"error\":{\"code\":\"context_length_exceeded\"}}";
                    } else if (requests.size() == summaryPost) {
                        reply = REPLY.formatted("").replace("预览", "摘要片段").replace("终稿", "临时摘要");
                    } else {
                        reply = REPLY.formatted(body.path("input").size() > 1 ? SEARCH : "");
                    }
                }
                byte[] bytes = reply.getBytes(UTF_8);
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        advisor = SyntheticAdvisor.open(home, home.resolve("profile"), server.getAddress().getPort());
        advisor.login();
        owner = advisor.selectedAccount().orElseThrow();
    }

    @AfterEach void close() {
        if (advisor != null) advisor.close();
        if (server != null) server.stop(0);
    }

    @Test void onlyTheApprovedTurnGetsPublicSearchAndItsOwnSources() throws Exception {
        var previews = new ArrayList<String>();
        MeteredRound answer = advisor.chatWithSearch(owner, HISTORY, "查证近期结果。", CHAT, previews::add);
        assertEquals(new MeteredRound("终稿", 180, 23, List.of("https://math.example.test/tree")), answer);
        assertEquals(List.of("预览"), previews);
        assertTrue(advisor.profiles().getFirst().windows().isPresent());
        var sent = requests.remove();
        assertEquals("Bearer synthetic-" + owner, sent.authorization());
        var body = sent.body();
        assertEquals("discussion", body.path("model").asText());
        assertEquals("medium", body.at("/reasoning/effort").asText());
        assertEquals(Advisor.CHAT_SEARCH, body.path("instructions").asText());
        assertFalse(Advisor.CHAT_SEARCH.contains("不能联网"));
        assertEquals(JSON.readTree("""
                [{"role":"user","content":"聊聊图论。"},{"role":"assistant","content":"我们从树说起。"},
                 {"role":"user","content":"查证近期结果。"}]
                """), body.path("input"));
        assertEquals(JSON.readTree("[{\"type\":\"web_search\"}]"), body.path("tools"));
        assertEquals("auto", body.path("tool_choice").asText("auto"));
        assertEquals("web_search_call.action.sources", body.at("/include/0").asText());

        var direct = advisor.chatWithSearch(owner, List.of(), "一加一呢？", null, previews::add);
        assertEquals(new MeteredRound("终稿", 180, 23), direct);
        assertEquals("gpt-6-astra", requests.remove().body().path("model").asText());
        assertEquals("终稿", advisor.chat(owner, "你好", previews::add));
        var plain = requests.remove().body();
        assertEquals(Advisor.CHAT, plain.path("instructions").asText());
        assertTrue(Advisor.CHAT.contains("不能联网"));
        assertFalse(plain.has("tools"));
        assertFalse(plain.has("include"));
        assertTrue(requests.isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"1,false", "2,false", "2,true"})
    void compactBeforeSendingOrAfterAnExplicitContextRejection(int summaryIndex, boolean streamRejection)
            throws Exception {
        if (streamRejection) {
            firstStream = """
                    data: {"type":"response.created","response":{"id":"resp_test","output":[]}}

                    data: {"type":"response.failed","response":{"error":{"code":"context_length_exceeded"}}}

                    """;
        }
        summaryPost = summaryIndex;
        var history = List.of(new Turn("旧问题", "a".repeat(summaryIndex == 1 ? 6000 : 1000)));
        var previews = new ArrayList<String>();
        var answer = advisor.chat(owner, history, "新问题", CHAT, true, previews::add,
                "临时摘要"::equals, () -> approvals++);
        assertEquals(new MeteredRound("终稿", 180, 23, List.of("https://math.example.test/tree")), answer);
        assertEquals(List.of("预览"), previews);
        assertEquals(summaryIndex + 1, approvals);
        assertEquals(approvals, requests.size());
        for (var request : requests) {
            assertEquals("Bearer synthetic-" + owner, request.authorization());
            assertEquals(CHAT.slug(), request.body().path("model").textValue());
            assertEquals(CHAT.effort(), request.body().at("/reasoning/effort").textValue());
        }
        if (summaryIndex == 2) assertEquals("新问题", requests.remove().body().at("/input/2/content").textValue());
        var summary = requests.remove().body();
        assertFalse(summary.has("tools"));
        assertFalse(summary.has("include"));
        assertFalse(summary.toString().contains("新问题"));
        assertEquals("旧问题", summary.at("/input/0/content").textValue());
        assertEquals(history.getFirst().answer(), summary.at("/input/1/content").textValue());
        var last = requests.remove().body();
        assertEquals(Advisor.CHAT_SEARCH, last.path("instructions").textValue());
        assertEquals("web_search", last.at("/tools/0/type").textValue());
        assertEquals("临时摘要", last.at("/input/1/content").textValue());
        assertEquals("新问题", last.at("/input/2/content").textValue());
        assertFalse(last.toString().contains("旧问题"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"type\":\"response.output_text.delta\",\"delta\":\"部分答复\"}",
            "{\"type\":\"response.web_search_call.completed\",\"item_id\":\"ws_1\",\"output_index\":0}",
            "{\"type\":\"response.output_item.done\",\"output_index\":0,\"item\":{\"type\":\"reasoning\",\"status\":\"completed\"}}"
    })
    void anOverflowAfterGenerationCannotStartAnotherAnswerOrSummary(String progress) {
        firstStream = "data: " + progress + "\n\n" + """
                data: {"type":"response.incomplete","response":{"incomplete_details":{"reason":"context_length_exceeded"}}}

                """;
        assertNoReplay(1);
    }

    @Test void aRejectedReconnectCannotRestartTheOriginalQuestion() {
        interruptFirst = true;
        assertNoReplay(2);
        assertEquals("公开草稿", List.copyOf(requests).getLast().body().at("/input/3/content").textValue());
    }

    @Test void aTerminalEventCanReportGeneratedTokensWithoutAPreview() {
        firstStream = """
                data: {"type":"response.failed","response":{"error":{"code":"context_length_exceeded"},"usage":{"output_tokens":9}}}

                """;
        assertNoReplay(1);
    }

    @Test void aReturnedMessageCannotMasqueradeAsALocalInputLimit() {
        firstStream = """
                data: {"type":"response.completed","response":{"status":"completed","output":[
                data: {"type":"message","role":"assistant","incomplete_details":{"reason":"input_too_long"}}]}}

                """;
        assertNoReplay(1);
    }

    private void assertNoReplay(int expected) {
        summaryPost = expected + 1;
        var history = List.of(new Turn("旧问题", "a".repeat(1000)));
        assertThrows(Advisor.Notice.class, () -> advisor.chat(owner, history, "新问题", CHAT,
                true, ignored -> {}, "临时摘要"::equals, () -> approvals++),
                () -> "Unexpected replay, observed " + requests.size() + " posts");
        assertEquals(expected, requests.size());
        assertEquals(expected, approvals);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void unsafeSummaryOrWithdrawnApprovalStopsTheNextSend(boolean unsafe) {
        summaryPost = 1;
        var history = List.of(new Turn("旧问题", "a".repeat(6000)));
        var notice = assertThrows(Advisor.Notice.class, () -> advisor.chat(owner, history, "新问题", CHAT,
                false, text -> fail("summary in preview"), text -> !unsafe, () -> {
                    if (++approvals > 1) throw new CancellationException();
                }));
        assertFalse(notice.getMessage().contains("临时摘要"));
        assertEquals(unsafe ? 1 : 2, approvals);
        assertEquals(1, requests.size());
        assertFalse(requests.element().body().has("tools"));
    }

    @Test void reconnectKeepsTheApprovedConversationAndSearchWithTheOriginalAccount() throws Exception {
        interruptFirst = true;
        var result = advisor.chatWithSearch(owner, HISTORY, "请查证。", CHAT, ignored -> {});
        assertEquals(new MeteredRound("终稿", 180, 23, List.of("https://math.example.test/tree")), result);
        assertEquals(2, requests.size());
        var first = requests.remove();
        var resumed = requests.remove();
        assertEquals("Bearer synthetic-" + owner, first.authorization());
        assertEquals(first.authorization(), resumed.authorization());
        for (String key : List.of("instructions", "tools", "model", "reasoning", "include"))
            assertEquals(first.body().required(key), resumed.body().required(key));
        var input = resumed.body().required("input");
        assertEquals(5, input.size());
        for (int i = 0; i < 3; i++) assertEquals(first.body().required("input").get(i), input.get(i));
        assertEquals("assistant", input.at("/3/role").textValue());
        assertEquals("公开草稿", input.at("/3/content").textValue());
        assertEquals("user", input.at("/4/role").textValue());
    }

    @Test void subscriptionStopBlocksBothChatModesWithoutRetryingOrChangingAccounts() throws Exception {
        UUID other = advisor.addAccount("乙");
        advisor.login(other);
        assertThrows(Advisor.Notice.class, () -> advisor.chatWithSearch(other, HISTORY, "继续", CHAT, ignored -> {}));
        assertThrows(Advisor.Notice.class, () -> advisor.chatWithSearch(owner, HISTORY, "继续",
                new Choice("discussion", "high"), ignored -> {}));
        assertThrows(IllegalArgumentException.class, () -> advisor.chatWithSearch(owner, null, "继续", CHAT, ignored -> {}));
        assertTrue(requests.isEmpty());
        limit = true;
        assertThrows(Advisor.Notice.class, () -> advisor.chatWithSearch(owner, HISTORY, "查证", CHAT, ignored -> {}));
        assertTrue(advisor.usageLimited());
        assertFalse(advisor.profiles().getLast().usageLimited());
        assertThrows(Advisor.Notice.class, () -> advisor.chatWithSearch(owner, HISTORY, "继续", CHAT, ignored -> {}));
        assertThrows(Advisor.Notice.class, () -> advisor.chat(owner, "你好", ignored -> {}));
        assertEquals(1, requests.size());
    }

    @Test void logoutDuringPreviewDiscardsTheFinalAnswerAndSources() throws Exception {
        var preview = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = workers.submit(() -> advisor.chatWithSearch(owner, HISTORY, "查证", CHAT, text -> {
                preview.countDown();
                try {
                    assertTrue(resume.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException cancelled) {
                    // Even a callback consuming the interrupt cannot revive this request.
                }
            }));
            try {
                assertTrue(preview.await(5, TimeUnit.SECONDS));
                advisor.logout(owner);
            } finally {
                resume.countDown();
            }
            var failed = assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, failed.getCause());
        }
        assertEquals(1, requests.size());
    }
}
