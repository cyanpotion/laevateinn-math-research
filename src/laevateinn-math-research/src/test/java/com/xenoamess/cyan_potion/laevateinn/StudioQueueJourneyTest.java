package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleHistory;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Single-click desktop queue starts, local paper history and the real scheduler against a loopback subscription. */
@Timeout(100)
final class StudioQueueJourneyTest {
    private static final String FIRST = "How many leaves can a binary tree of height seven have?";
    private static final String SECOND = "Which polygons tile the plane by translations?";
    private static final String INCOMPLETE = """
            {"status":"INCOMPLETE","summary":"尚未核对原始定理。","quote":"尚未核对原始定理。",
            "gaps":["需要核对原文"],"data":{}}
            """;

    private record Call(String token, JsonNode body, CountDownLatch release) {}

    @TempDir Path home;
    private final ExecutorService requests = Executors.newVirtualThreadPerTaskExecutor();
    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private Path profile;
    private HttpServer server;
    private ResearchSession room;
    private UUID owner;

    @BeforeEach void queueTwoLocalCards() throws Exception {
        profile = home.resolve("player");
        StudioUsageNotice.remember(profile);
        StudioSchedule.INITIAL.save(profile, new StudioSchedule(1, 1).template());
        Path rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        Files.writeString(rules.resolve("opening.md"), "Check the synthetic opening conditions.");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        // Independent handlers expose accidental parallel sends even while the first response is held.
        server.setExecutor(requests);
        server.createContext("/v1/models", exchange -> reply(exchange, """
                {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                "supported_reasoning_levels":["xhigh","high"]}]}
                """));
        server.createContext("/v1/responses", this::respond);
        server.start();
        openRoom();
        assertEquals(new StudioSchedule(1, 1), room.schedule);
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        press("pool");
        add("Binary tree leaves", FIRST);
        press("queue_add");
        assertEquals(1, room.state().path("poolQueueSize").asInt());
        add("Polygon tilings", SECOND);
        press("queue_open");
        press("queue_add_all");
        assertEquals(2, room.state().path("poolQueueSize").asInt());
        assertFalse(active());
        assertTrue(calls.isEmpty());
        assertTrue(room.notebook.store().list().isEmpty());
    }

    private void openRoom() throws Exception {
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        if (owner == null) owner = advisor.addAccount("合成队列账号");
        advisor.login(owner);
        advisor.selectAccount(owner);
        room = new ResearchSession(home, profile, true, advisor);
        room.editor = (title, text, accept) -> fail("Unexpected prompt " + title);
        assertEquals(StudioSchedule.load(profile), room.schedule);
    }

    @AfterEach void close() {
        calls.forEach(call -> call.release().countDown());
        if (room != null) room.close();
        if (server != null) server.stop(0);
        requests.shutdownNow();
    }

