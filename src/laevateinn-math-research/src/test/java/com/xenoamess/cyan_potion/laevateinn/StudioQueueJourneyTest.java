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
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Desktop queue authorization, local paper history and the real scheduler against a loopback subscription. */
@Timeout(100)
final class StudioQueueJourneyTest {
    private static final String FIRST = "How many leaves can a binary tree of height seven have?";
    private static final String SECOND = "Which polygons tile the plane by translations?";
    private static final String INCOMPLETE = """
            {"status":"INCOMPLETE","summary":"尚未核对原始定理。","quote":"尚未核对原始定理。",
            "gaps":["需要核对原文"],"data":{}}
            """;

    private record Prompt(String title, String text, Consumer<String> accept) {
        void approve() { accept.accept(text); }
    }
    private record Call(String token, JsonNode body, CountDownLatch release) {}

    @TempDir Path home;
    private final ExecutorService requests = Executors.newVirtualThreadPerTaskExecutor();
    private final ArrayDeque<Prompt> prompts = new ArrayDeque<>();
    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private Path profile;
    private HttpServer server;
    private ResearchSession room;
    private UUID owner;

    @BeforeEach void queueTwoLocalCards() throws Exception {
        profile = home.resolve("player");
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
        room.editor = (title, text, accept) -> prompts.add(new Prompt(title, text, accept));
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

    private Prompt preview() {
        return openPrompt("queue_start");
    }

    private Prompt openPrompt(String id) {
        assertTrue(prompts.isEmpty());
        assertTrue(room.input("ui_click", nativeButton(id)).path("ok").asBoolean(), () -> room.message);
        assertEquals(1, prompts.size(), () -> room.message);
        return prompts.remove();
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

    @Test void codexPreviewDisclosesToolSharingWithoutDirectRequestCharges() throws Exception {
        // Presence is enough for preview. Never approve the batch or launch this fixture.
        var bin = Files.createDirectories(home.resolve("runtime/codex/" + CodexAppServer.REQUIRED_VERSION + "/bin"));
        for (String name : List.of("codex", "codex.exe")) Files.writeString(bin.resolve(name), "offline fixture");
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.CODEX);
        var prompt = preview();
        assertTrue(prompt.text().contains("Codex"));
        assertTrue(prompt.text().contains("工具结果会发送给模型"));
        assertFalse(prompt.title().contains("直连"));
        assertFalse(prompt.text().contains("直连"));
        assertFalse(prompt.text().contains("每次回传工具结果另计一次请求"));
        assertFalse(active());
        assertTrue(calls.isEmpty());
    }

    @Test void onlyTheUnchangedNativePreviewAuthorizesOnePaperAtATime() throws Exception {
        var at = startButton();
        assertThrows(IllegalArgumentException.class, () -> press("queue_start"));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
        var cancelled = preview();
        assertTrue(cancelled.title().contains("合成队列账号"));
        assertTrue(cancelled.text().contains(StudioBudget.DIRECT_REVIEW));
        for (String field : List.of(FIRST, SECOND, "gpt-6-astra", "xhigh", "Responses 直连",
                "每步每组最多 1 轮", "第 4、6 步未通过且可修复时", "第 5 步已保存独立审稿表", "自动续组重新检索", "本组轮次用尽后自动续组，直至通过",
                "必要时自动回第 4 步补验", "其他步骤达到本组轮次上限会停下", "续组不增加预算",
                "预算不足、权限变化", "暂停后恢复或重启游戏须再次授权",
                "当前用户权限读写文件", "向外站发送资料", "换号后可见本篇已有文件", "research-workspaces",
                "主笔可在各篇独立的持久工作目录中读写文件", "执行 Shell 命令", "工具结果会发送给模型",
                "每次回传工具结果另计一次请求", "盲核不使用本机工具", "独立审稿（含补审）交表后",
                "同一版论文的两轮评分有分歧", "主笔会收到上轮审稿编号、分歧项的原分和依据", "两轮原分保留",
                "独立审稿人不会收到上轮原分和评分依据")) {
            assertTrue(cancelled.text().contains(field), field);
        }
        assertFalse(cancelled.text().contains("隔离副本"));
        assertTrue(cancelled.text().indexOf("当前用户权限读写文件") < cancelled.text().indexOf("自动续组"));
        assertTrue(cancelled.text().indexOf("自动续组") < cancelled.text().indexOf(FIRST));
        assertTrue(cancelled.text().indexOf(FIRST) < cancelled.text().indexOf(SECOND));
        var edited = preview();
        edited.accept().accept(edited.text() + "改动");
        room.tick();
        assertFalse(active());
        assertTrue(room.notebook.store().list().isEmpty());
        assertTrue(calls.isEmpty());

        preview().approve();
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
        assertTrue(prompts.isEmpty());
    }

    @Test void unlimitedScheduleOpensBothApprovedPapersWhileTheFirstRequestIsPending() throws Exception {
        room.close();
        StudioSchedule.load(profile).save(profile, StudioSchedule.INITIAL.template());
        openRoom();
        press("pool");
        press("queue_open");
        var approval = preview();
        for (String expected : List.of("并行篇数不限", "每步轮次不限", "必要时自动回第 4 步补验", "预算不足、权限变化", FIRST, SECOND)) {
            assertTrue(approval.text().contains(expected), expected);
        }
        assertFalse(approval.text().contains("本组轮次用尽"));
        assertFalse(approval.text().contains("-1 轮"));
        approval.approve();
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

    @Test void everyEligibleCardIncludingTheLastOf101AppearsInTheExactPreview() throws Exception {
        // Seed the rest of the local test shelf in one write. The two manual cards above still
        // exercise real input, and refresh, queue selection, preview and consent run unchanged.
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
        var approval = preview();
        assertTrue(approval.title().contains("101 篇"));
        assertTrue(approval.text().contains("只委托下列 101 篇"));
        assertEquals(101, approval.text().lines().filter(line -> line.startsWith("【第 ")).count());
        int position = approval.text().indexOf("【第 101 篇】");
        assertTrue(position > 0);
        String last = approval.text().substring(position);
        assertTrue(last.contains(rows.getLast().title()));
        assertTrue(last.contains("How many vertices in graph 3?"));
        approval.accept().accept(approval.text().substring(0, position));
        assertFalse(active());
        assertTrue(Files.notExists(profile.resolve("send-accounts.json")));
        preview().approve();
        var papers = room.queue.approvedPapers();
        assertEquals(101, papers.size());
        var bindings = JSON.readTree(profile.resolve("send-accounts.json").toFile());
        for (var paper : papers) assertEquals(owner.toString(), bindings.path(paper).textValue());
        assertTrue(calls.isEmpty());
    }

    @Test void oneWithdrawnCardInvalidatesTheEntirePreviewBeforeAccountBinding() throws Exception {
        var shown = preview();
        var other = new Notebook(home, profile).topics();
        var last = other.cards().stream().filter(card -> SECOND.equals(card.question())).findFirst().orElseThrow();
        other.trash(last.id());
        shown.approve();
        assertFalse(active());
        assertTrue(Files.notExists(profile.resolve("send-accounts.json")));
        var refreshed = preview();
        assertTrue(refreshed.text().contains(FIRST));
        assertFalse(refreshed.text().contains(SECOND));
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
        var shown = preview();
        assertTrue(shown.text().contains(FIRST));
        assertFalse(shown.text().contains(SECOND));
        assertFalse(shown.text().contains(occupied.question()));
        shown.approve();
        assertEquals(1, room.queue.approvedPapers().size());
        assertTrue(calls.isEmpty());
    }

    @Test void pausingBetweenLocalCreationAndHandoffNeverSendsTheNewPaper() throws Exception {
        preview().approve();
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

    @Test void aPausedOwnerCanRecoverAnUnopenedBatchOnlyByPreviewingItAgain() throws Exception {
        preview().approve();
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
        assertTrue(prompts.isEmpty());
        assertFalse(active());

        room.advisor.selectAccount(other);
        assertTrue(room.input("ui_click", startButton()).path("ok").asBoolean());
        assertTrue(room.message.contains("逐篇复核"));
        assertTrue(prompts.isEmpty());
        room.advisor.selectAccount(owner);
        room.advisor.resumeAfterUsageCheck(owner);
        room.tick();
        assertFalse(active());
        assertTrue(preview().title().contains("合成队列账号"));
        assertArrayEquals(original, Files.readAllBytes(index));
        assertTrue(calls.isEmpty());
        assertTrue(room.notebook.store().list().isEmpty());
    }

    @Test void aNewAccountCannotInheritThePreviewOrTheConfirmedBatch() throws Exception {
        var other = room.advisor.addAccount("另一合成账号");
        room.advisor.login(other);
        var stale = preview();
        room.advisor.moveAccount(other, 0);
        room.advisor.selectAccount(other);
        stale.approve();
        room.tick();
        assertFalse(active());
        assertTrue(Files.notExists(profile.resolve("send-accounts.json")));
        var approved = preview();
        assertTrue(approved.title().contains("另一合成账号"));
        approved.approve();
        assertTrue(active());
        room.advisor.selectAccount(owner);
        room.tick();
        assertFalse(active());
        assertEquals(0, room.delegatedPapers());
        assertTrue(room.notebook.store().list().isEmpty());
        assertTrue(calls.isEmpty());
    }

    @Test void aChangedSelectionInvalidatesBothAnOpenPreviewAndTheApprovedWaitingList() throws Exception {
        var preview = preview();
        assertTrue(preview.text().contains("内置公共规范"));
        var choice = new RuleSelection(home, profile);
        var library = Files.createDirectory(home.resolve("local-rules"));
        Files.writeString(library.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{"1":["MEMORY.md"]}}
                """);
        Files.writeString(library.resolve("MEMORY.md"), "Keep local.\nCheck all assumptions.");
        choice.choosePrivate(library);
        choice.approve(choice.preview("MEMORY.md", "2"));
        preview.approve();
        assertFalse(active());
        assertTrue(room.message.contains("重新核对"));
        assertTrue(Files.notExists(profile.resolve("send-accounts.json")));
        var approved = preview();
        assertTrue(approved.text().contains("逐段核准"));
        assertFalse(approved.text().contains(library.toString()));
        assertFalse(approved.text().contains("Keep local."));
        approved.approve();
        assertTrue(active());
        choice.revoke("MEMORY.md");
        choice.approve(choice.preview("MEMORY.md", "2"));
        room.tick();
        assertFalse(active());
        assertTrue(room.message.contains("重新授权"));
        preview().approve();
        assertTrue(active());
        Files.writeString(library.resolve("MEMORY.md"), "Keep local.\nChanged opening policy.");
        room.tick();
        assertFalse(active(), "Changed private text needs a new excerpt approval before repository creation");
        assertTrue(room.notebook.store().list().isEmpty());
        assertTrue(calls.isEmpty());
    }

    @Test void aPolicyChangeDuringTheFirstRequestInvalidatesFurtherOpenings() throws Exception {
        preview().approve();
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

        // Clearing the blocker still leaves the exhausted group waiting for a separate decision.
        press("queue_paper_0");
        press("research_record");
        var decision = openPrompt("manual_review");
        assertTrue(decision.text().contains("规范或核准范围已变化"));
        assertFalse(decision.text().contains("尚未核对原始定理") || decision.text().contains("需要核对原文"));
        decision.accept().accept(decision.text().replaceFirst("选择=", "选择=已解除"));
        room.tick();
        var cleared = room.notebook.run(first).orElseThrow();
        assertEquals(ResearchRun.Status.LIMIT, cleared.status());
        assertEquals(1, cleared.used());
        assertFalse(room.researchInProgress());
        assertEquals(1, calls.size());
    }

    @Test void pausingTheQueueLeavesTheCurrentPaperRunningAndTheOtherCardUnopened() throws Exception {
        preview().approve();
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

    @Test void aRestartWithTheSameSignedInAccountNeverResumesThePendingGrant() throws Exception {
        preview().approve();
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
        assertTrue(prompts.isEmpty());
    }
}
