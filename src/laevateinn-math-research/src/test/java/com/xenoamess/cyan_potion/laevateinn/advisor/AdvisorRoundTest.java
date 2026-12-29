package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Choice;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Delivery;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Diagnostic;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.RoundFailure;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class AdvisorRoundTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MODELS = """
            {"models":[{"slug":"gpt-6-astra","display_name":"Default","visibility":"list","supported_reasoning_levels":["xhigh"]},
                       {"slug":"review","display_name":"Review","visibility":"list","supported_reasoning_levels":["medium"]},
                       {"slug":"selected","display_name":"Test","visibility":"list","supported_reasoning_levels":["high"]}]}
            """;
    private static final Choice PIN = new Choice("selected", "high");
    private static final Choice LATEST = new Choice("", "xhigh");
    private static final Choice ASTRA = new Choice("gpt-6-astra", "xhigh");
    private static final Choice REVIEW = new Choice("review", "medium");
    private static final String PREVIEW = "data: {\"type\":\"response.output_text.delta\",\"delta\":\"预览\"}\n\n";
    private static final String SEARCH = """
            {"type":"web_search_call","status":"completed","action":{"type":"search","sources":[
            {"type":"url","url":"https://math.example.test/tree"}]}}""";
    private static final String MESSAGE = """
            {"type":"message","role":"assistant","status":"completed","content":[
            {"type":"output_text","text":"{\\"result\\":1}"}]}""";
    private static final String LIMIT = """
            {"error":{"code":"subscription_sharing_usage_limit_exceeded","message":"PRIVATE"}}
            """;
    private static final Message COORDINATOR = new Message("规范原文\n主任务", "仅协调者可见的合成资料");
    private record Reply(int status, String body) { }
    private record Request(String auth, String clientId, JsonNode body) { }

    private final Queue<Reply> replies = new ConcurrentLinkedQueue<>();
    private final Queue<Request> requests = new ConcurrentLinkedQueue<>();
    private final List<String> previews = new ArrayList<>();
    @TempDir Path home;
    private HttpServer server;
    private volatile String catalog = MODELS;
    private Advisor advisor;
    private UUID owner;

    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            try (exchange) {
                Reply reply;
                if ("GET".equals(exchange.getRequestMethod()) && "/v1/models".equals(exchange.getRequestURI().getPath())) {
                    reply = new Reply(200, catalog);
                } else {
                    requests.add(new Request(exchange.getRequestHeaders().getFirst("Authorization"),
                            exchange.getRequestHeaders().getFirst("X-Client-Request-Id"),
                            JSON.readTree(exchange.getRequestBody())));
                    reply = replies.poll();
                    if (reply == null) reply = new Reply(400, "{}");
                }
                byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(reply.status(), bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        var client = LoopbackResponses.open(server.getAddress().getPort());
        var accounts = SyntheticAccounts.open(home);
        advisor = new Advisor(home, accounts, id -> new AdvisorService.Registered(accounts, id, client));
        owner = advisor.addAccount("甲");
        advisor.login(owner);
        advisor.selectAccount(owner);
        advisor.select("selected", "high");
    }

    @AfterEach void stop() {
        if (advisor != null) advisor.close();
        server.stop(0);
    }

    private static Reply completed(String items) {
        return completed(items, null);
    }

    private static Reply completed(String items, String usage) {
        return new Reply(200, PREVIEW + "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\","
                + "\"output\":[" + items.replace("\n", "") + "]"
                + (usage == null ? "" : ",\"usage\":" + usage) + "}}\n\n");
    }

    private RoundFailure failure(boolean search) {
        RoundFailure result = assertThrows(RoundFailure.class,
                () -> advisor.executeRound(owner, COORDINATOR, search, previews::add));
        assertNull(result.getCause());
        assertFalse(result.getMessage().contains("PRIVATE"));
        return result;
    }

    @Test void eachRoleGetsExactlyItsOwnMessageAndOneRequestOnTheChosenRegistration() throws Exception {
        Message blind = new Message("独立复核", "Frozen tree example");
        replies.add(completed(SEARCH + "," + MESSAGE));
        replies.add(completed(MESSAGE));
        assertEquals("{\"result\":1}", advisor.executeRound(owner, COORDINATOR, true, previews::add));
        assertEquals("{\"result\":1}", advisor.executeRound(owner, blind, false, previews::add));
        assertEquals(List.of("预览", "预览"), previews);
        for (var message : List.of(COORDINATOR, blind)) {
            var request = requests.remove();
            assertEquals("Bearer synthetic-" + owner, request.auth());
            var expected = JSON.createObjectNode().put("model", "selected").put("store", false).put("stream", true)
                    .put("instructions", message.instructions());
            expected.putObject("reasoning").put("effort", "high");
            expected.putArray("input").addObject().put("role", "user").put("content", message.input());
            if (message == COORDINATOR) {
                expected.putArray("tools").addObject().put("type", "web_search");
                expected.put("tool_choice", "required");
                expected.putArray("include").add("web_search_call.action.sources");
            }
            assertEquals(expected, request.body());
        }
        assertTrue(requests.isEmpty());
    }

    private void assertNextChoice(Choice expected) {
        var sent = requests.remove().body();
        assertEquals(expected.slug(), sent.path("model").textValue());
        assertEquals(expected.effort(), sent.at("/reasoning/effort").textValue());
    }

    @Test void overlappingRoundsKeepTheirModelsTokensAndSourcesWithTheirOwnFinalAnswer() throws Exception {
        replies.add(completed(SEARCH.replace("/tree", "/tree?q=PRIVATE#one") + "," + MESSAGE.replace("result", "first"),
                "{\"input_tokens\":3000000000,\"output_tokens\":7}"));
        replies.add(completed(SEARCH.replace("/tree", "/proof") + "," + MESSAGE.replace("result", "second"),
                "{\"input_tokens\":0,\"output_tokens\":23}"));
        var started = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = workers.submit(() -> advisor.executeMeteredRound(owner, COORDINATOR, true, text -> {
                started.countDown();
                try {
                    if (!resume.await(10, TimeUnit.SECONDS)) fail("Second round did not finish");
                } catch (InterruptedException cancelled) {
                    Thread.currentThread().interrupt();
                }
            }, LATEST));
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertEquals(PIN, advisor.resolveChoice(null));
                assertEquals(ASTRA, advisor.resolveChoice(LATEST));
                var blind = new Message("独立复核", "Frozen tree example");
                var second = advisor.executeMeteredRound(owner, blind, true, previews::add, REVIEW);
                assertEquals("{\"second\":1}", second.text());
                assertEquals(0, second.inputTokens());
                assertEquals(23, second.outputTokens());
                assertEquals(List.of("https://math.example.test/proof"), second.searchSources());
                assertThrows(UnsupportedOperationException.class, () -> second.searchSources().clear());
                assertFalse(second.toString().contains("second"));
                assertFalse(second.toString().contains("math.example.test"));
            } finally {
                resume.countDown();
            }
            var result = first.get(5, TimeUnit.SECONDS);
            assertEquals("{\"first\":1}", result.text());
            assertEquals(3_000_000_000L, result.inputTokens());
            assertEquals(7, result.outputTokens());
            assertEquals(List.of("https://math.example.test/tree"), result.searchSources());
        }
        assertEquals(2, requests.size());
        assertNextChoice(ASTRA);
        assertNextChoice(REVIEW);
        assertEquals(PIN, advisor.resolveChoice(null));
    }

    @Test void drawUsesTheBatchChoiceOnlyAndKeepsTheSearchRequirement() throws Exception {
        Path rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["common.md"],"steps":{"0":["draw.md"]}}
                """);
        Files.writeString(rules.resolve("common.md"), "COMMON");
        Files.writeString(rules.resolve("draw.md"), "DRAW_ONLY");
        replies.add(completed(SEARCH + "," + MESSAGE));
        replies.add(completed(MESSAGE));
        assertEquals("{\"result\":1}", advisor.draw(owner, "合成抽题", previews::add, LATEST));
        var body = requests.element().body();
        assertTrue(body.path("instructions").textValue().contains("DRAW_ONLY"));
        assertEquals("web_search", body.at("/tools/0/type").textValue());
        assertEquals("required", body.path("tool_choice").textValue());
        assertNextChoice(ASTRA);
        assertThrows(Advisor.Notice.class, () -> advisor.draw(owner, "合成抽题", previews::add));
        assertNextChoice(PIN);
    }

    @Test void drawRejectsAChangedRuleBeforeSendingEvenIfTheOriginalIsRestoredBeforeAdmission() throws Exception {
        Path root = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"0":["draw.md"]}}
                """);
        var step = Files.writeString(root.resolve("draw.md"), "APPROVED_RULE");
        var loader = new RuleLoader(root);
        var original = loader.snapshot(0, RuleLoader.Role.COORDINATOR);
        replies.add(completed(SEARCH + "," + MESSAGE));
        Files.writeString(step, "OTHER_RULE");
        try {
            assertThrows(Advisor.Notice.class,
                    () -> advisor.draw(owner, "合成抽题", previews::add, REVIEW, original.digest()));
        } finally {
            Files.writeString(step, "APPROVED_RULE");
        }
        assertEquals(original, loader.snapshot(0, RuleLoader.Role.COORDINATOR));
        assertThrows(Advisor.Notice.class, () -> advisor.draw(owner, "合成抽题", previews::add, REVIEW, null));
        assertTrue(requests.isEmpty());
        assertTrue(previews.isEmpty());
        assertEquals("{\"result\":1}", advisor.draw(owner, "合成抽题", previews::add, REVIEW, original.digest()));
        var body = requests.element().body();
        assertEquals("合成抽题", body.at("/input/0/content").textValue());
        assertTrue(body.path("instructions").textValue().contains(original.digest()));
        assertTrue(body.path("instructions").textValue().contains(original.text()));
        assertEquals("required", body.path("tool_choice").textValue());
        assertNextChoice(REVIEW);
        assertTrue(requests.isEmpty());
    }

    @Test void rejectedOverrideBlocksOnlyThatChoiceAcrossBackendsUntilCatalogRefresh() throws Exception {
        replies.add(new Reply(400, "{\"error\":{\"code\":\"model_not_found\"}}"));
        var rejected = assertThrows(RoundFailure.class,
                () -> advisor.executeMeteredRound(owner, COORDINATOR, false, previews::add, LATEST));
        assertEquals(Delivery.REJECTED, rejected.delivery());
        assertNextChoice(ASTRA);
        assertThrows(Advisor.Notice.class, () -> advisor.resolveChoice(ASTRA));
        assertThrows(Advisor.Notice.class, () -> advisor.resolveChoice(LATEST));
        assertThrows(Advisor.Notice.class, () -> advisor.codex(owner, home, home, UUID.randomUUID(), LATEST));
        assertEquals(PIN, advisor.resolveChoice(null));
        try (var agent = advisor.codex(owner, home.resolve("unused"), home, UUID.randomUUID(), REVIEW)) {
            assertFalse(agent.running());
            assertEquals(PIN, advisor.resolveChoice(null));
        }
        advisor.refreshModels();
        assertEquals(ASTRA, advisor.resolveChoice(LATEST));
        assertTrue(requests.isEmpty());
    }

    @Test void staleOrInvalidChoicesCannotFallBackAfterRefreshOrAccountSwitch() throws Exception {
        Choice approved = advisor.resolveChoice(LATEST);
        catalog = MODELS.replace("gpt-6-astra", "gpt-7-astra");
        advisor.refreshModels();
        var replacement = new Choice("gpt-7-astra", "xhigh");
        assertEquals(replacement, advisor.resolveChoice(LATEST));
        for (var invalid : List.of(approved, new Choice("selected", "xhigh"), new Choice("", "high"),
                new Choice("review", null), new Choice(null, "high"))) {
            assertThrows(Advisor.Notice.class, () -> advisor.resolveChoice(invalid));
            var failure = assertThrows(RoundFailure.class,
                    () -> advisor.executeMeteredRound(owner, COORDINATOR, false, previews::add, invalid));
            assertEquals(Delivery.REJECTED, failure.delivery());
        }
        assertEquals(PIN, advisor.resolveChoice(null));
        UUID other = advisor.addAccount("乙");
        advisor.login(other);
        advisor.selectAccount(other);
        assertEquals(replacement, advisor.resolveChoice(null));
        var wrongOwner = assertThrows(RoundFailure.class,
                () -> advisor.executeMeteredRound(owner, COORDINATOR, false, previews::add, replacement));
        assertEquals(Delivery.REJECTED, wrongOwner.delivery());
        assertThrows(Advisor.Notice.class, () -> advisor.draw(owner, "旧抽题", previews::add, replacement));
        assertThrows(Advisor.Notice.class, () -> advisor.codex(owner, home, home, UUID.randomUUID(), replacement));
        assertTrue(requests.isEmpty());
        assertTrue(previews.isEmpty());
    }

    @Test void anOverrideCannotBypassOrTransferAPlanStop() throws Exception {
        replies.add(new Reply(429, LIMIT));
        var stopped = assertThrows(RoundFailure.class,
                () -> advisor.executeMeteredRound(owner, COORDINATOR, false, previews::add, REVIEW));
        assertTrue(stopped.usageLimited());
        assertNextChoice(REVIEW);
        assertThrows(Advisor.Notice.class, () -> advisor.resolveChoice(null));
        assertThrows(Advisor.Notice.class, () -> advisor.resolveChoice(ASTRA));
        var blocked = assertThrows(RoundFailure.class,
                () -> advisor.executeMeteredRound(owner, COORDINATOR, false, previews::add, ASTRA));
        assertTrue(blocked.usageLimited());
        assertEquals(Delivery.REJECTED, blocked.delivery());
        UUID other = advisor.addAccount("乙");
        advisor.login(other);
        advisor.selectAccount(other);
        assertEquals(REVIEW, advisor.resolveChoice(REVIEW));
        assertTrue(requests.isEmpty());
    }

    @Test void missingUsageIsIndependentOfPriorSuccessFailureAndTheOtherCount() throws Exception {
        replies.add(completed(MESSAGE, "{\"input_tokens\":1,\"output_tokens\":2}"));
        replies.add(completed(MESSAGE, "{\"input_tokens\":999,\"output_tokens\":777}"));
        replies.add(completed(MESSAGE));
        replies.add(completed(MESSAGE, "{\"input_tokens\":8,\"output_tokens\":-4}"));
        replies.add(completed(MESSAGE, "{\"input_tokens\":\"17\",\"output_tokens\":6}"));
        assertEquals("{\"result\":1}", advisor.executeRound(owner, COORDINATOR, false, previews::add));
        var error = assertThrows(RoundFailure.class,
                () -> advisor.executeMeteredRound(owner, COORDINATOR, true, previews::add));
        assertEquals(Delivery.ACCEPTED, error.delivery());
        assertTrue(error.getMessage().contains("检索"));
        assertEquals(999, error.inputTokens());
        assertEquals(777, error.outputTokens());
        var unknown = advisor.executeMeteredRound(owner, COORDINATOR, false, previews::add);
        assertEquals(-1, unknown.inputTokens());
        assertEquals(-1, unknown.outputTokens());
        assertEquals(new Advisor.MeteredRound("{\"result\":1}", -1, -1), unknown);
        var inputOnly = advisor.executeMeteredRound(owner, COORDINATOR, false, previews::add);
        assertEquals(8, inputOnly.inputTokens());
        assertEquals(-1, inputOnly.outputTokens());
        var outputOnly = advisor.executeMeteredRound(owner, COORDINATOR, false, previews::add);
        assertEquals(-1, outputOnly.inputTokens());
        assertEquals(6, outputOnly.outputTokens());
        assertEquals(5, requests.size());
    }

    private void rejectedSearch(String items, Diagnostic expected, String reason) {
        replies.add(completed(items));
        var failure = failure(true);
        assertEquals(Delivery.ACCEPTED, failure.delivery());
        assertEquals(expected, failure.diagnostic());
        assertTrue(failure.getMessage().contains(reason), expected.name());
    }

    @Test void aSearchNeedsRealToolOrFinalCitationMetadataEvenWithALinkInTheAnswer() throws Exception {
        String empty = SEARCH.replace("https://math.example.test/tree", "file:///private");
        String claim = MESSAGE.replace("result", "https://math.example.test/tree");
        rejectedSearch(claim, Diagnostic.SEARCH_UNVERIFIED, "未确认联网检索完成");
        rejectedSearch(SEARCH.replace("completed", "failed") + "," + claim,
                Diagnostic.SEARCH_ACTION_FAILED, "网页操作未成功或回执有误");
        rejectedSearch(SEARCH.replace("\"status\":\"completed\",", "") + "," + claim,
                Diagnostic.SEARCH_STATUS_MISSING, "缺少网页工具的完成状态");
        rejectedSearch(SEARCH.replace("\"search\"", "\"open_page\"") + "," + claim,
                Diagnostic.SEARCH_UNVERIFIED, "未确认联网检索完成");
        String page = """
                {"type":"web_search_call","status":"completed","action":{"type":"open_page",
                "url":"https://math.example.test/tree"}}""";
        rejectedSearch(page + "," + claim, Diagnostic.SEARCH_PAGES_ONLY, "缺少独立检索记录");
        for (String invalid : List.of(empty, SEARCH.replace("math.example.test", "127.0.0.1"),
                SEARCH.replace("math.example.test", "user@math.example.test"))) {
            rejectedSearch(invalid + "," + claim, Diagnostic.NO_SOURCE, "未返回可用的来源证据");
        }
        String annotated = MESSAGE.replace("\"text\":", """
                "annotations":[{"type":"url_citation","url":"https://math.example.test/tree"}],"text":""");
        rejectedSearch(annotated, Diagnostic.SEARCH_UNVERIFIED, "未确认联网检索完成");
        replies.add(completed(empty + "," + annotated));
        assertEquals("{\"result\":1}", advisor.executeRound(owner, COORDINATOR, true, previews::add));
        assertEquals(10, requests.size());
    }

    @Test void refusalOfAReconnectCannotRefundAnEarlierAttemptOnTheSameTicket() {
        for (int i = 0; i < 5; i++) replies.add(new Reply(502, "{\"error\":{\"message\":\"PRIVATE\"}}"));
        var gateway = failure(false);
        assertEquals(Delivery.UNKNOWN, gateway.delivery());
        assertEquals(Diagnostic.SERVICE, gateway.diagnostic());
        assertEquals(5, requests.size());
        assertEquals(1, requests.stream().map(Request::clientId).distinct().count());
        requests.clear();
        for (String start : List.of(": keep-alive\n\n", "data: {\"type\":\"response.output_text.unrecognized\"}\n\n",
                "data: {\"type\":\"response.created\",\"response\":{\"id\":\"a\"}}\n\n", PREVIEW)) {
            replies.add(new Reply(200, start));
            replies.add(new Reply(429, "{\"error\":{\"code\":\"rate_limit_exceeded\"}}"));
            var refused = failure(false);
            boolean accepted = start.contains("response.created") || start.equals(PREVIEW);
            assertEquals(accepted ? Delivery.ACCEPTED : Delivery.UNKNOWN, refused.delivery());
            assertTrue(refused.rateLimited());
            assertFalse(refused.getMessage().contains("预览"));
            assertEquals(-1, refused.inputTokens());
            assertEquals(-1, refused.outputTokens());
            assertEquals(2, requests.size());
            assertEquals(requests.remove().clientId(), requests.remove().clientId());
        }
        assertEquals(List.of("预览"), previews);
    }

    @Test void replacementTicketStartsUnsentEvenIfTheEarlierProofAttemptWasAccepted() {
        UUID first = UUID.randomUUID(), next = UUID.randomUUID();
        var proof = new ResponseActivity() {
            @Override public void accept(String text) {}
            @Override public void activity(Phase phase) {}
            @Override public boolean stageReply() { return true; }
            @Override public UUID clientRequestId() { return first; }
            @Override public UUID beforeReconnect(UUID current, boolean accepted) {
                assertEquals(first, current);
                assertTrue(accepted);
                return next;
            }
        };
        replies.add(new Reply(200, PREVIEW));
        replies.add(new Reply(429, "{\"error\":{\"code\":\"rate_limit_exceeded\"}}"));
        var refused = assertThrows(RoundFailure.class,
                () -> advisor.executeRound(owner, COORDINATOR, false, proof));
        assertEquals(Delivery.REJECTED, refused.delivery());
        assertTrue(refused.rateLimited());
        assertEquals(-1, refused.inputTokens());
        assertEquals(-1, refused.outputTokens());
        assertEquals(List.of(first.toString(), next.toString()), requests.stream().map(Request::clientId).toList());
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 503})
    void reconnectAfterAToolReusesItsOutputWithoutRunningOrChargingItAgain(int status) throws Exception {
        UUID first = UUID.randomUUID(), tool = UUID.randomUUID(), retry = status == 503 ? UUID.randomUUID() : tool;
        var actions = new ArrayList<String>();
        var schema = JSON.readTree("""
                {"type":"object","additionalProperties":false,"required":["proof"],"properties":{"proof":{"type":"string"}}}
                """);
        var tools = new ResearchTools(List.of(new ResearchTools.Definition("check", "Check", schema)), (name, args) -> {
            actions.add(name);
            return "verified fixture";
        });
        var tickets = new Advisor.ToolBudget() {
            @Override public int maxRequests() { return 2; }
            @Override public void beforeTool(long in, long out) { actions.add("settle " + in + "/" + out); }
            @Override public Advisor.Reservation next() {
                actions.add("reserve");
                return new Advisor.Reservation(tool, Duration.ofSeconds(5));
            }
        };
        var listener = new ResponseActivity() {
            @Override public void accept(String text) {}
            @Override public void activity(Phase phase) {}
            @Override public UUID clientRequestId() { return first; }
            @Override public UUID beforeReconnect(UUID current, boolean accepted) {
                assertEquals(tool, current);
                assertEquals(status == 200, accepted);
                actions.add("reconnect");
                return retry;
            }
        };
        replies.add(completed("""
                {"type":"function_call","namespace":"research_tools","name":"check","id":"fc_1",
                 "call_id":"call_1","status":"completed","arguments":"{\\"proof\\":\\"rfl\\"}"}
                """, "{\"input_tokens\":11,\"output_tokens\":3}"));
        replies.add(new Reply(status, status == 200 ? PREVIEW : "{}"));
        replies.add(completed(MESSAGE, "{\"input_tokens\":22,\"output_tokens\":7}"));
        var done = advisor.executeMeteredRound(owner, COORDINATOR, false, listener, PIN,
                Duration.ofSeconds(5), tools, tickets);
        assertEquals(List.of("settle 11/3", "check", "reserve", "reconnect"), actions);
        assertEquals(List.of(first.toString(), tool.toString(), retry.toString()),
                requests.stream().map(Request::clientId).toList());
        assertEquals(new Advisor.MeteredRound("{\"result\":1}", 22, 7), done);
        requests.remove();
        for (var sent : requests) assertEquals("verified fixture", sent.body().at("/input/2/output").textValue());
    }

    @Test void cancellingFromTheFirstPreviewCannotReturnACompleteAnswerOrRefundTheTurn() {
        replies.add(completed(MESSAGE));
        boolean cancelled;
        RoundFailure failure;
        try {
            failure = assertThrows(RoundFailure.class, () -> advisor.executeRound(owner, COORDINATOR, false,
                    text -> Thread.currentThread().interrupt()));
        } finally {
            cancelled = Thread.interrupted();
        }
        assertTrue(cancelled);
        assertEquals(Delivery.ACCEPTED, failure.delivery());
        assertEquals(1, requests.size());
    }

    @Test void replacementReservationCannotExtendTheDeadlineOrReviveACancelledWorker() {
        var listener = new ResponseActivity() {
            boolean interrupted;
            @Override public void accept(String text) {}
            @Override public void activity(Phase phase) {}
            @Override public UUID beforeReconnect(UUID current, boolean accepted) {
                assertTrue(accepted);
                try {
                    Thread.sleep(Duration.ofSeconds(10));
                    fail("The round's original deadline was lost");
                } catch (InterruptedException consumed) {
                    interrupted = true;
                }
                return UUID.randomUUID();
            }
        };
        replies.add(new Reply(200, PREVIEW));
        var expired = assertThrows(RoundFailure.class, () -> advisor.executeMeteredRound(
                owner, COORDINATOR, false, listener, PIN, Duration.ofSeconds(2)));
        assertTrue(listener.interrupted);
        assertEquals(Diagnostic.DEADLINE, expired.diagnostic());
        assertEquals(Delivery.REJECTED, expired.delivery());
        assertEquals(1, requests.size());
    }

    @Test void protocolNoticesUseOnlyLocalEvidenceAndRetainEachTurnsAdmission() {
        replies.add(new Reply(200, "data: {\"PRIVATE\":\n\n"));
        replies.add(new Reply(200, """
                data: {"type":"response.created","sequence_number":7,"response":{"id":"PRIVATE_ID"}}

                data: {"type":"response.output_text.delta","sequence_number":7,"delta":"PRIVATE_TEXT"}

                """));
        var malformed = failure(false);
        assertEquals(Delivery.UNKNOWN, malformed.delivery());
        assertEquals(Diagnostic.MALFORMED_JSON, malformed.diagnostic());
        assertTrue(malformed.getMessage().contains("事件数据无法按 JSON 解析"));
        assertTrue(malformed.getMessage().contains("受理状态不明，请先核对，不能直接重发"));
        var repeated = failure(false);
        assertEquals(Delivery.ACCEPTED, repeated.delivery());
        assertEquals(Diagnostic.SEQUENCE_REPEATED, repeated.diagnostic());
        assertTrue(repeated.getMessage().contains("事件序号重复"));
        assertTrue(repeated.getMessage().contains("已受理，未采用结果"));
        assertTrue(previews.isEmpty());
        assertEquals(2, requests.size());
    }

    @Test void explicitRejectionBlocksTheChoiceAndACrossAccountRetryNeverSends() throws Exception {
        replies.add(new Reply(400, "{\"error\":{\"code\":\"model_not_found\",\"message\":\"PRIVATE\"}}"));
        assertEquals(Delivery.REJECTED, failure(false).delivery());
        assertEquals(Delivery.REJECTED, failure(false).delivery());
        UUID other = advisor.addAccount("乙");
        advisor.login(other);
        advisor.selectAccount(other);
        assertEquals(Delivery.REJECTED, failure(false).delivery());
        assertEquals(1, requests.size());
    }

    @Test void aPlanStopIsDistinctFromThrottlingAndOnlyPausesThisRegistration() throws Exception {
        replies.add(new Reply(429, "{\"error\":{\"code\":\"rate_limit_exceeded\"}}"));
        replies.add(new Reply(429, LIMIT));
        var throttled = failure(false);
        assertTrue(throttled.rateLimited());
        assertFalse(throttled.usageLimited());
        assertFalse(advisor.usageLimited());
        var stop = failure(false);
        assertEquals(Delivery.REJECTED, stop.delivery());
        assertTrue(stop.usageLimited());
        assertFalse(stop.rateLimited());
        assertTrue(failure(false).usageLimited());
        assertTrue(advisor.usageLimited());
        UUID other = advisor.addAccount("乙");
        advisor.login(other);
        advisor.selectAccount(other);
        assertFalse(advisor.usageLimited());
        assertEquals(2, requests.size());
    }

    @Test void aLatePlanStopStillCountsAnAlreadyAcceptedTurn() {
        replies.add(new Reply(200, PREVIEW + "data: " + LIMIT + "\n"));
        var stop = failure(false);
        assertTrue(stop.usageLimited());
        assertEquals(Delivery.ACCEPTED, stop.delivery());
        assertEquals(List.of("预览"), previews);
        assertTrue(advisor.usageLimited());
    }
}