    private static void reply(HttpExchange exchange, String payload) throws IOException {
        try (exchange) {
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private void respond(HttpExchange exchange) throws IOException {
        var call = new Call(exchange.getRequestHeaders().getFirst("Authorization"),
                JSON.readTree(exchange.getRequestBody()), new CountDownLatch(1));
        calls.add(call);
        try {
            if (!call.release().await(45, TimeUnit.SECONDS)) throw new IOException("No test release");
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IOException(stopped);
        }
        var event = JSON.createObjectNode().put("type", "response.completed");
        var output = event.putObject("response").put("status", "completed").putArray("output");
        event.withObject("/response/usage").put("input_tokens", 112).put("output_tokens", 21);
        output.addObject().put("type", "web_search_call").put("status", "completed")
                .putObject("action").put("type", "search").putArray("sources")
                .addObject().put("type", "url").put("url", "https://math.example.test/reference");
        output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                .putArray("content").addObject().put("type", "output_text").put("text", INCOMPLETE);
        reply(exchange, "data: " + event + "\n\n");
    }

    private void press(String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private void add(String title, String question) {
        assertTrue(room.execute("add_topic", JSON.createObjectNode().put("title", title).put("question", question))
                .path("ok").asBoolean());
    }

    private ObjectNode startButton() {
        return nativeButton("queue_start");
    }

    private ObjectNode nativeButton(String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").textValue())).findFirst().orElseThrow();
        assertTrue(button.path("nativeOnly").asBoolean());
        return JSON.createObjectNode().put("x", button.get("x").intValue()).put("y", button.get("y").intValue());
    }

    private void start() {
        assertTrue(room.input("ui_click", startButton()).path("ok").asBoolean(), () -> room.message);
        assertFalse(room.approval.showing());
        assertTrue(active(), () -> room.message);
    }

    private boolean active() {
        var value = room.state().path("poolQueueActive");
        assertTrue(value.isBoolean());
        return value.booleanValue();
    }

    private void await(BooleanSupplier done) throws InterruptedException {
        await(1, done);
    }

    private void await(int authorized, BooleanSupplier done) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        do {
            room.tick();
            assertTrue(room.delegatedPapers() <= authorized, "Too many papers were delegated");
            assertTrue(room.runningPapers() <= authorized);
            assertTrue(calls.size() <= 2);
            if (done.getAsBoolean()) return;
            Thread.sleep(15);
        } while (System.nanoTime() < until);
        fail("Queue did not settle. Calls " + calls.size() + ", delegated " + room.delegatedPapers()
                + ", message " + room.message);
    }

    private String pending(int index, String question, String other) throws Exception {
        await(() -> calls.size() > index);
        room.tick();
        assertEquals(index + 1, calls.size());
        assertEquals(1, room.delegatedPapers());
        assertEquals(index + 1, room.notebook.store().list().size());
        assertEquals(2, room.state().path("poolQueueSize").asInt());
        var call = calls.get(index);
        assertEquals("Bearer synthetic-" + owner, call.token());
        assertEquals("gpt-6-astra", call.body().path("model").textValue());
        assertEquals("xhigh", call.body().at("/reasoning/effort").textValue());
        assertEquals("required", call.body().path("tool_choice").textValue());
        assertTrue(call.body().path("instructions").asText().contains("Check the synthetic opening conditions."));
        assertTrue(call.body().at("/input/0/content").asText().contains(question));
        assertFalse(call.body().toString().contains(other));
        var card = room.notebook.topics().cards().stream()
                .filter(c -> c.question().equals(question)).findFirst().orElseThrow();
        assertTrue(card.manual() && card.started());
        var paper = room.notebook.store().open(card.paperId());
        assertEquals(Notebook.Harness.DIRECT, room.notebook.harness(paper.id()).orElseThrow());
        assertTrue(Files.isRegularFile(paper.directory().resolve(".git/refs/heads/master")));
        assertEquals(card.id(), room.notebook.origin(paper.id()).orElseThrow().id());
        var approvals = JSON.readTree(profile.resolve("send-accounts.json").toFile());
        assertEquals(owner.toString(), approvals.path(paper.id()).textValue());
        assertFalse(approvals.toString().contains(question));
        assertEquals(ResearchRun.Status.PENDING, room.notebook.run(paper.id()).orElseThrow().status());
        return paper.id();
    }

    private void assertWaitingForPlayer(String id) throws IOException {
        var run = room.notebook.run(id).orElseThrow();
        assertEquals(ResearchRun.Status.LIMIT, run.status());
        assertEquals(1, run.limit());
        assertEquals(1, run.used());
        assertEquals(1, run.total());
        assertNull(run.pending());
        assertEquals(StepReport.Meaning.INCOMPLETE, run.history().getLast().report().meaning());
        assertTrue(run.gaps().contains("需要核对原文"));
        assertTrue(room.budget.report(id).contains("输入 112，输出 21"));
    }

    @Test void codexStartsWithoutAFormAndChecksTheRuntimeAgainBeforeOpening() throws Exception {
        var bin = Files.createDirectories(home.resolve("runtime/codex/" + CodexAppServer.REQUIRED_VERSION + "/bin"));
        for (String name : List.of("codex", "codex.exe")) Files.writeString(bin.resolve(name), "offline fixture");
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.CODEX);
        start();
        assertEquals(2, room.queue.approvedPapers().size());
        for (String name : List.of("codex", "codex.exe")) Files.delete(bin.resolve(name));
        room.tick();
        assertFalse(active());
        assertTrue(room.notebook.store().list().isEmpty());
        assertTrue(calls.isEmpty());
    }

    @Test void waitingForTheRoomBudgetDoesNotOpenOrSpendAndResumesWithoutAnotherClick() throws Exception {
        var budget = room.budget;
        budget.save(null, budget.template(null).replace("全室累计请求=不限", "全室累计请求=0"));
        start();
        room.tick();
        assertTrue(active());
        assertEquals("等待全室预算", room.queue.view().rows().getFirst().status());
        assertTrue(calls.isEmpty());
        assertTrue(room.notebook.store().list().isEmpty());
        budget.save(null, budget.template(null).replace("全室累计请求=0", "全室累计请求=1"));
        String first = pending(0, FIRST, SECOND);
        calls.getFirst().release().countDown();
        await(() -> room.delegatedPapers() == 0 && room.queue.view().rows().getLast().status().equals("等待全室预算"));
        assertWaitingForPlayer(first);
        assertEquals(1, calls.size());
        assertEquals(1, room.notebook.store().list().size());
        press("queue_pause");
        assertFalse(active());
    }

    @Test void aPaperBudgetDefersOnlyThatCardAndResumesItInPlace() throws Exception {
        start();
        var order = room.queue.approvedPapers();
        var first = order.getFirst();
        var budget = room.budget;
        budget.save(first, budget.template(first).replace("本篇累计请求=不限", "本篇累计请求=0"));
        room.tick();
        assertEquals(order, room.queue.approvedPapers());
        assertEquals("等待本篇预算", room.queue.view().rows().getFirst().status());
        assertEquals("正在开题", room.queue.view().rows().getLast().status());
        String second = pending(0, SECOND, FIRST);
        assertEquals(order.getLast(), second);
        press("queue_refresh");
        assertEquals(List.of(first), room.queue.approvedPapers());
        var head = room.queue.view().rows().getFirst();
        assertEquals("Binary tree leaves", head.title());
        assertFalse(head.linked());
        assertEquals("等待本篇预算", head.status());
        assertEquals(0, budget.preview(first).paper().requests());

        calls.getFirst().release().countDown();
        await(() -> room.delegatedPapers() == 0);
        assertWaitingForPlayer(second);
        assertTrue(active());
        assertFalse(room.queue.tick());
        budget.save(first, budget.template(first).replace("本篇累计请求=0", "本篇累计请求=1"));
        assertEquals(first, pending(1, FIRST, SECOND));
        assertFalse(active());
        calls.getLast().release().countDown();
        await(() -> room.delegatedPapers() == 0);
        assertWaitingForPlayer(first);
        assertEquals(2, calls.size());
    }

    @Test void aChangedPaperGoalIsNeitherOverwrittenNorAllowedToBlockOtherPapers() throws Exception {
        start();
        String first = room.queue.approvedPapers().getFirst();
        StudioGoal.save(profile, first, "85");
        pending(0, SECOND, FIRST);
        assertEquals(85, StudioGoal.target(profile, first));
        assertTrue(room.queue.view().rows().getFirst().status().contains("恢复到 70%"));
        StudioGoal.save(profile, first, "70");
        room.tick();
        assertEquals(1, room.notebook.store().list().size(), "The only parallel slot is still occupied");
        calls.getFirst().release().countDown();
        assertEquals(first, pending(1, FIRST, SECOND));
        assertFalse(active());
        calls.getLast().release().countDown();
        await(() -> room.delegatedPapers() == 0);
    }

    @Test void pausingWhileAllCardsAreDeferredCancelsEveryRetry() throws Exception {
        start();
        var ids = room.queue.approvedPapers();
        var budget = room.budget;
        for (String id : ids) {
            budget.save(id, budget.template(id).replace("本篇同时请求=不限", "本篇同时请求=0"));
        }
        room.tick();
        assertTrue(room.queue.view().rows().stream().allMatch(row -> row.status().equals("等待本篇预算")));
        assertEquals(ids, room.queue.approvedPapers());
        press("queue_pause");
        for (String id : ids) {
            budget.save(id, budget.template(id).replace("本篇同时请求=0", "本篇同时请求=1"));
        }
        room.tick();
        assertTrue(room.queue.approvedPapers().isEmpty());
        assertFalse(active());
        assertTrue(room.queue.view().rows().stream().allMatch(row -> row.status().equals("待开始")));
        assertTrue(calls.isEmpty());
        assertTrue(room.notebook.store().list().isEmpty());
    }

    @Test void oneLocalStartRunsEachPaperOnceAsCapacityBecomesAvailable() throws Exception {
        var at = startButton();
        assertThrows(IllegalArgumentException.class, () -> press("queue_start"));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
        room.tick();
        assertFalse(active());
        assertTrue(room.notebook.store().list().isEmpty());
        assertTrue(calls.isEmpty());
        start();
        String first = pending(0, FIRST, SECOND);
        assertTrue(active());
        calls.getFirst().release().countDown();
        String second = pending(1, SECOND, FIRST);
        assertNotEquals(first, second);
        assertWaitingForPlayer(first);
        assertFalse(active());
        calls.getLast().release().countDown();
        await(() -> room.delegatedPapers() == 0);
        assertWaitingForPlayer(second);
        assertEquals(2, calls.size());
        assertFalse(room.approval.showing());
    }

    @Test void unlimitedScheduleOpensBothSelectedPapersWhileTheFirstRequestIsPending() throws Exception {
        room.close();
        StudioSchedule.load(profile).save(profile, StudioSchedule.INITIAL.template());
        openRoom();
        press("pool");
        press("queue_open");
        room.tick();
        assertFalse(active());
        assertTrue(calls.isEmpty());
        start();
        await(2, () -> calls.size() == 2);
        assertEquals(2, room.delegatedPapers());
        assertEquals(2, room.runningPapers());
        assertFalse(active());
        assertTrue(room.queue.view().load().contains("并行篇数不限"));
        for (var call : calls) {
            assertEquals(1, call.release().getCount());
            assertTrue(call.body().path("instructions").asText().contains("本组第 1 次发送，本组轮次不限"));
        }
        var papers = room.notebook.store().list();
        assertEquals(2, papers.size());
        for (var paper : papers) {
            var run = room.notebook.run(paper.id()).orElseThrow();
            assertTrue(run.unlimited());
            assertEquals(ResearchRun.Status.PENDING, run.status());
        }
        room.close(); // Cancel the two held requests before the fixture can reply and trigger another round.
        room = null;
    }

    @Test void everyEligibleCardIncludingTheLastOf101IsScheduledInOrder() throws Exception {
        // Seed the rest of the local test shelf in one write. The two manual cards above still
        // exercise real input, and refresh, queue selection and scheduling run unchanged.
        var file = profile.resolve("topics/pool.json");
        var state = (ObjectNode) JSON.readTree(file.toFile());
        var cards = state.withArray("cards");
        assertEquals(2, cards.size());
        var manual = (ObjectNode) cards.get(0);
        for (int i = 3; i <= 101; i++) {
            cards.add(manual.deepCopy().put("id", UUID.randomUUID().toString()).put("title", "Synthetic graph " + i)
                    .put("question", "How many vertices in graph " + i + "?"));
        }
        Files.write(file, JSON.writeValueAsBytes(state));
        press("queue_refresh");
        press("queue_add_all");
        var rows = room.queue.view().rows();
        assertEquals(101, rows.size());
        assertEquals("Synthetic graph 3", rows.getLast().title());
        assertTrue(Files.notExists(profile.resolve("send-accounts.json")));
        start();
        var papers = room.queue.approvedPapers();
        assertEquals(101, papers.size());
        assertEquals(room.notebook.topics().cards().stream()
                .filter(card -> card.title().equals(rows.getLast().title())).map(Notebook::paperId).findFirst().orElseThrow(),
                papers.getLast());
        var bindings = JSON.readTree(profile.resolve("send-accounts.json").toFile());
        for (var paper : papers) assertEquals(owner.toString(), bindings.path(paper).textValue());
        assertTrue(calls.isEmpty());
    }

    @Test void oneWithdrawnCardIsSkippedBeforeAccountBinding() throws Exception {
        var other = new Notebook(home, profile).topics();
        var last = other.cards().stream().filter(card -> SECOND.equals(card.question())).findFirst().orElseThrow();
        other.trash(last.id());
        start();
        assertEquals(1, room.queue.approvedPapers().size());
        assertNull(room.consent.binding(Notebook.paperId(last)));
        assertTrue(calls.isEmpty());
    }

    @Test void anOccupiedDestinationAndAPastShelfMatchExcludeOnlyThoseCards() throws Exception {
        var pool = room.notebook.topics();
        var occupied = pool.add("Paths", "How many edges does a path have?");
        pool.rememberShelf(List.of(SECOND));
        Files.createDirectories(room.notebook.collection().resolve("paper-" + Notebook.paperId(occupied)));
        press("queue_refresh");
        press("queue_add_all");
        assertEquals(3, room.queue.size());
        start();
        assertNull(room.consent.binding(Notebook.paperId(occupied)));
        assertEquals(2, room.queue.view().rows().stream().filter(row -> row.status().equals("重复或待核对")).count());
        assertEquals(1, room.queue.approvedPapers().size());
        assertTrue(calls.isEmpty());
    }

    @Test void pausingBetweenLocalCreationAndHandoffNeverSendsTheNewPaper() throws Exception {
        start();
        room.tick(); // Starts the repository worker. Only a later frame can hand off the completed opening.
        assertTrue(active());
        assertEquals(0, room.delegatedPapers());
        press("queue_pause");
        await(() -> !room.researchInProgress());
        room.tick();
        assertFalse(active());
        assertEquals(0, room.delegatedPapers());
        assertTrue(calls.isEmpty());
        var papers = room.notebook.store().list();
        assertEquals(1, papers.size());
        var paper = papers.getFirst();
        assertTrue(Files.isRegularFile(paper.directory().resolve(".git/refs/heads/master")));
        assertEquals(FIRST, room.notebook.origin(paper.id()).orElseThrow().question());
        assertEquals(ResearchRun.start(paper.id(), 1, 1), room.notebook.run(paper.id()).orElseThrow());
    }

    @Test void restoringAnOwnerDoesNotBeginAnUnopenedBatchUntilStartIsClicked() throws Exception {
        start();
        room.close(); // The batch is bound but no opening worker was started.
        Path index = profile.resolve("send-accounts.json");
        byte[] original = Files.readAllBytes(index);
        openRoom();
        var other = room.advisor.addAccount("另一合成账号");
        room.advisor.login(other);
        press("pool");
        press("queue_open");
        SyntheticAccounts.open(profile).markUsageLimited(owner);
        assertTrue(room.advisor.planEnabled() && !room.advisor.usageLimited());
        assertTrue(room.input("ui_click", startButton()).path("ok").asBoolean());
        assertTrue(room.advisor.usageLimited());
        assertEquals(StudioAccounts.usagePauseHint(true), room.message);
        assertEquals(owner, room.advisor.selectedAccount().orElseThrow());
        assertFalse(room.approval.showing());
        assertFalse(active());

        room.advisor.selectAccount(other);
        assertTrue(room.input("ui_click", startButton()).path("ok").asBoolean());
        assertTrue(room.message.contains("逐篇复核"));
        assertFalse(room.approval.showing());
        room.advisor.selectAccount(owner);
        room.advisor.resumeAfterUsageCheck(owner);
        room.tick();
        assertFalse(active());
        start();
        assertArrayEquals(original, Files.readAllBytes(index));
        assertTrue(calls.isEmpty());
        assertTrue(room.notebook.store().list().isEmpty());
    }

    @Test void aNewAccountCannotInheritTheScheduledBatch() throws Exception {
        var other = room.advisor.addAccount("另一合成账号");
        room.advisor.login(other);
        start();
        room.advisor.moveAccount(other, 0);
        room.advisor.selectAccount(other);
        room.tick();
        assertFalse(active());
        assertEquals(0, room.delegatedPapers());
        assertTrue(room.notebook.store().list().isEmpty());
        assertTrue(calls.isEmpty());
    }

    @Test void aChangedSelectionInvalidatesTheScheduledBatch() throws Exception {
        start();
        var choice = new RuleSelection(home, profile);
        var library = Files.createDirectory(home.resolve("local-rules"));
        Files.writeString(library.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{"1":["MEMORY.md"]}}
                """);
        Files.writeString(library.resolve("MEMORY.md"), "Keep local.\nCheck all assumptions.");
        choice.choosePrivate(library);
        choice.approve(choice.preview("MEMORY.md", "2"));
        room.tick();
        assertFalse(active());
        assertFalse(room.message.contains(library.toString()));
        assertFalse(room.message.contains("Keep local."));
        start();
        choice.revoke("MEMORY.md");
        choice.approve(choice.preview("MEMORY.md", "2"));
        room.tick();
        assertFalse(active());
        assertTrue(room.message.contains("重新开始"));
        start();
        assertTrue(active());
        Files.writeString(library.resolve("MEMORY.md"), "Keep local.\nChanged opening policy.");
        room.tick();
        assertFalse(active(), "Changed private text needs a new excerpt approval before repository creation");
        assertTrue(room.notebook.store().list().isEmpty());
        assertTrue(calls.isEmpty());
    }

    @Test void aPolicyChangeDuringTheFirstRequestInvalidatesFurtherOpenings() throws Exception {
        start();
        String first = pending(0, FIRST, SECOND);
        Path root = home.resolve("math_research_public");
        var sent = new RuleLoader(root).snapshot(1, RuleLoader.Role.COORDINATOR);
        Files.writeString(root.resolve("opening.md"), "Changed opening rule.");
        calls.getFirst().release().countDown();
        await(() -> !room.researchInProgress());
        var run = room.notebook.run(first).orElseThrow();
        assertEquals(ResearchRun.Status.BLOCKED, run.status());
        assertEquals(1, run.limit());
        assertEquals(1, run.used());
        assertEquals(1, run.total());
        assertNull(run.pending());
        // A changed rule invalidates the answer before stage assessment. Keep only the original provenance.
        var result = run.history().getLast();
        assertEquals(ResearchRun.Action.INTERRUPT, result.action());
        assertNull(result.report());
        assertEquals(List.of("本轮规范或核准范围已变化，请重新核对后继续。"), run.gaps());
        assertEquals(sent.digest(), result.attempt().rulesVersion());
        assertEquals(sent.hashes(), RuleHistory.sources(profile, 1, sent.digest()).orElseThrow());
        assertFalse(active());
        assertEquals(1, room.notebook.store().list().size());

        // Browsing the interrupted paper cannot resubmit it or resume the rest of the batch.
        press("queue_paper_0");
        room.tick();
        assertEquals(run, room.notebook.run(first).orElseThrow());
        assertFalse(room.researchInProgress());
        assertEquals(1, calls.size());
    }

    @Test void pausingTheQueueLeavesTheCurrentPaperRunningAndTheOtherCardUnopened() throws Exception {
        start();
        String first = pending(0, FIRST, SECOND);
        press("queue_pause");
        assertFalse(active());
        assertEquals(1, room.delegatedPapers());
        calls.getFirst().release().countDown();
        await(() -> room.delegatedPapers() == 0);
        assertWaitingForPlayer(first);
        assertEquals(1, calls.size());
        assertEquals(1, room.notebook.store().list().size());
    }

    @Test void aRestartWithTheSameSignedInAccountLeavesUnopenedCardsIdle() throws Exception {
        start();
        pending(0, FIRST, SECOND);
        assertTrue(active());
        room.close();
        calls.getFirst().release().countDown();
        openRoom();
        press("pool");
        press("queue_open");
        for (int i = 0; i < 4; i++) {
            room.tick();
            assertFalse(active());
            assertEquals(0, room.delegatedPapers());
        }
        assertEquals(2, room.state().path("poolQueueSize").asInt());
        assertEquals(1, room.notebook.store().list().size());
        assertEquals(1, calls.size());
        assertFalse(room.approval.showing());
    }
}
