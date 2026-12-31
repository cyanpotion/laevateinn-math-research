package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewDesk;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ReviewStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Real DIRECT registration, review, budget and cold restore. Only the service is local. */
@Timeout(150)
final class StudioReviewRenewalJourneyTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String CLAIM = "A singleton tree has no edges.";
    private static final String PROOF = "There is no pair of distinct vertices.";
    private static final String NOTE = "独审核对单点树没有可连边的两个不同顶点。";
    @TempDir Path home;
    private Path profile;
    private String id, revision, readerAnswer;
    private UUID owner;
    private final List<UUID> posts = new CopyOnWriteArrayList<>();
    private final List<UUID> rejectedRefreshes = new CopyOnWriteArrayList<>();
    private final List<String> prompts = new CopyOnWriteArrayList<>();

    private static String complete(ObjectNode data) {
        var reply = JSON.createObjectNode().put("status", "COMPLETE").put("summary", "本轮核对已完成。")
                .put("quote", "核对已完成");
        reply.putArray("gaps");
        reply.set("data", data);
        return reply.toString();
    }

    private String review(Notebook book) throws IOException {
        var data = JSON.createObjectNode().put("basis", "R1").put("excerpt", CLAIM).put("review", NOTE)
                .put("noAdvice", true).put("exhausted", true);
        data.putArray("issues");
        var scores = data.putObject("scores");
        for (String row : ReviewDesk.template(book, id, 1, home, profile).lines().toList()) {
            if (row.startsWith("基础·") || row.startsWith("已验证贡献·")) {
                scores.putObject(row.substring(0, row.length() - 1)).put("score", 4.5)
                        .put("at", "单点情形").put("reason", NOTE).put("gap", "无").put("confidence", "高");
            }
        }
        return complete(data);
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            posts.add(UUID.fromString(exchange.getRequestHeaders().getFirst("X-Client-Request-Id")));
            prompts.add(JSON.readTree(exchange.getRequestBody()).at("/input/0/content").asText());
            var event = JSON.createObjectNode().put("type", "response.completed");
            var response = event.putObject("response").put("id", "resp_" + posts.size()).put("status", "completed");
            response.putObject("usage").put("input_tokens", 12).put("output_tokens", 3);
            var output = response.putArray("output");
            String text = readerAnswer;
            if (posts.size() == 1) {
                output.addObject().put("type", "web_search_call").put("status", "completed")
                        .putObject("action").put("type", "search").putArray("sources")
                        .addObject().put("type", "url").put("url", "https://example.test/trees");
            } else {
                var answer = JSON.createObjectNode().put("clear", true).put("excerpt", PROOF)
                        .put("impact", "核对了单顶点情形，结论范围一致。").putNull("replacement");
                answer.putArray("resolutions");
                text = complete(answer);
            }
            output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                    .putArray("content").addObject().put("type", "output_text").put("text", text);
            byte[] body = ("data: " + event + "\n\n").getBytes(UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    private ResearchRun start(int port, ResearchRun stopped, boolean writerOnline, int limit) throws Exception {
        try (var advisor = SyntheticAdvisor.remembered(home, profile, port, account -> {
            if (writerOnline || posts.isEmpty()) return SyntheticAccounts.Refresh.OK;
            rejectedRefreshes.add(account);
            return SyntheticAccounts.Refresh.OFFLINE;
        }); var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            assertTrue(advisor.followPriority());
            var account = StudioConsent.previewAccount(advisor.profiles());
            assertEquals(owner, account.id());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("high"))));
            advisor.select("gpt-6-astra", "high");
            var book = room.notebook;
            ResearchRun checkpoint;
            if (stopped == null) {
                id = book.startReviewed(book.topics().add("Trees", "Count the edges of a singleton."),
                        "", 2, Notebook.Harness.DIRECT).id();
                book.saveDraft(id, 0, "Trees", CLAIM + "\n" + PROOF);
                revision = Stage.revisionOf(book, id);
                checkpoint = book.saveRun(id, ResearchRun.start(id, 5, 2).instruct("boundary", "核对单点树。"));
                readerAnswer = review(book);
            } else {
                assertEquals(owner, room.consent.binding(id));
                assertEquals(revision, Stage.revisionOf(book, id));
                checkpoint = book.run(id).orElseThrow();
                assertEquals(stopped, checkpoint);
            }
            var form = room.budget.template(id);
            var updated = form.replaceFirst("本篇累计请求=(不限|[0-9]+)", "本篇累计请求=" + limit);
            if (!form.equals(updated)) room.budget.save(id, updated);
            try (var channel = new StudioChannel(room, id, profile, 70, 5);
                 var pilot = new ResearchPilot(book, home, profile, 1, Map.of(5, new ReviewStage()), ignored -> {})) {
                assertEquals(StudioExecution.Mode.DIRECT, channel.mode());
                var task = new AtomicReference<CompletionStage<ResearchRun>>();
                channel.previewBudget();
                room.consent.bind(id, account, advisor::profiles, () -> {
                    assertTrue(channel.valid());
                    assertEquals(owner, channel.ownerId());
                    var ready = stopped == null ? checkpoint : book.saveRun(id, checkpoint.recover());
                    task.set(pilot.start(ready, 70, revision, channel));
                });
                assertEquals(owner, room.consent.binding(id));
                assertFalse(room.approval.showing());
                return task.get().toCompletableFuture().get(60, TimeUnit.SECONDS);
            }
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void budgetOrRefreshStopsTheWriterAndTheNextGrantReusesThePaidReview(boolean lastSlot) throws Exception {
        var source = Path.of("math_research_public");
        var rules = new RuleLoader(source);
        var files = new HashSet<>(rules.snapshot(4, RuleLoader.Role.COORDINATOR).paths());
        for (var role : RuleLoader.Role.values()) files.addAll(rules.snapshot(5, role).paths());
        for (String path : files) {
            var copy = home.resolve("math_research_public").resolve(path);
            Files.createDirectories(copy.getParent());
            Files.copy(source.resolve(path), copy);
        }
        profile = home.resolve("profile");
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var seed = SyntheticAccounts.open(profile);
        owner = seed.add("Author");
        seed.login(owner);
        seed.disconnect();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", this::respond);
        server.start();
        try {
            int port = server.getAddress().getPort();
            var stopped = start(port, null, lastSlot, lastSlot ? 1 : 4);
            assertEquals(ResearchRun.Status.BLOCKED, stopped.status(), stopped.gaps()::toString);
            var interrupted = stopped.history().getLast();
            assertEquals(ResearchRun.Action.INTERRUPT, interrupted.action(), stopped.gaps()::toString);
            var calls = interrupted.attempt().calls();
            assertEquals(List.of(calls.independent()), posts);
            if (lastSlot) {
                assertTrue(StudioReview.budgetPause(stopped), stopped.gaps()::toString);
                assertTrue(rejectedRefreshes.isEmpty());
                var paid = BudgetLog.load(profile).receipts();
                assertEquals(1, paid.size());
                assertEquals(Outcome.COMPLETED, paid.getFirst().usage().outcome());
                assertEquals(calls.independent().toString(), paid.getFirst().request().requestId());
                var done = start(port, stopped, true, 2);
                var reviewed = done.history().stream().filter(e -> e.report() != null).findFirst().orElseThrow();
                assertEquals(calls.independent(), reviewed.instructionReceipt().resumedReview());
                assertTrue(reviewed.report().receipts().stream().anyMatch(r -> r.check() == Check.REVIEW
                        && r.source().equals(ResearchRun.automaticReviewer(calls.independent().toString()))));
                assertEquals(List.of(calls.independent(), reviewed.attempt().calls().coordinator()), posts);
                assertTrue(prompts.getLast().contains(NOTE));
                assertEquals(List.of("independent", "coordinator"), BudgetLog.load(profile).receipts().stream()
                        .map(r -> r.request().role()).toList());
                assertEquals(done, new Notebook(home, profile).run(id).orElseThrow());
                return;
            }
            assertEquals(List.of(owner), rejectedRefreshes);
            var paid = BudgetLog.load(profile).receipts();
            assertEquals(List.of(Outcome.COMPLETED, Outcome.REJECTED),
                    paid.stream().map(row -> row.usage().outcome()).toList());
            assertEquals(List.of(calls.independent().toString(), calls.coordinator().toString()),
                    paid.stream().map(row -> row.request().requestId()).toList());
            // A failed refresh after loading the sheet consumes no further research round.
            var declined = start(port, stopped, false, 4);
            assertEquals(ResearchRun.Status.BLOCKED, declined.status());
            assertEquals(ResearchRun.Action.REJECT, declined.history().getLast().action());
            assertEquals(1, stopped.total());
            assertEquals(stopped.total(), declined.total());
            assertEquals(List.of(calls.independent()), posts);
            assertEquals(List.of(owner, owner), rejectedRefreshes);

            var done = start(port, declined, true, 4);
            var receipts = BudgetLog.load(profile).receipts();
            assertEquals(List.of("independent", "coordinator", "coordinator", "coordinator"),
                    receipts.stream().map(r -> r.request().role()).toList());
            assertEquals(List.of(Outcome.COMPLETED, Outcome.REJECTED, Outcome.REJECTED, Outcome.COMPLETED),
                    receipts.stream().map(r -> r.usage().outcome()).toList());
            var rejected = declined.history().getLast();
            assertNotNull(rejected.instructionReceipt());
            assertEquals(calls.independent(), rejected.instructionReceipt().resumedReview());
            assertFalse(rejected.instructionReceipt().answered());
            var reviewed = done.history().stream().filter(e -> e.report() != null).findFirst().orElseThrow();
            var writer = reviewed.attempt().calls().coordinator();
            assertEquals(rejected.attempt().calls().coordinator().toString(), receipts.get(2).request().requestId());
            assertEquals(writer.toString(), receipts.getLast().request().requestId());
            assertEquals(List.of(calls.independent(), writer), posts);
            assertEquals(2, done.total());
            assertTrue(prompts.getLast().contains(NOTE));
            assertEquals(calls.independent(), reviewed.instructionReceipt().resumedReview());
            assertTrue(reviewed.report().receipts().stream().anyMatch(r -> r.check() == Check.REVIEW));
            assertEquals(done, new Notebook(home, profile).run(id).orElseThrow());
        } finally {
            server.stop(0);
        }
    }
}
