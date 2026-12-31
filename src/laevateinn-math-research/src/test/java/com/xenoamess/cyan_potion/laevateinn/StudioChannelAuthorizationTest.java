package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ReviewCheckpoint;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Limits;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Receipt;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(40)
final class StudioChannelAuthorizationTest {
    private static final String PAPER = "trees";
    private final AtomicInteger requests = new AtomicInteger();
    private HttpServer server;
    private Path profile;
    private volatile UUID owner;
    private ResearchSession room;
    private StudioChannel channel;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        profile = home.resolve("profile");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> reply(exchange, """
                {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                "supported_reasoning_levels":["xhigh"]},{"slug":"chosen","display_name":"Synthetic Codex",
                "visibility":"list","supported_reasoning_levels":["high"]}]}
                """));
        server.createContext("/v1/responses", exchange -> {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            SyntheticAccounts.open(profile).markUsageLimited(owner);
            reply(exchange, """
                    data: {"type":"response.completed","response":{"status":"completed","usage":{"input_tokens":13,"output_tokens":5},"output":[{"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"Late answer"}]}]}}

                    """);
        });
        server.start();
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        owner = advisor.addAccount("合成测试");
        advisor.login(owner);
        advisor.selectAccount(owner);
        channel = new StudioChannel(room, PAPER, profile, 70, 4);
        assertTrue(channel.valid());
    }

    @Test void aSavedReviewRequiresASettledBudgetRecordAndAnActiveMatchingDelegation() throws Exception {
        var request = UUID.randomUUID();
        var sheet = new ReviewCheckpoint.Sheet(request, "verified", List.of("https://example.org/source"),
                Instant.EPOCH, Instant.EPOCH.plusSeconds(1));
        String basis = "a".repeat(64);
        assertThrows(IOException.class, () -> channel.saveReview(basis, sheet));
        var choice = room.models.snapshot(room, PAPER, 4).choice(5);
        try (var ticket = room.budget.begin(owner, PAPER, 5, true, choice.slug(), request)) {
            ticket.finish(Outcome.COMPLETED);
        }
        channel.saveReview(basis, sheet);
        assertTrue(channel.loadReview("b".repeat(64), request).isEmpty());
        channel.close();
        assertThrows(IOException.class, () -> channel.loadReview(basis, request));
        try (var resumed = new StudioChannel(room, PAPER, profile, 70, 5)) {
            assertEquals(sheet, resumed.loadReview(basis, request).orElseThrow());
            resumed.clearReview(basis, request);
            assertTrue(resumed.loadReview(basis, request).isEmpty());
        }
        assertEquals(0, requests.get());
        assertEquals(1, BudgetLog.load(profile).receipts().size());
    }

    @Test void blindCitationResumeNeedsTheActualStepSixReaderAndANewValidGrant() throws Exception {
        var request = UUID.randomUUID();
        var sheet = new ReviewCheckpoint.Sheet(request, "blind", List.of("https://example.org/source"),
                Instant.EPOCH, Instant.EPOCH.plusSeconds(1));
        String basis = "a".repeat(64);
        assertTrue(channel.description().contains("完整盲核表与检索记录暂存本机"));
        assertThrows(IOException.class, () -> channel.saveReview(6, basis, sheet));
        var choice = room.models.snapshot(room, PAPER, 4).choice(6);
        try (var ticket = room.budget.begin(owner, PAPER, 6, true, choice.slug(), request)) {
            ticket.finish(Outcome.COMPLETED);
        }
        assertThrows(IOException.class, () -> channel.saveReview(5, basis, sheet));
        channel.saveReview(6, basis, sheet);
        channel.close();
        assertThrows(IOException.class, () -> channel.loadReview(6, basis, request));
        try (var resumed = new StudioChannel(room, PAPER, profile, 70, 6)) {
            assertEquals(sheet, resumed.loadReview(6, basis, request).orElseThrow());
            assertTrue(resumed.loadReview(5, basis, request).isEmpty());
            resumed.clearReview(6, basis, request);
            assertTrue(resumed.loadReview(6, basis, request).isEmpty());
        }
        assertEquals(0, requests.get());
        assertEquals(1, BudgetLog.load(profile).receipts().size());
    }

    @AfterEach void close() {
        if (channel != null) channel.close();
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private static void reply(HttpExchange exchange, String payload) throws IOException {
        try (exchange) {
            byte[] bytes = payload.getBytes(UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private ResearchPilot.Delivery refused() {
        return assertThrows(ResearchPilot.Unavailable.class, () -> channel.sendObserved(UUID.randomUUID(),
                new Message("Test instructions", "Count leaves."), false, false, 4)).delivery();
    }

    @Test void changingPreferencesDuringReviewKeepsTheReplyAndOnlyAffectsTheNextRound() throws Exception {
        server.removeContext("/v1/responses");
        var seen = new java.util.concurrent.CopyOnWriteArrayList<String>();
        server.createContext("/v1/responses", exchange -> {
            var body = new com.fasterxml.jackson.databind.ObjectMapper().readTree(exchange.getRequestBody());
            seen.add(body.path("model").asText() + "/" + body.at("/reasoning/effort").asText());
            if (seen.size() == 1) room.advisor.select("chosen", "high");
            reply(exchange, """
                    data: {"type":"response.completed","response":{"status":"completed","usage":{"input_tokens":13,"output_tokens":5},"output":[{"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"checked"}]}]}}

                    """);
        });
        var message = new Message("Synthetic role", "Check trees");
        channel.beginRound();
        assertEquals("checked", channel.send(UUID.randomUUID(), message, false, true, 5));
        assertTrue(channel.valid());
        assertEquals("gpt-6-astra\0xhigh", channel.reviewModel(5));
        assertEquals("checked", channel.send(UUID.randomUUID(), message, false, false, 5));
        channel.beginRound();
        assertEquals("chosen\0high", channel.reviewModel(5));
        assertEquals("checked", channel.send(UUID.randomUUID(), message, false, false, 5));
        assertEquals(List.of("gpt-6-astra/xhigh", "gpt-6-astra/xhigh", "chosen/high"), seen);
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(3, receipts.size());
        assertTrue(receipts.stream().allMatch(r -> r.usage().equals(new Usage(Outcome.COMPLETED, 13, 5))));

        SyntheticAccounts.open(profile).markUsageLimited(owner);
        assertFalse(channel.valid());
        room.advisor.resumeRegistration(owner);
        assertFalse(channel.valid());
        assertThrows(IOException.class, channel::beginRound);
        assertEquals(ResearchPilot.Delivery.REJECTED, refused());
        assertEquals(3, BudgetLog.load(profile).receipts().size());
    }

    @Test void dispatchMarkerIdentifiesOnlyTheFirstAdmittedRequestOfEachRound() throws Exception {
        server.removeContext("/v1/responses");
        server.createContext("/v1/responses", exchange -> {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            reply(exchange, """
                    data: {"type":"response.completed","response":{"status":"completed","usage":{"input_tokens":13,"output_tokens":5},"output":[{"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"done"}]}]}}

                    """);
        });
        var markers = new java.util.ArrayList<Map.Entry<UUID, Boolean>>();
        channel.onDeskDispatch((id, independent) -> markers.add(Map.entry(id, independent)));
        var message = new Message("Synthetic role", "Check trees");
        var first = UUID.randomUUID();
        var next = UUID.randomUUID();
        channel.bindContinuation(() -> false);
        assertEquals(ResearchPilot.Delivery.REJECTED, refused());
        assertTrue(markers.isEmpty());
        channel.bindContinuation(() -> true);
        channel.sendObserved(first, message, false, true, 5);
        channel.sendObserved(UUID.randomUUID(), message, false, false, 5);
        channel.bindContinuation(() -> true);
        channel.sendObserved(next, message, false, false, 4);
        assertEquals(List.of(Map.entry(first, true), Map.entry(next, false)), markers);
        assertEquals(3, requests.get());
    }

    @ParameterizedTest
    @CsvSource({"true,true", "false,true", "true,false"})
    void publicationMetadataRequiresTheReservedCitationCoordinatorAndCannotReplaceSearch(
            boolean reserved, boolean hasWebPage) throws Exception {
        server.removeContext("/v1/responses");
        var sent = new AtomicReference<com.fasterxml.jackson.databind.JsonNode>();
        server.createContext("/v1/responses", exchange -> {
            requests.incrementAndGet();
            sent.set(new com.fasterxml.jackson.databind.ObjectMapper().readTree(exchange.getRequestBody()));
            var source = hasWebPage ? """
                    {"type":"web_search_call","status":"completed","action":{"type":"search","sources":[{"type":"url","url":"https://example.org/version"}]}},
                    """.strip() : "";
            reply(exchange, """
                    data: {"type":"response.completed","response":{"id":"resp_citation","status":"completed","usage":{"input_tokens":13,"output_tokens":5,"total_tokens":18},"output":[%s{"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"done"}]}]}}

                    """.formatted(source));
        });
        var book = room.notebook;
        var id = book.startReviewed(book.topics().add("Trees", "Count edges."), "", 10, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, 0, "Trees", "A singleton tree has no edges.");
        var revision = Stage.revisionOf(book, id);
        var calls = ResearchRun.CallIds.random();
        var policy = new RuleLoader(Path.of("math_research_public")).snapshot(6, RuleLoader.Role.COORDINATOR).digest();
        book.saveRun(id, ResearchRun.start(id, 6, 10).dispatch(revision, policy, calls));
        try (var fresh = new StudioChannel(room, id, profile, 70, 6)) {
            assertTrue(fresh.description().contains("引用核验时，主笔可向 Crossref"));
            var request = reserved ? calls.coordinator() : UUID.randomUUID();
            var msg = new Message("Check citations.", "Examine this reference.");
            if (hasWebPage) {
                var result = fresh.coordinate(request, msg, true, 6, revision, false);
                assertEquals(List.of("https://example.org/version"), result.searchSources());
            } else {
                var stopped = assertThrows(ResearchPilot.Unavailable.class,
                        () -> fresh.coordinate(request, msg, true, 6, revision, false));
                assertEquals(ResearchPilot.Unavailable.Issue.SEARCH_UNVERIFIED, stopped.issue());
            }
            assertEquals(1, requests.get());
            assertEquals(reserved, sent.get().path("tools").toString().contains("publication_updates"));
            assertEquals(reserved, sent.get().path("instructions").asText().contains("仍须使用 web_search"));
            assertEquals(reserved, sent.get().path("instructions").asText().contains("检索同刊通知"));
            // The transport returned a billable answer even when its evidence was rejected.
            assertEquals(new Usage(Outcome.COMPLETED, 13, 5), BudgetLog.load(profile).receipts().getLast().usage());
        }
    }

    @ParameterizedTest
    @CsvSource({"5,false", "5,true", "6,false", "6,true"})
    void coordinatorReviewOffersPublicSearchWithoutRequiringIt(int step, boolean lookedUp) throws Exception {
        server.removeContext("/v1/responses");
        var sent = new AtomicReference<com.fasterxml.jackson.databind.JsonNode>();
        server.createContext("/v1/responses", exchange -> {
            requests.incrementAndGet();
            sent.set(new com.fasterxml.jackson.databind.ObjectMapper().readTree(exchange.getRequestBody()));
            var source = lookedUp ? """
                    {"type":"web_search_call","status":"completed","action":{"type":"search","sources":[{"type":"url","url":"https://example.org/proof?q=test"}]}},
                    """.strip() : "";
            reply(exchange, """
                    data: {"type":"response.completed","response":{"id":"resp_review","status":"completed","usage":{"input_tokens":13,"output_tokens":5,"total_tokens":18},"output":[%s{"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"done"}]}]}}

                    """.formatted(source));
        });
        var book = room.notebook;
        var id = book.startReviewed(book.topics().add("Trees", "Count edges."), "", 10, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, 0, "Trees", "A singleton tree has no edges.");
        try (var fresh = new StudioChannel(room, id, profile, 70, step)) {
            assertTrue(fresh.description().contains("Crossref"));
            var result = fresh.coordinateReview(UUID.randomUUID(), new Message("Check.", "Examine the boundary."),
                    false, step, Stage.revisionOf(book, id), null);
            assertEquals("done", result.text());
            assertEquals(lookedUp ? List.of("https://example.org/proof") : List.of(), result.searchSources());
            assertEquals(1, requests.get());
            assertFalse(sent.get().has("tool_choice"));
            assertEquals("web_search", sent.get().at("/tools/0/type").asText());
            assertEquals("research_tools", sent.get().at("/tools/1/name").asText());
            assertTrue(sent.get().required("instructions").asText().contains("按需使用 web_search"));
            // No approved frozen materials on this call.
            assertFalse(sent.get().path("tools").toString().contains("publication_updates"));
            assertEquals(Outcome.COMPLETED, BudgetLog.load(profile).receipts().getLast().usage().outcome());
        }
    }

    @ParameterizedTest
    @CsvSource({"4,true", "4,false", "6,false"})
    void largeCoordinatorRequestCanBeReassembledFromUnicodeOffsets(int step, boolean proofFiles) throws Exception {
        var book = room.notebook;
        var card = book.topics().add("Trees", "Count the edges of a tree.");
        var id = book.startReviewed(card, "", 10, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, 0, "Trees", "A singleton tree has no edges.");
        String revision = Stage.revisionOf(book, id);
        var text = new StringBuilder("Trees");
        for (int i = 1; i <= 10_001; i++) text.append("\nL").append(i).append("\t𝔸 ≥ 0");
        String original = text.append("\nEnd of approved material.").toString();
        var reader = new ResearchProvider() {
            @Override public String id() { return "reader"; }
            @Override public String label() { return "Local reader"; }
            @Override public Set<Capability> capabilities() { return Set.of(Capability.WEB_SEARCH); }

            @Override public Session open(Request request) {
                return new Session() {
                    @Override public Result execute(Control control) throws IOException, InterruptedException {
                        control.check();
                        String page = request.message().input();
                        assertFalse(page.contains("L10001"));
                        assertTrue(request.message().instructions().contains("request.txt"));
                        assertTrue(request.message().instructions().contains("offset"));
                        assertTrue(request.message().instructions().contains("旧轮次记录按需查阅"));
                        assertFalse(request.message().instructions().contains("未读完时填 INCOMPLETE"));
                        assertEquals(step == 6, request.search());
                        assertTrue(request.tools().proofInventory());
                        var complete = new StringBuilder();
                        var marker = Pattern.compile("\n\\[next offset=(\\d+)]\\z");
                        int offset = 0;
                        for (;;) {
                            var next = marker.matcher(page);
                            if (!next.find()) break;
                            complete.append(page, 0, next.start());
                            int after = Integer.parseInt(next.group(1));
                            assertTrue(after > offset);
                            assertEquals(offset + page.codePointCount(0, next.start()), after);
                            offset = after;
                            control.posts().beforeTool(8, 3);
                            var args = JsonNodeFactory.instance.objectNode().put("path", "request.txt")
                                    .put("offset", offset).putNull("length");
                            page = request.tools().call("page-" + offset, "read_file", args);
                            control.posts().next();
                            control.check();
                        }
                        assertEquals(original, complete.append(page).toString());
                        var links = request.search() ? List.of("https://example.test") : List.<String>of();
                        return new Result("checked", links, 10, 4);
                    }
                    @Override public void close() { }
                };
            }
        };
        try (var fresh = new StudioChannel(room, id, profile, 70, step, new ResearchRoutes(List.of(reader)))) {
            var response = fresh.coordinate(UUID.randomUUID(), new Message("Read the full manuscript.", original),
                    step == 6, step, revision, proofFiles);
            assertEquals("checked", response.text());
            assertEquals(proofFiles, response.sources() != null);
            assertEquals(0, requests.get());
        }
    }

    @Test void pagedProofStartsWithTheCorrectionWhileTheEarlierReportRemainsReadable() throws Exception {
        var book = room.notebook;
        var id = book.startReviewed(book.topics().add("Trees", "Count trees."), "", 10, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, 0, "Trees", "A singleton tree has no edges.");
        String revision = Stage.revisionOf(book, id);
        String old = "初算 6144，转录待核实";
        String correction = "重新枚举后校正为 6656。";
        String next = "下一步补齐一般证明。";
        String assignment = "玩家补充指令：核对总数。\n" + "𝔽".repeat(11_900);
        var reader = new ResearchProvider() {
            @Override public String id() { return "proof-reader"; }
            @Override public String label() { return "Local proof reader"; }
            @Override public Set<Capability> capabilities() { return Set.of(); }
            @Override public Session open(Request request) {
                return new Session() {
                    @Override public Result execute(Control control) throws IOException, InterruptedException {
                        control.check();
                        String page = request.message().input();
                        assertTrue(page.startsWith(assignment));
                        assertFalse(page.contains(old));
                        assertTrue(page.contains(correction));
                        assertTrue(page.endsWith(next));
                        assertTrue(request.message().instructions().contains("过去的执行记录不能证明本轮已通过"));
                        var offset = Pattern.compile("完整历史从 request.txt offset=(\\d+)").matcher(page);
                        assertTrue(offset.find());
                        var args = JsonNodeFactory.instance.objectNode().put("path", "request.txt")
                                .put("offset", Integer.parseInt(offset.group(1))).putNull("length");
                        control.posts().beforeTool(8, 3);
                        String history = request.tools().call("history", "read_file", args);
                        control.posts().next();
                        control.check();
                        assertTrue(history.startsWith("第 4 步 · 第 1 轮"));
                        assertTrue(history.contains(old));
                        assertTrue(history.indexOf(correction) > history.indexOf(old));
                        return new Result("checked", List.of(), 10, 4);
                    }
                    @Override public void close() { }
                };
            }
        };
        try (var fresh = new StudioChannel(room, id, profile, 70, 4, new ResearchRoutes(List.of(reader)))) {
            fresh.remember(4, UUID.randomUUID(), revision, old, "诊断𝔸".repeat(400));
            fresh.remember(4, UUID.randomUUID(), revision, correction, next);
            String original = assignment + "\n" + fresh.priorContext(4).text();
            var response = fresh.coordinate(UUID.randomUUID(), new Message("核对本版", original),
                    false, 4, revision, true);
            assertEquals("checked", response.text());
            assertEquals(0, requests.get());
        }
    }

    @Test void approvedLegacyPrefixBecomesAnEditableDraftButNeverReplacesNewerWork() throws Exception {
        Path home = profile.getParent();
        var rules = Files.createDirectories(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"4":["proof.md"]}}
                """);
        Files.writeString(rules.resolve("proof.md"), "Check every result.");
        var book = room.notebook;
        var card = book.topics().add("Identities", "Two identities.");
        var id = book.startReviewed(card, "", 10, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, 0, "Identities", "Claim A.\nClaim B.");
        var rows = List.of(
                new ClaimDesk.Row("V1C1", List.of(1), "Claim A.", "无", "正文第 1 行", "Example.a"),
                new ClaimDesk.Row("V1C2", List.of(2), "Claim B.", "无", "正文第 2 行", "Example.b"));
        ClaimDesk.propose(book, id, 1, profile, rows);
        var revision = Stage.revisionOf(book, id);
        String policy = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        var first = ResearchRun.start(id, 4, 10).dispatch(revision, policy);
        var report = new StepReport(revision, "仍未完成", StepReport.Meaning.INCOMPLETE, "未完成",
                List.of("待续"), List.of());
        var run = first.finish(first.pending().id(), report).dispatch(revision, policy);
        book.saveRun(id, run);
        var ctx = new Stage.Context(book, home, profile, run, 1, 70, revision);
        var stage = new ProofStage();
        var match = Pattern.compile("清单码 ([0-9a-f]{16})，start=1").matcher(stage.context(ctx));
        assertTrue(match.find());
        var data = JsonNodeFactory.instance.objectNode();
        data.putArray("claims");
        data.putObject("proofBatch").put("key", match.group(1)).put("start", 1).putArray("items")
                .addObject().put("statement", ": (1 : Nat) = 1").put("proof", "rfl");
        assertTrue(stage.apply(ctx, new Stage.Answer(data, "partial", false), null)
                .gaps().getFirst().contains("暂存 1 项"));
        var ready = book.saveRun(id, run.finish(run.pending().id(), report));
        var scratch = new ProofScratch(profile, id, revision, owner.toString(), StudioExecution.Mode.DIRECT.name());
        var reader = new ResearchProvider() {
            @Override public String id() { return "reader"; }
            @Override public String label() { return "Local proof reader"; }
            @Override public Set<Capability> capabilities() { return Set.of(Capability.WEB_SEARCH); }
            @Override public Session open(Request request) {
                return new Session() {
                    @Override public Result execute(Control control) throws IOException, InterruptedException {
                        String path = "lean/Solution.lean";
                        var args = JsonNodeFactory.instance.objectNode().put("path", path).put("offset", 0).putNull("length");
                        var solution = request.tools().call("read", "read_file", args);
                        assertTrue(solution.contains("Example.a") && solution.contains("rfl"));
                        assertFalse(solution.contains("Example.b"));
                        assertTrue(request.message().instructions().contains("旧稿未验证"));
                        var edit = JsonNodeFactory.instance.objectNode().put("path", path)
                                .put("content", solution + "\n-- Continue from here\n");
                        request.tools().call("edit", "write_file", edit);
                        return new Result("draft", List.of(), 10, 4);
                    }
                    @Override public void close() { }
                };
            }
        };
        try (var fresh = new StudioChannel(room, id, profile, 70, 4, new ResearchRoutes(List.of(reader)))) {
            room.openQueued(id);
            var consent = room.authorizationText(ready, 70, fresh);
            assertTrue(consent.contains("lean/Challenge.lean") && consent.contains("lean/Solution.lean"));
            assertTrue(consent.contains("Example.a") && consent.contains("尚未验证"));
            assertTrue(scratch.load().isEmpty());
            assertEquals(consent, room.authorizationText(ready, 70, fresh));
            book.saveRun(id, ready.dispatch(revision, policy));
            var answer = fresh.coordinate(UUID.randomUUID(), new Message("Review the proof.", "Both claims"),
                    false, 4, revision, true);
            assertTrue(answer.sources().solution().contains("Continue from here"));
            assertEquals(answer.sources().solution(), scratch.load().orElseThrow().solution());
            assertEquals("", fresh.previewPriorProof(home, revision));
            assertTrue(ClaimDesk.reviewed(book, id, 1, home).isEmpty());
            assertTrue(book.store().readEvidence(id, "lean/Solution.lean").isEmpty());
            assertEquals(0, requests.get());
        }
    }

    @Test void switchingBackToTheSameRulesCannotRestoreAnOldDelegation() throws Exception {
        var selection = new RuleSelection(profile.getParent(), profile);
        selection.choosePrivate(Files.createDirectory(profile.resolveSibling("local-rules")));
        selection.useBundled();
        assertFalse(channel.valid());
        assertEquals(ResearchPilot.Delivery.REJECTED, refused());
        assertEquals(0, requests.get());
        assertTrue(BudgetLog.load(profile).receipts().isEmpty());
        try (var fresh = new StudioChannel(room, PAPER, profile, 70, 4)) {
            assertTrue(fresh.valid());
        }
    }

    @Test void aUsageStopInAnotherWindowInvalidatesAnOutstandingQueueApproval() throws Exception {
        SyntheticAccounts.open(profile).markUsageLimited(owner);
        assertFalse(channel.validWithGoal(70));
        assertTrue(room.advisor.usageLimited());
    }

    @Test void anExternalStopBeforeDispatchDoesNotReserveABudgetTicket() throws Exception {
        SyntheticAccounts.open(profile).markUsageLimited(owner);
        assertEquals(ResearchPilot.Delivery.REJECTED, refused());
        assertEquals(0, requests.get());
        assertTrue(BudgetLog.load(profile).receipts().isEmpty());
    }

    @Test void aStopDuringDeliveryKeepsActualUsageButWithholdsTheReply() throws Exception {
        assertEquals(ResearchPilot.Delivery.ACCEPTED, refused());
        assertEquals(1, requests.get());
        assertTrue(room.advisor.usageLimited());
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(1, receipts.size());
        assertEquals(new Usage(Outcome.COMPLETED, 13, 5), receipts.getFirst().usage());
    }

    @ParameterizedTest
    @CsvSource({"completed,6,COMPLETED,4,2", "completed,7,FAILED,-1,-1", "failed,6,FAILED,-1,-1"})
    void codexStopAtReleaseKeepsOnlyVerifiedFinalUsage(String status, int total,
                                                       Outcome outcome, long input, long output) throws Exception {
        var accounts = SyntheticAccounts.restore(profile, ignored -> SyntheticAccounts.Refresh.OK);
        accounts.select(owner);
        var codex = new SyntheticCodexCheck();
        String counts = """
                {"inputTokens":4,"outputTokens":2,"cachedInputTokens":0,"reasoningOutputTokens":1,"totalTokens":%d}"""
                .formatted(total);
        codex.events = """
                {"method":"thread/tokenUsage/updated","params":{"threadId":"T","turnId":"A","tokenUsage":{"total":%s,"last":%s}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"PRIVATE_PROPOSAL"}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"%s","items":[]}}}
                """.formatted(counts, counts, status);
        // The sibling request reports the stop after this turn completed, before its final grant check.
        codex.released = () -> assertTrue(assertDoesNotThrow(() -> accounts.markUsageLimited(owner)));
        var provider = new CodexResearchProvider(request -> codex.bind(accounts, owner, profile.resolve("unused"),
                profile.resolve("turns"), request.id(), room.notebook.rules(), request.model(), request.effort(),
                ignored -> {}), room.network);
        channel.close();
        room.advisor.select("chosen", "high");
        channel = new StudioChannel(room, PAPER, profile, 70, 4, new ResearchRoutes(List.of(provider)));
        var failure = assertThrows(ResearchPilot.Unavailable.class, () -> channel.sendObserved(UUID.randomUUID(),
                new Message("Test instructions", "Count leaves."), false, false, 4));
        assertEquals(ResearchPilot.Delivery.ACCEPTED, failure.delivery());
        assertNull(failure.getCause());
        assertFalse(failure.getMessage().contains("PRIVATE_PROPOSAL"));
        assertTrue(room.advisor.refreshUsagePause());
        assertEquals(ResearchPilot.Delivery.REJECTED, refused());
        assertEquals(0, requests.get());
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(1, receipts.size());
        assertEquals(new Usage(outcome, input, output), receipts.getFirst().usage());
    }

    @Test void oneNanosecondLeftAtReservationDoesNotStartATransport() throws Exception {
        var minute = Duration.ofMinutes(1);
        var prior = BudgetLog.request(owner, PAPER, 4, false, "gpt-6-astra", UUID.randomUUID());
        var used = new Receipt(prior, Instant.EPOCH, Instant.EPOCH.plus(minute).minusNanos(1),
                new Usage(Outcome.COMPLETED, 10, 4));
        new BudgetLog(UUID.randomUUID(), new Limits(1, 10, minute), Map.of(), List.of(used))
                .replace(profile, BudgetLog.load(profile));
        assertEquals(ResearchPilot.Delivery.REJECTED, refused());
        assertEquals(0, requests.get());
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(2, receipts.size());
        assertEquals(Outcome.REJECTED, receipts.getLast().usage().outcome());
    }
}
