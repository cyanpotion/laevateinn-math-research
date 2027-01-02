package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseQuestions;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.*;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class ResponsesResearchProviderTest {
    private static final Control READY = new Control(() -> true, () -> Duration.ofSeconds(10));
    private static final String INTERRUPTED = """
            data: {"type":"response.created","sequence_number":0,"response":{"id":"resp_initial","status":"in_progress"}}

            data: {"type":"response.in_progress","sequence_number":1,"response":{"id":"resp_initial","status":"in_progress"}}

            """;
    private static final String TOOL = """
            data: {"type":"response.completed","sequence_number":0,"response":{"id":"resp_tool","status":"completed",
            "usage":{"input_tokens":11,"output_tokens":5},"output":[
            {"type":"reasoning","id":"rs_1","summary":[],"encrypted_content":"opaque-fixture"},
            {"type":"function_call","namespace":"research_tools","name":"check","id":"fc_1",
            "call_id":"call_1","status":"completed","arguments":"{}"}]}}
            """.replace("\n", "") + "\n\n";
    private static final String COMPLETE = """
            data: {"type":"response.completed","response":{"status":"completed","usage":{"input_tokens":3000000000,"output_tokens":7},"output":[
            {"type":"web_search_call","status":"completed","action":{"type":"search","sources":[{"type":"url","url":"https://math.example.test/tree"}]}},
            {"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"Answer"}]}]}}
            """.replace("\n", "") + "\n\n";
    private final AtomicInteger calls = new AtomicInteger();
    private record Post(List<String> ids, String body) {}
    private final ConcurrentLinkedQueue<Post> posts = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<String> replies = new ConcurrentLinkedQueue<>();
    private HttpServer server;
    private Advisor advisor;
    private UUID owner;
    private ResponsesResearchProvider provider;
    private volatile int status = 200;
    private volatile String answer = COMPLETE;
    private volatile int heartbeats;
    private volatile CountDownLatch holdReply;

    @BeforeEach void start(@TempDir Path home) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> reply(exchange, 200, """
                {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list","supported_reasoning_levels":["high"]}]}
                """));
        server.createContext("/v1/responses", exchange -> {
            calls.incrementAndGet();
            posts.add(new Post(List.copyOf(exchange.getRequestHeaders().getOrDefault("X-Client-Request-Id", List.of())),
                    new String(exchange.getRequestBody().readAllBytes(), UTF_8)));
            if (holdReply != null) {
                try {
                    holdReply.await(8, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            String scripted = replies.poll();
            if (scripted != null) reply(exchange, status, scripted);
            else if (heartbeats == 0) reply(exchange, status, answer);
            else try (exchange) {
                byte[] beat = (":" + " ".repeat(65_534) + "\n").getBytes(UTF_8);
                byte[] finalFrame = answer.getBytes(UTF_8);
                exchange.sendResponseHeaders(status, (long) heartbeats * beat.length + finalFrame.length);
                for (int i = 0; i < heartbeats; i++) exchange.getResponseBody().write(beat);
                exchange.getResponseBody().write(finalFrame);
            }
        });
        server.start();
        advisor = SyntheticAdvisor.open(home, home.resolve("profile"), server.getAddress().getPort());
        owner = advisor.addAccount("合成测试");
        advisor.login(owner);
        advisor.selectAccount(owner);
        provider = new ResponsesResearchProvider(advisor, owner);
    }

    private static void reply(HttpExchange exchange, int code, String body) throws IOException {
        try (exchange) {
            byte[] bytes = body.getBytes(UTF_8);
            exchange.sendResponseHeaders(code, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    @AfterEach void stop() {
        if (advisor != null) advisor.close();
        server.stop(0);
    }

    private Session open() {
        return open(UUID.randomUUID(), "Trees");
    }

    @Test void stageRepliesReachEitherRoleWithoutGrantingToolsOrClippingTheStream() throws Exception {
        String text = "a".repeat((1 << 20) + 1) + "z";
        answer = COMPLETE.replace("Answer", text);
        // Cross the old 64 MiB total without building a 64 MiB fixture in memory.
        if (Runtime.getRuntime().maxMemory() / 4 >= 66L << 20) heartbeats = 1024;
        for (boolean blind : List.of(true, false)) {
            var request = new Request(UUID.randomUUID(), new Message("Search", "Trees"), "gpt-6-astra", "high",
                    true, blind, null, true);
            try (var session = provider.open(request)) {
                var result = session.execute(READY);
                assertTrue(text.equals(result.text()));
                assertFalse(posts.remove().body().contains("research_tools"));
            }
            heartbeats = 0;
        }
        assertEquals(2, calls.get());
    }

    private Session open(UUID id, String input) {
        return provider.open(new Request(id, new Message("Search", input), "gpt-6-astra", "high", true, false));
    }

    private Session withTools(UUID id, boolean search, ResearchTools.Handler handler) {
        return withTools(id, search, handler, false);
    }

    private Session withTools(UUID id, boolean search, ResearchTools.Handler handler, boolean stage) {
        var schema = JsonNodeFactory.instance.objectNode().put("type", "object").put("additionalProperties", false);
        schema.putObject("properties");
        var grant = new ResearchTools(List.of(new ResearchTools.Definition("check", "Check a statement", schema)), handler);
        return provider.open(new Request(id, new Message("Check", "Trees"), "gpt-6-astra", "high", search, false,
                grant, stage));
    }

    @Test void onlyTheCoordinatorReceivesPublicNarrationAndNeverItsStageEnvelope() throws Exception {
        String summaries = """
                {"type":"reasoning","id":"rs","content":[{"type":"reasoning_text","text":"private"}],
                "summary":[{"type":"summary_text","text":"先核对边界。"}],"encrypted_content":"opaque"},
                {"type":"message","role":"assistant","phase":"commentary","status":"completed",
                "content":[{"type":"output_text","text":"已查阅材料。"}]},
                {"type":"message","role":"assistant","phase":"partial_answer","status":"completed",
                "content":[{"type":"output_text","text":"再检查叶节点。"}]},
                {"type":"message","role":"assistant","phase":"partial_answer","status":"completed",
                "content":[{"type":"output_text","text":"\\\\author{Someone}"}]},
                """.replace("\n", "");
        answer = COMPLETE.replace("\"output\":[", "\"output\":[" + summaries)
                .replace("\"role\":\"assistant\",\"status\"", "\"role\":\"assistant\",\"phase\":\"final_answer\",\"status\"")
                .replace("Answer", "{\\\"draft\\\":\\\"Untagged manuscript\\\"}");
        for (boolean independent : List.of(false, true)) {
            var events = new ArrayList<String>();
            var request = new Request(UUID.randomUUID(), new Message("Search", "Trees"), "gpt-6-astra", "high",
                    true, independent, null, true);
            try (var session = provider.open(request)) {
                assertEquals("{\"draft\":\"Untagged manuscript\"}", session.execute(READY, events::add).text());
            }
            assertEquals(independent ? List.of() : List.of("公开摘要 · 先核对边界。", "进度说明 · 已查阅材料。",
                    "进度说明 · 再检查叶节点。", "进度说明 · 已隐藏可能含有私人信息的内容。"), events);
        }
        assertEquals(2, calls.get());
    }

    @Test void aToolRoundWithOnlyATerminalSnapshotPublishesItsOwnNarrationBeforeTheTool() throws Exception {
        var notes = new ArrayList<String>();
        String preface = """
                {"type":"message","role":"assistant","phase":"partial_answer","status":"completed",
                "content":[{"type":"output_text","text":"现在核对。"}]},
                {"type":"message","role":"assistant","status":"completed",
                "content":[{"type":"output_text","text":"读取本篇材料。"}]},
                """.replace("\n", "");
        answer = TOOL.replace("\"output\":[", "\"output\":[" + preface);
        try (var session = withTools(UUID.randomUUID(), true, (name, arguments) -> {
            assertEquals(List.of("进度说明 · 现在核对。", "进度说明 · 读取本篇材料。"), notes);
            answer = COMPLETE;
            return "local-result";
        }, true)) {
            assertEquals("Answer", session.execute(new Tickets().control(), notes::add).text());
        }
        assertEquals(2, notes.size(), "An unphased final answer must stay private");
        assertEquals(2, calls.get());
    }

    @Test void theSharedDeskFilterRecognizesQuotedAndEscapedProposalFragments() {
        var notes = new ArrayList<String>();
        for (String text : List.of("{\"draft\":\"private\"}", "data {\\\"draft\\\":\\\"private\\\"}",
                "\"draft\": \"private\"", "~~~tex\nprivate\n~~~", "\\documentclass{article}")) {
            StudioResearchPreview.show(notes::add, "进度说明", text);
            assertEquals("进度说明 · 已隐藏稿件或结构化数据。", notes.getLast());
        }
    }

    private static class Tickets implements Posts {
        final UUID second = UUID.randomUUID();
        int settled, reserved;

        @Override public int maxRequests() { return 2; }
        @Override public void beforeTool(long input, long output) {
            assertEquals(11, input);
            assertEquals(5, output);
            settled++;
        }
        @Override public UUID next() throws Unavailable {
            assertEquals(1, settled);
            reserved++;
            return second;
        }

        Control control() { return new Control(READY.valid(), READY.remaining(), this); }
    }

    @Test void questionContinuesOnlyAfterItsOwnSettlementAndSurvivesReconnect() throws Exception {
        var displays = new AtomicInteger();
        var tickets = new Tickets() {
            @Override public int maxRequests() { return 3; }
            @Override public UUID reconnect(boolean accepted) {
                assertTrue(accepted);
                return UUID.randomUUID();
            }
        };
        provider = new ResponsesResearchProvider(advisor, owner, null, new ResponseQuestions.Channel(card -> {
            displays.incrementAndGet();
            assertEquals(1, tickets.settled);
            assertEquals(0, tickets.reserved);
            assertTrue(card.submit(List.of("One vertex")));
        }, StudioDialogue::safe, () -> {}, "Unavailable"));
        var envelope = new JsonMapper().readTree(TOOL.substring("data: ".length()));
        var item = (com.fasterxml.jackson.databind.node.ObjectNode) envelope.at("/response/output/1");
        item.put("namespace", "message_user").put("name", "request_user_input").put("arguments", """
                {"questions":[{"id":"where","header":"Case","question":"Which?",
                    "options":[{"label":"One vertex","description":"Start small"}]}]}
                """);
        replies.add("data: " + envelope + "\n\n");
        replies.add(INTERRUPTED);
        try (var session = withTools(UUID.randomUUID(), true, (name, arguments) -> fail("Unapproved tool"), true)) {
            assertEquals("Answer", session.execute(tickets.control()).text());
        }
        assertEquals(3, calls.get());
        assertEquals(1, tickets.settled);
        assertEquals(1, tickets.reserved);
        assertEquals(1, displays.get());
        assertTrue(posts.remove().body().contains("message_user"));
        var after = posts.remove();
        var resumed = posts.remove();
        assertNotEquals(after.ids(), resumed.ids());
        assertEquals(after.body(), resumed.body());
        assertTrue(after.body().contains("One vertex"));
        assertTrue(after.body().contains("function_call_output"));
    }

    @Test void blindReviewsNeverDeclareOrDisplayQuestions() throws Exception {
        provider = new ResponsesResearchProvider(advisor, owner, null, new ResponseQuestions.Channel(
                card -> fail("Review question exposed"), StudioDialogue::safe, () -> {}, "Unavailable"));
        var review = ResearchTools.reviewEvidence(Map.of("article.txt", "article"), () -> true);
        var request = new Request(UUID.randomUUID(), new Message("Review", "Trees"), "gpt-6-astra", "high",
                true, true, review, true);
        try (var session = provider.open(request)) {
            assertEquals("Answer", session.execute(new Tickets().control()).text());
        }
        assertEquals(1, calls.get());
        var body = posts.remove().body();
        assertTrue(body.contains("read_evidence"));
        assertFalse(body.contains("message_user"));
        assertFalse(body.contains("request_user_input"));
    }

    @Test void toolPostsHaveSeparateReceiptsAndOnlyTheLastUsageRemainsUnsettled(@TempDir Path profile) throws Exception {
        provider = new ResponsesResearchProvider(advisor, owner, profile);
        var first = UUID.randomUUID();
        var tickets = new Tickets();
        answer = TOOL;
        try (var session = withTools(first, true, (name, arguments) -> {
            assertEquals(1, tickets.settled);
            assertEquals(0, tickets.reserved);
            assertEquals("resp_tool", BudgetLog.response(profile, first).orElseThrow().responseId());
            answer = COMPLETE.replace("\"response\":{", "\"sequence_number\":0,\"response\":{\"id\":\"resp_answer\",");
            return "local-result";
        })) {
            var result = session.execute(tickets.control());
            assertEquals(new Result("Answer", List.of("https://math.example.test/tree"), 3_000_000_000L, 7), result);
        }
        assertEquals(1, tickets.reserved);
        assertEquals("resp_answer", BudgetLog.response(profile, tickets.second).orElseThrow().responseId());
        for (UUID id : List.of(first, tickets.second)) {
            var post = posts.remove();
            assertEquals(List.of(id.toString()), post.ids());
            assertTrue(post.body().contains("research_tools") && post.body().contains("web_search"));
            assertTrue(post.body().contains("gpt-6-astra") && post.body().contains("\"effort\":\"high\""));
            assertEquals(id.equals(tickets.second), post.body().contains("local-result"));
            assertFalse(post.body().contains(owner.toString()));
        }
        assertEquals(2, calls.get());
    }

    @Test void reconnectsAroundAToolFlushEachReceiptAndReuseItsResultOnce(@TempDir Path profile) throws Exception {
        provider = new ResponsesResearchProvider(advisor, owner, profile);
        var first = UUID.randomUUID();
        var resumed = UUID.randomUUID();
        var last = UUID.randomUUID();
        var executions = new AtomicInteger();
        var tickets = new Tickets() {
            int reconnects;

            @Override public int maxRequests() { return 4; }
            @Override public UUID reconnect(boolean accepted) throws IOException {
                assertTrue(accepted);
                boolean beforeTool = reconnects++ == 0;
                var receipt = BudgetLog.response(profile, beforeTool ? first : second).orElseThrow();
                assertEquals(beforeTool ? "resp_initial" : "resp_after_tool", receipt.responseId());
                assertEquals(beforeTool ? 1 : 2, receipt.sequenceNumber());
                return beforeTool ? resumed : last;
            }
        };
        replies.add(INTERRUPTED);
        replies.add(TOOL);
        replies.add(INTERRUPTED.replace("resp_initial", "resp_after_tool") + """
                data: {"type":"response.output_text.delta","sequence_number":2,"delta":"PARTIAL_PROGRESS"}

                """);
        answer = COMPLETE.replace("\"response\":{", "\"sequence_number\":0,\"response\":{\"id\":\"resp_answer\",");
        try (var session = withTools(first, true, (name, arguments) -> {
            assertEquals(1, tickets.settled);
            assertEquals("resp_tool", BudgetLog.response(profile, resumed).orElseThrow().responseId());
            executions.incrementAndGet();
            return "local-result";
        })) {
            var result = session.execute(tickets.control());
            assertEquals(new Result("Answer", List.of("https://math.example.test/tree"), 3_000_000_000L, 7), result);
        }
        assertEquals(1, executions.get());
        assertEquals(1, tickets.settled);
        assertEquals(1, tickets.reserved);
        assertEquals(2, tickets.reconnects);
        assertEquals("resp_answer", BudgetLog.response(profile, last).orElseThrow().responseId());
        assertEquals(4, calls.get());
        for (var id : List.of(first, resumed, tickets.second, last)) {
            var post = posts.remove();
            assertEquals(List.of(id.toString()), post.ids());
            boolean afterTool = id.equals(tickets.second) || id.equals(last);
            assertEquals(afterTool, post.body().contains("local-result"));
            assertEquals(afterTool, post.body().contains("opaque-fixture"));
            assertEquals(id.equals(last), post.body().contains("PARTIAL_PROGRESS"));
            assertEquals(post.body().indexOf("local-result"), post.body().lastIndexOf("local-result"));
        }
    }

    @Test void aBlindReconnectReservesAFreshPostWithoutGrantingTools() throws Exception {
        var first = UUID.randomUUID();
        var tickets = new Tickets() {
            @Override public UUID reconnect(boolean accepted) {
                assertFalse(accepted);
                return second;
            }
        };
        replies.add(": keepalive\n\n");
        var request = new Request(first, new Message("Review", "Trees"), "gpt-6-astra", "high", true, true, null, true);
        try (var session = provider.open(request)) {
            assertEquals("Answer", session.execute(tickets.control()).text());
        }
        assertEquals(0, tickets.settled);
        assertEquals(0, tickets.reserved);
        assertEquals(2, calls.get());
        for (var id : List.of(first, tickets.second)) {
            var post = posts.remove();
            assertEquals(List.of(id.toString()), post.ids());
            assertFalse(post.body().contains("research_tools"));
        }
    }

    @Test void reconnectWithoutABudgetKeepsItsTraceAndStillRechecksTheGrant() throws Exception {
        var id = UUID.randomUUID();
        replies.add(INTERRUPTED);
        try (var session = open(id, "Trees")) {
            assertEquals("Answer", session.execute(READY).text());
        }
        assertTrace(id);
        assertTrace(id);
        for (boolean revoked : List.of(true, false)) {
            int before = calls.get();
            replies.add(INTERRUPTED);
            var control = new Control(() -> !revoked || calls.get() == before,
                    () -> calls.get() == before ? Duration.ofSeconds(10) : Duration.ZERO);
            try (var session = open()) {
                var stop = assertThrows(Unavailable.class, () -> session.execute(control));
                assertEquals(Delivery.ACCEPTED, stop.delivery());
                assertEquals(!revoked, stop.budgetLimited());
            }
            assertEquals(before + 1, calls.get());
        }
        assertEquals(4, calls.get());
    }

    @Test void reconnectCannotSendAfterTicketRefusalExpiryOrRevocation() {
        var denied = Unavailable.budget(Delivery.ACCEPTED);
        var refusing = new Tickets() {
            @Override public UUID reconnect(boolean accepted) throws Unavailable { throw denied; }
        };
        replies.add(INTERRUPTED);
        try (var session = open()) {
            assertSame(denied, assertThrows(Unavailable.class, () -> session.execute(refusing.control())));
        }
        for (boolean revoked : List.of(true, false)) {
            var tickets = new Tickets() {
                @Override public UUID reconnect(boolean accepted) {
                    reserved++;
                    return second;
                }
            };
            var control = new Control(() -> !revoked || tickets.reserved == 0,
                    () -> tickets.reserved == 0 ? Duration.ofSeconds(10) : Duration.ZERO, tickets);
            replies.add(INTERRUPTED);
            try (var session = open()) {
                var stop = assertThrows(Unavailable.class, () -> session.execute(control));
                assertEquals(1, tickets.reserved);
                assertEquals(Delivery.REJECTED, stop.delivery());
                assertEquals(!revoked, stop.budgetLimited());
            }
        }
        assertEquals(3, calls.get());
    }

    @Test void reconnectCannotReuseAnEarlierToolPostOrRegistration() {
        var first = UUID.randomUUID();
        for (var invalid : List.of(first, owner, new UUID(0, 0))) {
            var tickets = new Tickets() {
                @Override public UUID reconnect(boolean accepted) { return invalid; }
            };
            replies.add(TOOL);
            replies.add(INTERRUPTED);
            try (var session = withTools(first, true, (name, arguments) -> "local-result")) {
                var stop = assertThrows(Unavailable.class, () -> session.execute(tickets.control()));
                assertEquals(Delivery.REJECTED, stop.delivery());
                assertEquals(1, tickets.settled);
                assertEquals(1, tickets.reserved);
            }
        }
        assertEquals(6, calls.get());
    }

    @Test void aFreshReconnectTicketCannotExtendTheOriginalDeadline() {
        var release = new CountDownLatch(1);
        var tickets = new Tickets() {
            @Override public UUID reconnect(boolean accepted) {
                holdReply = release;
                reserved++;
                return second;
            }
        };
        var control = new Control(READY.valid(), () -> Duration.ofSeconds(tickets.reserved == 0 ? 2 : 15), tickets);
        replies.add(INTERRUPTED);
        try (var session = open()) {
            var stop = assertThrows(Unavailable.class, () -> session.execute(control));
            assertEquals(2, calls.get());
            assertEquals(Delivery.UNKNOWN, stop.delivery());
            assertEquals(Unavailable.Issue.DEADLINE, stop.issue());
        } finally {
            release.countDown();
        }
    }

    @Test void toolGrantRequiresAnAuthorizedBudgetAndHonorsTheLastAvailablePost() {
        answer = TOOL;
        var id = UUID.randomUUID();
        ResearchTools.Handler never = (name, arguments) -> fail("no continuation authorized");
        var denied = assertThrows(Unavailable.class, () -> withTools(id, false, never).execute(READY));
        assertEquals(Delivery.REJECTED, denied.delivery());
        assertEquals(0, calls.get());
        var tickets = new Tickets() {
            @Override public int maxRequests() { return 1; }
        };
        var failure = assertThrows(Unavailable.class, () -> withTools(id, false, never).execute(tickets.control()));
        assertTrue(failure.budgetLimited());
        assertEquals(Delivery.ACCEPTED, failure.delivery());
        assertEquals(11, failure.inputTokens());
        assertEquals(5, failure.outputTokens());
        assertEquals(1, calls.get());
        assertEquals(0, tickets.settled);
        assertEquals(0, tickets.reserved);
    }

    @Test void aFailedToolKeepsTheSettledPostWithoutReservingOrSendingAnother(@TempDir Path profile) throws Exception {
        answer = TOOL;
        var budget = new StudioBudget(profile);
        var usage = new Usage(Outcome.COMPLETED, 11, 5);
        for (boolean io : List.of(true, false)) {
            var first = UUID.randomUUID();
            var request = BudgetLog.request(owner, "paper", 5, false, "gpt-6-astra", first);
            var ticket = budget.begin(owner, "paper", 5, false, true, "gpt-6-astra", first);
            try (var meter = new StudioToolPosts(ticket, () -> true, true);
                 var session = withTools(first, true, (_, _) -> {
                     var row = assertDoesNotThrow(() -> BudgetLog.load(profile).receipts().getLast());
                     assertEquals(request, row.request());
                     assertEquals(usage, row.usage());
                     if (io) throw new IOException("PRIVATE_FILE");
                     throw new IllegalArgumentException("PRIVATE_ARGUMENTS");
                 })) {
                var control = meter.control(StudioExecution.Mode.DIRECT);
                var failure = meter.failed(assertThrows(Unavailable.class, () -> session.execute(control)));
                assertEquals(Delivery.ACCEPTED, failure.delivery());
                assertEquals(Unavailable.Issue.TOOL_FAILED, failure.issue());
                assertEquals(11, failure.inputTokens());
                assertEquals(5, failure.outputTokens());
                assertNull(failure.getCause());
                assertEquals(0, failure.getSuppressed().length);
                assertFalse((failure + failure.issue().acceptedGap()).contains("PRIVATE_"));
                assertEquals(0, meter.reconnects());
                assertEquals(List.of(first.toString()), posts.remove().ids());
            }
            var rows = BudgetLog.load(profile).receipts();
            assertEquals(calls.get(), rows.size());
            assertEquals(request, rows.getLast().request());
            assertEquals(usage, rows.getLast().usage());
        }
        assertEquals(2, calls.get());
    }

    @Test void invalidCallsAreRejectedBeforeToolExecutionAndKeepTheirOwnDiagnosis() {
        for (String invalid : List.of(TOOL.replace("\"check\"", "\"PRIVATE_NAME\""),
                TOOL.replace("\"{}\"", "\"PRIVATE_ARGUMENTS\""))) {
            answer = invalid;
            var tickets = new Tickets();
            try (var session = withTools(UUID.randomUUID(), false, (_, _) -> fail("invalid call executed"))) {
                var failure = assertThrows(Unavailable.class, () -> session.execute(tickets.control()));
                assertEquals(Delivery.ACCEPTED, failure.delivery());
                assertEquals(Unavailable.Issue.INVALID_TOOL_CALL, failure.issue());
                assertEquals(0, tickets.settled);
                assertEquals(0, tickets.reserved);
            }
        }
        assertEquals(2, calls.get());
    }

    @Test void continuationRefusalCannotReusePreviouslyAcceptedUsage() {
        for (int code : List.of(400, 500)) {
            var tickets = new Tickets();
            status = 200;
            answer = TOOL;
            try (var session = withTools(UUID.randomUUID(), false, (name, arguments) -> {
                status = code;
                answer = "{}";
                return "local-result";
            })) {
                var failure = assertThrows(Unavailable.class, () -> session.execute(tickets.control()));
                assertEquals(code == 400 ? Delivery.REJECTED : Delivery.UNKNOWN, failure.delivery());
                assertEquals(-1, failure.inputTokens());
                assertEquals(-1, failure.outputTokens());
                assertEquals(1, tickets.settled);
                assertEquals(1, tickets.reserved);
            }
        }
        assertEquals(4, calls.get());
    }

    @Test void admissionRefusedAfterToolIsReportedWithoutSendingAnyContinuation() {
        var stop = Unavailable.budget();
        var tickets = new Tickets() {
            @Override public UUID next() throws Unavailable { throw stop; }
        };
        answer = TOOL;
        try (var session = withTools(UUID.randomUUID(), false, (name, arguments) -> "local-result")) {
            assertSame(stop, assertThrows(Unavailable.class, () -> session.execute(tickets.control())));
            assertEquals(1, tickets.settled);
            assertEquals(1, calls.get());
        }
    }

    @Test void pauseDuringTheFirstEvidenceReadStopsTheRestOfItsBatch() throws Exception {
        var allowed = new AtomicBoolean(true);
        var tickets = new Tickets();
        var tools = ResearchTools.reviewEvidence(Map.of("article.txt", "article"), () -> {
            allowed.set(false);
            return true; // The document itself remains authorized.
        });
        String read = """
                {"type":"function_call","namespace":"research_tools","name":"read_evidence",
                "id":"fc_%1$d","call_id":"call_%1$d","status":"completed",
                "arguments":"{\\"path\\":\\"article.txt\\",\\"offset\\":0,\\"length\\":null}"}
                """;
        answer = """
                data: {"type":"response.completed","sequence_number":0,"response":{"id":"resp_tool","status":"completed",
                "usage":{"input_tokens":11,"output_tokens":5},"output":[%s,%s]}}
                """.formatted(read.formatted(1), read.formatted(2)).replace("\n", "") + "\n\n";
        var request = new Request(UUID.randomUUID(), new Message("Review", "Trees"), "gpt-6-astra", "high",
                true, true, tools, true);
        var control = new Control(READY.valid(), READY.remaining(), tickets, allowed::get);
        try (var session = provider.open(request)) {
            var stopped = assertThrows(Unavailable.class, () -> session.execute(control));
            assertEquals(Delivery.ACCEPTED, stopped.delivery());
        }
        assertEquals(1, calls.get());
        assertEquals(1, tickets.settled);
        assertEquals(0, tickets.reserved);
        // Each tool ID can be consumed only once. The second must still be unused.
        var args = JsonNodeFactory.instance.objectNode().put("path", "article.txt");
        assertThrows(IOException.class, () -> tools.call("call_1", "read_evidence", args));
        assertEquals("article", tools.call("call_2", "read_evidence", args));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void pauseAfterReservationVetoesTheLastDispatchCallback(boolean reconnect) {
        var tickets = new Tickets() {
            @Override public UUID reconnect(boolean accepted) {
                assertTrue(accepted);
                reserved++;
                return second;
            }
        };
        // Both reservations happen after token lookup. Only the new POST is still unsent.
        var control = new Control(READY.valid(), READY.remaining(), tickets, () -> tickets.reserved == 0);
        replies.add(reconnect ? INTERRUPTED : TOOL);
        try (var session = reconnect ? open() : withTools(UUID.randomUUID(), false, (_, _) -> "local-result")) {
            var stopped = assertThrows(Unavailable.class, () -> session.execute(control));
            assertEquals(Delivery.REJECTED, stopped.delivery());
            assertFalse(stopped.budgetLimited());
        }
        assertEquals(1, tickets.reserved);
        assertEquals(reconnect ? 0 : 1, tickets.settled);
        assertEquals(1, calls.get());
    }

    @Test void pauseAfterDispatchAllowsTheAnswerButNoReconnect() throws Exception {
        var tickets = new Tickets() {
            @Override public UUID reconnect(boolean accepted) { return fail("Paused before reconnection"); }
        };
        var control = new Control(READY.valid(), READY.remaining(), tickets, () -> calls.get() == 0);
        try (var session = open()) {
            assertEquals("Answer", session.execute(control).text());
        }
        assertEquals(1, calls.get());
        replies.add(INTERRUPTED);
        var next = new Control(READY.valid(), READY.remaining(), tickets, () -> calls.get() == 1);
        try (var session = open()) {
            var stopped = assertThrows(Unavailable.class, () -> session.execute(next));
            assertEquals(Delivery.ACCEPTED, stopped.delivery());
        }
        assertEquals(2, calls.get());
    }

    @Test void authorizationAndRemainingTimeAreRecheckedBeforeTheNextPost() {
        for (boolean revoked : List.of(true, false)) {
            var tickets = new Tickets();
            var valid = new AtomicBoolean(true);
            var control = new Control(valid::get,
                    () -> tickets.reserved == 0 ? Duration.ofSeconds(10) : Duration.ZERO, tickets);
            answer = TOOL;
            try (var session = withTools(UUID.randomUUID(), false, (name, arguments) -> {
                valid.set(!revoked);
                return "local-result";
            })) {
                var stop = assertThrows(Unavailable.class, () -> session.execute(control));
                assertEquals(Delivery.REJECTED, stop.delivery());
                assertEquals(!revoked, stop.budgetLimited());
                assertEquals(1, tickets.settled);
                assertEquals(revoked ? 0 : 1, tickets.reserved);
            }
        }
        assertEquals(2, calls.get());
    }

    @Test void closingTheSessionDuringAToolCannotSendItsResult() throws Exception {
        var running = new CountDownLatch(1);
        var tickets = new Tickets();
        answer = TOOL;
        try (var session = withTools(UUID.randomUUID(), false, (name, arguments) -> {
            running.countDown();
            new CountDownLatch(1).await(8, TimeUnit.SECONDS);
            return fail("tool was not cancelled");
        }); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var attempt = workers.submit(() -> assertThrows(Unavailable.class, () -> session.execute(tickets.control())));
            assertTrue(running.await(5, TimeUnit.SECONDS));
            session.close();
            assertEquals(Delivery.ACCEPTED, attempt.get(5, TimeUnit.SECONDS).delivery());
            assertEquals(1, tickets.settled);
            assertEquals(0, tickets.reserved);
            assertEquals(1, calls.get());
        }
    }

    @Test void localWorkOutlivesTheFirstTicketAndTheNextPostGetsItsOwnShorterDeadline() {
        var tickets = new Tickets();
        var control = new Control(READY.valid(), () -> tickets.reserved == 0
                ? Duration.ofSeconds(2) : Duration.ofMillis(700), tickets);
        var release = new CountDownLatch(1);
        answer = TOOL;
        try (var session = withTools(UUID.randomUUID(), true, (name, arguments) -> {
            Thread.sleep(2150);
            holdReply = release;
            answer = COMPLETE;
            return "local-result";
        })) {
            var failure = assertThrows(Unavailable.class, () -> session.execute(control));
            assertEquals(Delivery.UNKNOWN, failure.delivery());
            assertEquals(Unavailable.Issue.DEADLINE, failure.issue());
            assertEquals(-1, failure.inputTokens());
            assertEquals(2, calls.get());
        } finally {
            release.countDown();
        }
    }

    private void assertTrace(UUID id) {
        var post = posts.remove();
        assertEquals(List.of(id.toString()), post.ids());
        assertFalse(post.body().contains(id.toString()));
        assertFalse(post.body().contains(owner.toString()));
    }

    @Test void traceComesOnlyFromTheRoundEvenWhenAnEarlierStreamBreaks() throws Exception {
        var first = UUID.nameUUIDFromBytes("first round".getBytes(UTF_8));
        var second = UUID.randomUUID();
        try (var broken = open(first, "Trees\nX-Client-Request-Id: PRIVATE_FAKE");
             var fresh = open(second, "Another question")) {
            answer = """
                    data: {"type":"response.created","response":{"id":"resp_fake","status":"in_progress"}}

                    data: {"type":"response.output_text.delta","delta":"PRIVATE_FRAGMENT"}

                    data: [DONE]

                    """;
            var failure = assertThrows(Unavailable.class, () -> broken.execute(READY));
            assertEquals(Delivery.ACCEPTED, failure.delivery());
            assertFalse(failure.toString().contains(first.toString()));
            assertFalse(failure.toString().contains("PRIVATE"));
            assertTrace(first);
            assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class, () -> broken.execute(READY)).delivery());
            answer = COMPLETE;
            assertEquals("Answer", fresh.execute(READY).text());
            assertTrace(second);
            assertEquals(2, calls.get());
            assertTrue(posts.isEmpty());
        }
    }

    @Test void aMissingPlaceholderOrRegistrationIdCannotBeSentOrSilentlyReplaced() {
        assertThrows(NullPointerException.class, () -> open(null, "PRIVATE"));
        for (UUID id : List.of(new UUID(0, 0), UUID.fromString(owner.toString()))) {
            try (var round = open(id, UUID.randomUUID().toString())) {
                var failure = assertThrows(Unavailable.class, () -> round.execute(READY));
                assertEquals(Delivery.REJECTED, failure.delivery());
                assertFalse(failure.toString().contains(id.toString()));
            }
        }
        assertEquals(0, calls.get());
    }

    @Test void aSingleDispatchRetainsTheSearchPagesAndUsage() throws Exception {
        assertEquals("openai.responses", provider.id());
        assertEquals("Responses", provider.label());
        assertEquals(Set.of(Capability.WEB_SEARCH), provider.capabilities());
        try (var round = open()) {
            assertEquals(0, calls.get());
            assertEquals(new Result("Answer", List.of("https://math.example.test/tree"), 3_000_000_000L, 7),
                    round.execute(READY));
            assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class, () -> round.execute(READY)).delivery());
            assertEquals(1, calls.get());
        }
    }

    @Test void onlyTransientServerErrorsRetryAndTheirFinalDeliveryRemainsUnknown() {
        answer = COMPLETE.replace("web_search_call", "unverified_tool");
        assertEquals(Delivery.ACCEPTED, assertThrows(Unavailable.class, () -> open().execute(READY)).delivery());
        assertEquals(1, calls.get());
        posts.clear();
        answer = "{}";
        status = 500;
        assertEquals(Delivery.UNKNOWN, assertThrows(Unavailable.class, () -> open().execute(READY)).delivery());
        assertEquals(5, posts.size());
        assertEquals(1, posts.stream().distinct().count());
        status = 400;
        assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class, () -> open().execute(READY)).delivery());
        assertEquals(7, calls.get());
    }

    @Test void aRefusedOversizedResearchRequestKeepsItsCauseButNeverReplaysItself() {
        for (int code : List.of(400, 413, 422, 200)) {
            status = code;
            String error = "{\"code\":\"context_length_exceeded\",\"message\":\"PRIVATE\"}";
            answer = code == 200 ? "data: {\"type\":\"response.failed\",\"response\":{\"error\":" + error + "}}\n\n"
                    : "{\"error\":" + error + "}";
            var refused = assertThrows(Unavailable.class, () -> open().execute(READY));
            assertEquals(Delivery.REJECTED, refused.delivery());
            assertEquals(Unavailable.Issue.INPUT_TOO_LONG, refused.issue(), "HTTP " + code);
            assertFalse(refused.getMessage().contains("PRIVATE"));
        }
        assertEquals(4, calls.get());

        status = 400;
        answer = "{\"error\":{\"code\":\"other\",\"message\":\"context_length_exceeded\"}}";
        assertEquals(Unavailable.Issue.UNKNOWN, assertThrows(Unavailable.class, () -> open().execute(READY)).issue());
        status = 200;
        answer = """
                data: {"type":"response.created","response":{"status":"in_progress"}}

                data: {"type":"response.failed","response":{"error":{"code":"context_length_exceeded"}}}

                """;
        var admitted = assertThrows(Unavailable.class, () -> open().execute(READY));
        assertEquals(Delivery.ACCEPTED, admitted.delivery());
        assertNotEquals(Unavailable.Issue.INPUT_TOO_LONG, admitted.issue());
        assertEquals(6, calls.get());
    }

    @Test void throttlingPreservesDeliveryWithoutPausingTheAccountOrRetrying() {
        status = 429;
        answer = "{}";
        var refused = assertThrows(Unavailable.class, () -> open().execute(READY));
        assertTrue(refused.rateLimited());
        assertEquals(Delivery.REJECTED, refused.delivery());
        assertFalse(advisor.usageLimited());
        assertEquals(1, calls.get());

        status = 200;
        answer = """
                data: {"type":"response.created","response":{"status":"in_progress"}}

                data: {"type":"response.failed","response":{"error":{"code":"rate_limit_exceeded","message":"PRIVATE"}}}

                """;
        var admitted = assertThrows(Unavailable.class, () -> open().execute(READY));
        assertTrue(admitted.rateLimited());
        assertEquals(Delivery.ACCEPTED, admitted.delivery());
        assertEquals(-1, admitted.inputTokens());
        assertEquals(-1, admitted.outputTokens());
        assertFalse(admitted.getMessage().contains("PRIVATE"));
        assertFalse(advisor.usageLimited());
        assertEquals(2, calls.get());
    }

    @Test void ambiguousServiceErrorsAndExplicitQuotaStopsStayDistinctFromThrottling() {
        status = 503;
        answer = "{\"error\":{\"code\":\"rate_limit_exceeded\"}}";
        var unresolved = assertThrows(Unavailable.class, () -> open().execute(READY));
        assertEquals(Delivery.UNKNOWN, unresolved.delivery());
        assertFalse(unresolved.rateLimited());
        assertFalse(advisor.usageLimited());
        assertEquals(1, calls.get());

        status = 429;
        answer = "{\"error\":{\"code\":\"subscription_sharing_usage_limit_exceeded\"}}";
        var exhausted = assertThrows(Unavailable.class, () -> open().execute(READY));
        assertEquals(Delivery.REJECTED, exhausted.delivery());
        assertFalse(exhausted.rateLimited());
        assertTrue(advisor.usageLimited());
        assertEquals(2, calls.get());
    }

    private void assertWithheld(String body, long input, long output) {
        answer = body;
        try (var session = open()) {
            var failure = assertThrows(Unavailable.class, () -> session.execute(READY));
            assertEquals(Delivery.ACCEPTED, failure.delivery());
            assertEquals(input, failure.inputTokens());
            assertEquals(output, failure.outputTokens());
            assertNull(failure.getCause());
            assertFalse(failure.getMessage().contains("PRIVATE"));
            assertFalse(failure.getMessage().contains("math.example.test"));
        }
    }

    @Test void completedButUnusableAnswersKeepOnlyThisRequestsCounts() {
        String noPage = COMPLETE.replace("https://math.example.test/tree", "file:///PRIVATE");
        assertWithheld(noPage, 3_000_000_000L, 7);
        assertWithheld(COMPLETE.replace("\"search\"", "\"open_page\"").replace("Answer", "PRIVATE"),
                3_000_000_000L, 7);
        assertWithheld(COMPLETE.replace("Answer", " ").replace("3000000000", "0"), 0, 7);
        // A zero-width space passes String.isBlank() but fails the Advisor's readability check.
        assertWithheld(COMPLETE.replace("Answer", "\u200B").replace("3000000000", "16"), 16, 7);
        assertWithheld(noPage.replace("3000000000", "12").replace("\"usage\":{", "\"usage\":{\"total_tokens\":19,"),
                12, 7);
        assertEquals(5, calls.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {"no-source", "pages-only", "blind", "non-stage", "revoked", "incomplete"})
    @Timeout(60)
    void onlyACompletedWriterDraftReachesTheNextRequiredSearch(String scenario, @TempDir Path home) throws Exception {
        Path rules = Path.of("math_research_public");
        for (String path : new RuleLoader(rules).snapshot(2, RuleLoader.Role.COORDINATOR).paths()) {
            Path copy = home.resolve(rules).resolve(path);
            Files.createDirectories(copy.getParent());
            Files.copy(rules.resolve(path), copy);
        }
        var book = new Notebook(home, home.resolve("profile"));
        var topic = book.topics().add("Trees", "How many edges does a finite tree have?");
        var id = book.startReviewed(topic, "", ResearchRun.UNLIMITED, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, 0, "Trees", "A singleton tree has no edges.");
        var run = book.saveRun(id, ResearchRun.start(id, 2).instruct("journals", "Check the journal scope."));
        var stage = new Stage() {
            @Override public String format(boolean independent) { return "Report the journal candidates."; }
            @Override public Evidence apply(Context context, Answer main, Answer blind) {
                return fail("Missing evidence cannot approve a journal");
            }
        };
        String draft = "JournalCandidateToRecheck";
        boolean pages = scenario.equals("pages-only");
        var event = JsonNodeFactory.instance.objectNode().put("type", "response.completed");
        var response = event.putObject("response").put("status", "completed");
        if (!pages) response.putObject("usage").put("input_tokens", 13).put("output_tokens", 7);
        var output = response.putArray("output");
        var action = output.addObject().put("type", "web_search_call").put("status", "completed").putObject("action");
        if (pages) action.put("type", "open_page").put("url", "https://example.org/page");
        else action.put("type", "search").putArray("sources");
        var item = output.addObject().put("type", "message").put("role", "assistant").put("status", "completed");
        item.putArray("content").addObject().put("type", "output_text").put("text", draft);
        // The server can echo our diagnostic code. Only a locally verified terminal answer may carry a draft.
        if (scenario.equals("incomplete")) item.putObject("incomplete_details").put("reason", "web_search_no_source");
        answer = """
                data: {"type":"response.output_text.delta","delta":"StreamFragment"}

                """ + "data: " + event + "\n\n";
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException, InterruptedException {
                assertTrue(search);
                assertFalse(independent);
                assertEquals(2, step);
                boolean first = calls.get() == 0;
                if (!first) {
                    assertEquals(1, calls.get());
                    status = 400;
                    answer = "{\"error\":{\"code\":\"invalid_request_error\"}}";
                }
                var approved = new AtomicBoolean(true);
                var control = first && scenario.equals("revoked")
                        ? new Control(() -> approved.getAndSet(false), READY.remaining()) : READY;
                var input = new Request(request, message, "gpt-6-astra", "high", true,
                        first && scenario.equals("blind"), null, !first || !scenario.equals("non-stage"));
                try (var session = provider.open(input)) {
                    return session.execute(control).text();
                } catch (Unavailable failure) {
                    if (first) {
                        assertEquals(Delivery.ACCEPTED, failure.delivery());
                        assertEquals(pages ? -1 : 13, failure.inputTokens());
                        assertEquals(pages ? -1 : 7, failure.outputTokens());
                        assertEquals(pages ? Unavailable.Issue.SEARCH_PAGES_ONLY : Unavailable.Issue.NO_SOURCE,
                                failure.issue());
                        assertFalse(failure.toString().contains(draft));
                    }
                    throw failure;
                }
            }
        };
        try (var pilot = new ResearchPilot(book, home, home.resolve("profile"), 1, Map.of(2, stage), ignored -> {})) {
            var stopped = pilot.start(run, 70, Stage.revisionOf(book, id), channel).toCompletableFuture()
                    .get(45, TimeUnit.SECONDS);
            assertEquals(2, stopped.step());
            assertFalse(stopped.history().toString().contains(draft));
        }
        assertEquals(2, posts.size());
        posts.remove();
        var next = new JsonMapper().readTree(posts.remove().body());
        assertEquals("required", next.path("tool_choice").textValue());
        assertFalse(next.path("instructions").asText().contains(draft));
        assertFalse(next.toString().contains("StreamFragment"));
        assertEquals(pages || scenario.equals("no-source"), next.at("/input/0/content").asText().contains(draft));
    }

    @Test void missingContradictoryOrIncompleteReceiptsCannotSupplyUsage() {
        String withheld = COMPLETE.replace("Answer", "");
        String counts = "{\"input_tokens\":3000000000,\"output_tokens\":7}";
        for (String invalid : List.of("null", "{}", "{\"input_tokens\":2}", "{\"output_tokens\":7}",
                counts.replace("3000000000", "-1"), counts.replace("3000000000", "0.5"),
                counts.replace("3000000000", "\"2\""), counts.replace("3000000000", Long.toString(Long.MAX_VALUE)),
                counts.replace("{", "{\"total_tokens\":8,"))) {
            assertWithheld(withheld.replace(counts, invalid), -1, -1);
        }
        assertWithheld(COMPLETE.replace("response.completed", "response.created") + "data: [DONE]\n\n", -1, -1);
        assertEquals(10, calls.get());
    }

    @Test void theFirstVerifiedCompletionFixesTheResultAndUsageEvenIfTheProxyAppendsMoreData() throws Exception {
        answer = COMPLETE + COMPLETE.replace("Answer", "PRIVATE").replace("3000000000", "17");
        try (var session = open()) {
            assertEquals(new Result("Answer", List.of("https://math.example.test/tree"), 3_000_000_000L, 7),
                    session.execute(READY));
        }
        assertEquals(1, calls.get());
    }

    @Test void closingDuringAuthorizationCancelsOnlyThatSessionEvenIfTheCheckConsumesTheInterrupt() throws Exception {
        var reached = new CountDownLatch(1);
        var blocked = new Control(() -> {
            reached.countDown();
            try {
                new CountDownLatch(1).await(5, TimeUnit.SECONDS);
                return fail("close did not interrupt the worker");
            } catch (InterruptedException cancelled) {
                return true;
            }
        }, READY.remaining());
        var first = open();
        try (var workers = Executors.newSingleThreadExecutor()) {
            var attempt = workers.submit(() -> assertThrows(Unavailable.class, () -> first.execute(blocked)));
            assertTrue(reached.await(5, TimeUnit.SECONDS));
            assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class, () -> first.execute(READY)).delivery());
            first.close();
            assertEquals(Delivery.REJECTED, attempt.get().delivery());
            assertEquals(0, calls.get());
            first.close();
            assertEquals(Delivery.REJECTED, assertThrows(Unavailable.class, () -> first.execute(READY)).delivery());
        }
    }

    @Test void aLateCloseAfterSuccessCannotInterruptTheWorkersNextRound() throws Exception {
        var previous = open();
        previous.execute(READY);
        try (var next = open()) {
            var control = new Control(() -> {
                CompletableFuture.runAsync(previous::close).join();
                return !Thread.currentThread().isInterrupted();
            }, READY.remaining());
            assertEquals("Answer", next.execute(control).text());
        }
        assertEquals(2, calls.get());
    }
}
