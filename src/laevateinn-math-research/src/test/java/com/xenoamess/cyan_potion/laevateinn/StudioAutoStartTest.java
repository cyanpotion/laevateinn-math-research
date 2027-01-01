package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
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
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER;

/** Headless desktop control routing, with a recording editor and a loopback subscription service. */
@Timeout(75)
final class StudioAutoStartTest {
    private static final String QUESTION = "How many edges does a tree have?";
    private static final String DRAFT = "A singleton tree has no edges.";
    private static final String STEER = "请补查只有两个顶点的情形。";
    private static final String BLOCKED = """
            {"status":"BLOCKED","summary":"缺少原始资料。","quote":"缺少原始资料。","gaps":["核对原文"],"data":{"playerDecision":"PRIVATE_SCOPE"}}
            """;
    private record Prompt(String title, String text, Consumer<String> accept) {}
    private record Request(String authorization, JsonNode body) {
        String input() { return body.at("/input/0/content").textValue(); }
    }

    @TempDir Path home;
    private final ArrayDeque<Prompt> prompts = new ArrayDeque<>();
    private final List<Request> calls = new CopyOnWriteArrayList<>();
    private final CountDownLatch received = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private String answer = BLOCKED;
    private HttpServer server;
    private ResearchSession room;
    private UUID owner;

    @BeforeEach void openPaper() throws Exception {
        Path profile = home.resolve("profile");
        Path rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["common.md"],"steps":{"1":["opening.md"]}}
                """);
        Files.writeString(rules.resolve("common.md"), "Synthetic general rule");
        Files.writeString(rules.resolve("opening.md"), "Synthetic opening rule");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> reply(exchange, """
                {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                "supported_reasoning_levels":["xhigh","high"]}]}
                """));
        server.createContext("/v1/responses", this::respond);
        server.start();
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, true, advisor);
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        room.editor = (title, initial, accept) -> prompts.add(new Prompt(title, initial, accept));
        owner = advisor.addAccount("本机测试");
        advisor.login(owner);
        advisor.selectAccount(owner);
        press("pool");
        room.execute("add_topic", JSON.createObjectNode().put("title", "Tree problem").put("question", QUESTION));
        press("start");
        room.execute("save_draft", JSON.createObjectNode().put("title", "Trees").put("body", DRAFT));
        press("research_record");
        assertEquals("READY", room.state().path("status").textValue());
    }

    @AfterEach void close() {
        release.countDown();
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private static void reply(HttpExchange exchange, String payload) throws IOException {
        try (exchange) {
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private void respond(HttpExchange exchange) throws IOException {
        calls.add(new Request(exchange.getRequestHeaders().getFirst("Authorization"), JSON.readTree(exchange.getRequestBody())));
        received.countDown();
        try {
            if (!release.await(30, TimeUnit.SECONDS)) throw new IOException("No test release");
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            throw new IOException(cancelled);
        }
        var event = JSON.createObjectNode().put("type", "response.completed");
        var output = event.putObject("response").put("status", "completed").putArray("output");
        event.withObject("/response/usage").put("input_tokens", 128).put("output_tokens", 43);
        output.addObject().put("type", "web_search_call").put("status", "completed")
                .putObject("action").put("type", "search").putArray("sources")
                .addObject().put("type", "url").put("url", "https://math.example.test/tree");
        output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                .putArray("content").addObject().put("type", "output_text").put("text", answer);
        reply(exchange, "data: " + event + "\n\n");
    }

    private void press(String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private boolean shown(String id) {
        return room.state().path("controls").valueStream().anyMatch(c -> id.equals(c.path("id").textValue()));
    }

    private ObjectNode coordinates(String id, boolean nativeOnly) {
        var control = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").textValue())).findFirst().orElseThrow();
        assertEquals(nativeOnly, control.path("nativeOnly").asBoolean());
        return JSON.createObjectNode().put("x", control.get("x").intValue()).put("y", control.get("y").intValue());
    }

    private Prompt preview(String id) {
        assertTrue(prompts.isEmpty());
        assertTrue(room.input("ui_click", coordinates(id, true)).path("ok").asBoolean(), () -> room.message);
        assertEquals(1, prompts.size(), () -> room.message);
        return prompts.remove();
    }

    private ResearchRun saved() throws IOException {
        return room.notebook.run(room.paper.id()).orElseThrow();
    }

    private StudioChannel channel() throws IOException {
        String id = room.paper.id();
        return new StudioChannel(room, id, room.profile, StudioGoal.target(room.profile, id), room.run.step());
    }

    private String authorizationText() throws IOException {
        try (var channel = channel()) {
            return room.authorizationText(room.run, StudioGoal.target(room.profile, room.paper.id()), channel);
        }
    }

    private void clickStart() {
        assertTrue(prompts.isEmpty());
        assertTrue(room.input("ui_click", coordinates("auto_start", true)).path("ok").asBoolean(), () -> room.message);
        assertTrue(prompts.isEmpty(), "Starting this paper must not open a second authorization");
        assertFalse(room.approval.showing());
    }

    private String startFreshWithoutBudget() throws Exception {
        press("pool");
        room.execute("add_topic", JSON.createObjectNode().put("title", "Polygons")
                .put("question", "Which polygons tile the plane?"));
        String id = Notebook.paperId(room.cards.get(room.selected));
        var budget = room.budget;
        budget.save(id, budget.template(id).replace("本篇累计请求=不限", "本篇累计请求=0"));
        assertTrue(room.input("ui_click", coordinates("start", false)).path("ok").asBoolean());
        room.tick();
        assertEquals(id, room.paper.id());
        assertEquals(owner, room.consent.binding(id));
        assertEquals(Status.READY, saved().status());
        assertTrue(saved().history().isEmpty());
        assertEquals(0, room.delegatedPapers());
        assertTrue(shown("pause"));
        assertFalse(shown("auto_start"));
        assertThrows(IllegalArgumentException.class,
                () -> room.execute("instruct", JSON.createObjectNode().put("text", "Offline instruction")));
        assertTrue(room.automationLine().contains("本篇预算"), room::automationLine);
        assertTrue(prompts.isEmpty() && !room.approval.showing());
        assertTrue(calls.isEmpty());
        assertEquals(0, budget.preview(id).paper().requests());
        return id;
    }

    private void restoreBudget(String id) throws IOException {
        room.budget.save(id, room.budget.template(id).replace("本篇累计请求=0", "本篇累计请求=1"));
    }

    private void answerUsageNotice(String choice, UUID expectedOwner) throws IOException {
        assertTrue(room.approval.showing(), () -> room.message);
        assertFalse(StudioUsageNotice.known(room.profile));
        assertFalse(shown("approval_next"));
        assertFalse(shown("approval_back"));
        assertFalse(room.automating());
        assertEquals(expectedOwner, room.consent.binding(room.paper.id()));
        assertEquals(0, room.budget.preview(room.paper.id()).paper().requests());
        assertTrue(calls.isEmpty());
        var point = coordinates(choice, true);
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
        assertTrue(room.approval.showing());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean());
        assertFalse(room.approval.showing());
    }

    @Test void freshOpeningCanCancelBeforeSendingAndContinueOnceForTheWholeProfile() throws Exception {
        room.nativeEditor();
        press("pool");
        room.execute("add_topic", JSON.createObjectNode().put("title", "Paths")
                .put("question", "How many vertices does a path have?"));
        assertTrue(room.input("ui_click", coordinates("start", false)).path("ok").asBoolean());
        String first = room.paper.id();
        answerUsageNotice("approval_cancel", null);
        room.tick();
        assertFalse(StudioUsageNotice.known(room.profile));
        assertFalse(room.automating());
        assertNull(room.consent.binding(first));
        assertEquals(Status.READY, saved().status());
        assertTrue(saved().history().isEmpty());
        assertTrue(StudioDeskResume.read(room.profile, room.collection).isEmpty());
        assertTrue(calls.isEmpty());

        assertTrue(room.input("ui_click", coordinates("auto_start", true)).path("ok").asBoolean());
        answerUsageNotice("approval_confirm", null);
        assertTrue(StudioUsageNotice.known(room.profile));
        assertTrue(received.await(15, TimeUnit.SECONDS), () -> room.message);
        assertEquals(owner, room.consent.binding(first));
        assertEquals(1, settle(Status.BLOCKED).used());
        assertEquals(1, calls.size());
        assertTrue(calls.getFirst().input().contains("How many vertices does a path have?"));

        press("pool");
        room.execute("add_topic", JSON.createObjectNode().put("title", "Cycles")
                .put("question", "How many edges does a cycle have?"));
        assertTrue(room.input("ui_click", coordinates("start", false)).path("ok").asBoolean());
        assertNotEquals(first, room.paper.id());
        assertFalse(room.approval.showing());
        assertEquals(owner, room.consent.binding(room.paper.id()));
        assertEquals(1, settle(Status.BLOCKED).used());
        assertEquals(2, calls.size());
        assertTrue(calls.getLast().input().contains("How many edges does a cycle have?"));
    }

    @Test void cancellingTheFirstNoticeAfterABudgetWaitAlsoWithdrawsTheSavedOpening() throws Exception {
        room.nativeEditor();
        String id = startFreshWithoutBudget();
        assertFalse(StudioUsageNotice.known(room.profile));
        assertEquals(id, StudioDeskResume.read(room.profile, room.collection).getFirst().paperId());
        restoreBudget(id);
        while (!room.approval.showing()) {
            room.tick();
            assertTrue(calls.isEmpty());
            Thread.sleep(10);
        }
        answerUsageNotice("approval_cancel", owner);
        room.tick();
        assertFalse(StudioUsageNotice.known(room.profile));
        assertTrue(StudioDeskResume.read(room.profile, room.collection).isEmpty());
        assertTrue(shown("auto_start"));
        assertEquals(Status.READY, saved().status());
        assertEquals(0, room.delegatedPapers());
        assertTrue(calls.isEmpty());
    }

    @Test void writingAFreshPaperWaitsForItsFirstPermitWithoutAnotherStart() throws Exception {
        StudioUsageNotice.remember(room.profile);
        String id = startFreshWithoutBudget();
        press("research_record");
        assertFalse(shown("auto_start"));
        assertTrue(shown("pause"));
        press("desk");
        restoreBudget(id);
        while (!received.await(10, TimeUnit.MILLISECONDS)) room.tick();
        assertEquals(1, calls.size());
        assertEquals("Bearer synthetic-" + owner, calls.getFirst().authorization());
        assertTrue(calls.getFirst().input().contains("Which polygons tile the plane?"));
        assertFalse(calls.getFirst().input().contains(DRAFT));
        assertTrue(prompts.isEmpty() && !room.approval.showing());
        assertEquals(1, settle(Status.BLOCKED).used());
        assertEquals(1, calls.size());
    }

    @Test void pausingABudgetWaitWithdrawsTheOpeningBeforeAnyRequest() throws Exception {
        String id = startFreshWithoutBudget();
        assertTrue(room.input("ui_click", coordinates("pause", true)).path("ok").asBoolean());
        assertEquals(Status.PAUSED, saved().status());
        assertTrue(StudioDeskResume.read(room.profile, room.collection).isEmpty());
        assertFalse(room.automationLine().contains("等待"));
        restoreBudget(id);
        room.tick();
        assertTrue(shown("desk_resume"));
        assertEquals(0, room.delegatedPapers());
        assertTrue(calls.isEmpty());
    }

    @Test void aPendingOpeningSurvivesRestartWithoutSwitchingAccounts() throws Exception {
        StudioUsageNotice.remember(room.profile);
        String id = startFreshWithoutBudget();
        var profile = room.profile;
        room.close();
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        var other = advisor.addAccount("另一测试账号");
        advisor.login(other);
        advisor.selectAccount(other);
        room = new ResearchSession(home, profile, true, advisor);
        room.editor = (title, initial, accept) -> fail("Unexpected prompt " + title);
        room.openQueued(id);
        restoreBudget(id);
        room.tick();
        assertEquals(other, advisor.selectedAccount().orElseThrow());
        assertEquals(owner, room.consent.binding(id));
        assertTrue(room.automationLine().contains("原账号"));
        assertEquals(0, room.delegatedPapers());
        assertTrue(calls.isEmpty());

        advisor.login(owner);
        advisor.selectAccount(owner);
        while (!received.await(10, TimeUnit.MILLISECONDS)) room.tick();
        assertEquals("Bearer synthetic-" + owner, calls.getFirst().authorization());
        assertEquals(1, settle(Status.BLOCKED).used());
        assertEquals(1, calls.size());
    }

    @Test void aFreshOpeningDoesNotAutomaticallySendANewPrivateDraft() throws Exception {
        String id = startFreshWithoutBudget();
        assertTrue(room.execute("save_draft", JSON.createObjectNode().put("title", "Polygons")
                .put("body", "A private draft added after the click.")).path("ok").asBoolean());
        restoreBudget(id);
        while (!shown("auto_start")) {
            room.tick();
            assertEquals(0, room.delegatedPapers());
            Thread.sleep(10);
        }
        assertTrue(StudioDeskResume.read(room.profile, room.collection).isEmpty());
        assertEquals(Status.READY, saved().status());
        assertTrue(calls.isEmpty());
    }

    private void instruct(String text) {
        var input = coordinates("desk_input", true);
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", input));
        assertTrue(room.input("ui_click", input).path("ok").asBoolean());
        assertTrue(room.textOpen());
        room.chatText(text);
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", coordinates("desk_send", true)));
        room.chatKey(GLFW_KEY_ENTER, 0);
        assertTrue(prompts.isEmpty());
    }

    @Test void usagePauseRequiresRecoveryThenAFreshStart() throws Exception {
        var initial = saved();
        SyntheticAccounts.open(home.resolve("profile")).markUsageLimited(owner);
        var start = coordinates("auto_start", true);
        assertFalse(room.advisor.usageLimited()); // Rendering still uses the in-memory snapshot.
        assertTrue(room.input("ui_click", start).path("ok").asBoolean());
        assertTrue(room.advisor.usageLimited());
        assertTrue(room.advisor.profiles().getFirst().usageStoppedAt().isPresent());
        assertEquals(StudioAccounts.usagePauseHint(false), room.message);
        assertFalse(room.approval.showing());
        assertFalse(StudioUsageNotice.known(room.profile));
        assertTrue(prompts.isEmpty());
        assertFalse(room.automating());
        room.advisor.resumeAfterUsageCheck(owner);
        assertTrue(authorizationText().contains(QUESTION));
        assertEquals(initial, saved());
        assertTrue(calls.isEmpty());
        start();
        settle(Status.BLOCKED);
        assertEquals(1, calls.size());
    }

    @Test void aStopAndRecoveryElsewhereRequiresReviewInsteadOfUsingTheOldRegistrationSnapshot() throws Exception {
        var other = SyntheticAccounts.open(home.resolve("profile"));
        other.login(owner);
        other.select(owner);
        other.markUsageLimited(owner);
        other.resumeAfterUsageCheck(owner);
        assertTrue(room.input("ui_click", coordinates("auto_start", true)).path("ok").asBoolean());
        assertTrue(room.message.contains("重新打开研究室"));
        assertFalse(room.advisor.usageLimited());
        assertTrue(prompts.isEmpty());
        assertFalse(room.automating());
        assertTrue(calls.isEmpty());
    }

    private void openTimeline() throws InterruptedException {
        press("timeline");
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        while (room.screen != ResearchSession.Screen.REPORT && System.nanoTime() < end) {
            room.tick();
            Thread.sleep(10);
        }
        assertEquals("研究历程", room.reportTitle, () -> room.message);
    }

    @Test void timelineOpensLocalSearchSectionsWithoutSendingTheDraft() throws Exception {
        var initial = saved();
        openTimeline();
        assertTrue(room.report.contains("开题与前作对照") && room.report.contains("选刊来源对照")
                && room.report.contains("优化来源对照"), () -> room.report);
        assertFalse(room.report.contains(DRAFT));
        assertEquals(initial, saved());
        assertTrue(prompts.isEmpty() && calls.isEmpty());
    }

    private void start() throws Exception {
        StudioUsageNotice.remember(room.profile);
        clickStart();
        assertTrue(room.automating(), () -> room.message);
        assertTrue(received.await(15, TimeUnit.SECONDS), () -> { room.tick(); return room.message; });
        room.tick();
        assertTrue(room.state().path("autoResearch").asBoolean());
        assertFalse(shown("auto_start"));
        assertEquals("PENDING", room.state().path("status").textValue());
        assertEquals(Status.PENDING, saved().status());
        assertEquals(0, saved().used());
        assertTrue(room.automationLine().contains("第 1 轮"));
        assertTrue(room.automationLine().contains("检索"));
        assertEquals(1, calls.size());
        var request = calls.getFirst();
        assertEquals("Bearer synthetic-" + owner, request.authorization());
        assertEquals("required", request.body().path("tool_choice").textValue());
        assertTrue(request.body().path("instructions").textValue().contains("Synthetic opening rule"));
        assertTrue(request.input().contains(QUESTION));
        assertTrue(request.input().contains(DRAFT));
        assertFalse(request.body().toString().contains("本机测试"));
    }

    private ResearchRun settle(Status expected) throws Exception {
        release.countDown();
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        do {
            room.tick();
            if (!room.automating() && room.run.status() == expected && room.run.pending() == null) break;
            Thread.sleep(15);
        } while (System.nanoTime() < until);
        assertFalse(room.state().path("autoResearch").asBoolean());
        assertNull(room.run.pending());
        assertEquals(expected.name(), room.state().path("status").textValue(), () -> room.message);
        assertEquals(saved(), room.run);
        return saved();
    }

    @Test void nativePaperBudgetStopsBeforeTransmissionAndKeepsTheStageAllowance() throws Exception {
        press("more");
        press("resources");
        assertThrows(IllegalArgumentException.class, () -> press("budget_settings"));
        var dialog = preview("budget_settings");
        assertTrue(dialog.text().contains("本篇累计请求=不限"));
        dialog.accept().accept(dialog.text().replace("本篇累计请求=不限", "本篇累计请求=0"));
        press("research_record");
        assertTrue(authorizationText().contains("累计 0/0"));
        clickStart();
        assertFalse(StudioUsageNotice.known(room.profile));
        var blocked = settle(Status.BLOCKED);
        assertEquals(0, blocked.used());
        assertTrue(blocked.gaps().stream().anyMatch(gap -> gap.contains("预算")));
        assertTrue(calls.isEmpty());
        assertTrue(room.budget.summary(null).contains("累计 0/"));
    }

    @Test void automationCannotStartResearchAndChangedSettingsInvalidateThePreparedChannel() throws Exception {
        var before = saved();
        var button = coordinates("auto_start", true);
        assertThrows(IllegalArgumentException.class, () -> room.execute("auto_start", JSON.createObjectNode()));
        assertThrows(IllegalArgumentException.class, () -> press("auto_start"));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", button));
        assertTrue(prompts.isEmpty());
        var description = authorizationText();
        assertEquals("本机测试", StudioConsent.previewAccount(room.advisor.profiles()).alias());
        for (String field : List.of(QUESTION, DRAFT, "gpt-6-astra", "xhigh", "订阅", "上架", "公开检索", "Responses 直连")) {
            assertTrue(description.contains(field), field);
        }
        // Inspecting the scope must not delegate work or accept substituted material.
        room.tick();
        assertFalse(Files.exists(home.resolve("profile/send-accounts.json")));
        assertThrows(IllegalArgumentException.class,
                () -> room.execute("ui_click", button.deepCopy().put("text", description + "改动")));
        assertFalse(room.automating());
        assertTrue(calls.isEmpty());
        assertEquals(before, saved());
        try (var stale = channel()) {
            String revision = Stage.revisionOf(room.notebook, before.id());
            stale.previewOpening(before, revision);
            room.advisor.select("gpt-6-astra", "high");
            assertFalse(stale.valid());
            assertThrows(IOException.class, () -> stale.approveOpening(before, revision));
        }
        assertFalse(room.automating());
        assertTrue(calls.isEmpty());
        assertEquals(before, saved());

        room.advisor.logout(owner);
        assertTrue(room.input("ui_click", button).path("ok").asBoolean());
        assertEquals("SETTINGS", room.state().path("screen").textValue());
        assertTrue(prompts.isEmpty());
        assertTrue(calls.isEmpty());
    }

    @Test void resumingAnOpeningBindsTheExactUnverifiedSummaryToThePreview() throws Exception {
        String summary = "Previous tree estimate remains to be checked.";
        var revision = Stage.revisionOf(room.notebook, room.paper.id());
        var policy = room.notebook.rules().snapshot(1, RuleLoader.Role.COORDINATOR).digest();
        var pending = saved().dispatch(revision, policy);
        room.checkpoint(pending.finish(pending.pending().id(), new StepReport(revision, summary,
                StepReport.Meaning.INCOMPLETE, summary, List.of("private unfinished work"), List.of())));
        var file = home.resolve("math_research_public/opening.md");
        Files.writeString(file, "Revised policy");
        try (var prior = channel()) {
            assertFalse(room.authorizationText(room.run, 70, prior).contains(summary));
            Files.writeString(file, "Synthetic opening rule");
            assertThrows(IOException.class, () -> prior.approveOpening(room.run, revision));
        }
        assertFalse(room.automating());
        assertTrue(calls.isEmpty());

        var current = authorizationText();
        assertTrue(current.contains("上轮开题线索（未核实）\n" + summary));
        assertFalse(current.contains("private unfinished work"));
        StudioUsageNotice.remember(room.profile);
        clickStart();
        assertTrue(received.await(15, TimeUnit.SECONDS), () -> room.message);
        settle(Status.BLOCKED);
        assertEquals(1, calls.size());
        assertEquals(summary, JSON.readTree(calls.getFirst().input()).path("上轮开题线索（未核实）").textValue());
    }

    @Test void derivativeApprovalShowsOnlyTheInstructionsSentForTheNewTarget() throws Exception {
        String previous = "原题只研究路径图。";
        String current = "新题扩展到所有树。";
        press("desk");
        var pending = saved().instruct("original", previous).dispatch("v1", "opening");
        var overlap = new StepReport.Receipt(StepReport.Check.OVERLAP, "v1", "check", "paper §5");
        room.checkpoint(pending.finish(pending.pending().id(), new StepReport("v1", "已有前作覆盖。",
                StepReport.Meaning.COLLISION, "已有前作覆盖。", List.of(), List.of(overlap))));
        press("research_record");
        var decision = preview("manual_review");
        decision.accept().accept(decision.text().replaceFirst("选择=", "选择=A"));
        assertEquals(Action.DERIVE, saved().history().getLast().action());
        press("desk");
        instruct(current);
        instruct(STEER);
        assertEquals(List.of(previous, current, STEER),
                saved().instructions().stream().map(ResearchRun.Instruction::text).toList());

        var approval = authorizationText();
        assertFalse(approval.contains(previous));
        assertTrue(approval.contains(current + "\n" + STEER));
        assertTrue(calls.isEmpty());
        StudioUsageNotice.remember(room.profile);
        clickStart();
        assertTrue(received.await(15, TimeUnit.SECONDS), () -> room.message);
        // The synthetic answer has no independently archived derivative goal.
        settle(Status.COLLISION);
        assertEquals(1, calls.size());
        var input = calls.getFirst().input();
        assertFalse(input.contains(previous));
        var task = JSON.readTree(input);
        assertEquals(JSON.createArrayNode(), task.path("玩家补充指令"));
        var messages = task.path("玩家对话（待答复，不自动改变研究要求）");
        assertEquals(2, messages.size());
        assertEquals(List.of(current, STEER), messages.findValuesAsText("text"));
        assertEquals(saved().openMessages().stream().map(ResearchRun.Instruction::id).toList(),
                messages.findValuesAsText("message_id"));
    }

    @Test void paperModelPinIsPreviewedAndSentWithoutChangingOtherResearch() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> press("paper_models"));
        try (var old = channel()) {
            assertTrue(old.valid());
            var form = preview("paper_models");
            assertTrue(form.text().contains("1 开题=继承"));
            form.accept().accept(form.text().replace("1 开题=继承", "1 开题=1 high"));
            assertFalse(old.valid());
        }
        assertEquals("high", room.models.resolve(room, room.paper.id(), 1).effort(), () -> room.message);
        assertEquals("xhigh", room.models.resolve(room, room.paper.id(), 2).effort());
        assertEquals("xhigh", room.models.resolve(room, "", 0).effort());
        assertFalse(room.automating());
        assertTrue(calls.isEmpty());
        String approved = authorizationText();
        assertTrue(approved.contains("第 1 步　gpt-6-astra · high"));
        assertTrue(approved.contains("第 2 至 7 步　gpt-6-astra · xhigh"));
        start();
        settle(Status.BLOCKED);
        assertEquals("high", calls.getFirst().body().at("/reasoning/effort").textValue());
        assertEquals("xhigh", room.advisor.effort());
    }

    @Test void deskStartsWithTheSameGoalWithoutDispatchingOnOpen() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> press("target_rate"));
        assertEquals("70%", preview("target_rate").text());
        preview("target_rate").accept().accept("65%");
        var scope = authorizationText();
        assertTrue(scope.contains("目标 65%"));
        assertTrue(calls.isEmpty());
        press("desk");
        assertThrows(IllegalArgumentException.class, () -> press("auto_start"));
        assertEquals(scope, authorizationText());
        assertTrue(calls.isEmpty());
        start();
        assertFalse(shown("target_rate"));
        assertTrue(shown("desk_input"));
        assertEquals(Status.BLOCKED, settle(Status.BLOCKED).status());
        assertFalse(shown("auto_start"));
        assertFalse(shown("desk_retry"));
        assertTrue(shown("desk_input"));
        assertTrue(StudioDeskEntries.build(room).stream().anyMatch(row -> row.text().contains("发送后自动继续")));
        press("research_record");
        assertTrue(shown("manual_review"));
    }

    @Test void answeringAPlayerChoiceContinuesThisPaperWithoutASecondClick() throws Exception {
        start();
        var waiting = settle(Status.BLOCKED);
        assertTrue(com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.awaitingChoice(waiting));
        press("desk");
        instruct(STEER);
        var next = settle(Status.BLOCKED);
        assertEquals(2, next.used());
        assertEquals(2, calls.size());
        assertTrue(calls.getLast().input().contains(STEER));
        assertEquals(1, next.instructions().size());
    }

    @Test void approvedRoundDisplaysProgressThenStopsOnThePersistedBlocker() throws Exception {
        start();
        var result = settle(Status.BLOCKED);
        assertEquals(1, calls.size());
        assertEquals(1, result.used());
        assertEquals(Action.BLOCK, result.history().getLast().action());
        assertTrue(result.gaps().contains("核对原文"));
        var report = room.budget.report(room.paper.id());
        assertTrue(report.contains("输入 128，输出 43"));
        assertFalse(report.contains(QUESTION));
        assertFalse(report.contains(owner.toString()));
        assertTrue(shown("manual_review"));
        assertFalse(shown("auto_start"));
        assertEquals(1, room.state().path("versions").intValue());
    }

    @Test void onlyNativeInputMayChatDuringADelegationAndItDoesNotInvalidateTheLiveReply() throws Exception {
        start();
        press("desk");
        assertThrows(IllegalArgumentException.class, () -> room.execute("instruct",
                JSON.createObjectNode().put("text", "MCP_ONLY")));
        assertThrows(IllegalArgumentException.class, () -> room.execute("save_draft",
                JSON.createObjectNode().put("title", "Trees").put("body", "MCP_ONLY")));
        assertTrue(saved().instructions().isEmpty());
        instruct(STEER);
        assertEquals(STEER, saved().instructions().getFirst().text());
        press("research_record");
        var result = settle(Status.BLOCKED);
        assertEquals(1, calls.size());
        assertFalse(calls.getFirst().input().contains(STEER));
        assertFalse(calls.getFirst().input().contains("MCP_ONLY"));
        assertEquals(1, result.used());
        assertEquals(0, result.requirementCount());
        assertEquals(List.of(STEER), result.openMessages().stream().map(ResearchRun.Instruction::text).toList());
        assertTrue(result.history().stream().noneMatch(e -> e.action() == Action.QUARANTINE));
        assertEquals(Action.BLOCK, result.history().getLast().action());
    }

    private StepReport assertHeld(ResearchRun result) {
        assertEquals(1, calls.size());
        assertEquals(1, result.step());
        assertEquals(1, result.used());
        assertEquals(Status.BLOCKED, result.phase());
        var last = result.history().getLast();
        assertEquals(Action.BLOCK, last.action());
        assertEquals(StepReport.Meaning.BLOCKED, last.report().meaning());
        assertTrue(last.report().receipts().isEmpty());
        assertTrue(last.report().localGaps().stream().anyMatch(gap -> gap.contains("未采纳提案")));
        assertEquals(1, room.state().path("versions").intValue());
        return last.report();
    }

    @Test void pauseLetsTheInFlightRequestSettleButResumingDoesNotGrantAnotherTurn() throws Exception {
        start();
        assertTrue(room.input("ui_click", coordinates("pause", false)).path("ok").asBoolean());
        assertEquals(Status.PAUSED, saved().status());
        var report = assertHeld(settle(Status.PAUSED));
        assertEquals("缺少原始资料。", report.reply());
        assertEquals("缺少原始资料。", report.quote());
        assertTrue(report.unresolved().contains("核对原文"));
        press("resume");
        assertFalse(room.automating());
        assertEquals(Status.BLOCKED, saved().status());
        assertFalse(shown("auto_start"));
        assertTrue(shown("manual_review"));
        assertEquals(1, calls.size());
    }

    @Test void resumingBeforeTheReplyDoesNotAuthorizeACompleteProposal() throws Exception {
        answer = """
                {"status":"COMPLETE","summary":"本步工作已完成。","quote":"本步工作已完成。","gaps":[],"data":{}}
                """;
        start();
        press("pause");
        press("resume");
        assertEquals(Status.PENDING, saved().status());
        var report = assertHeld(settle(Status.BLOCKED));
        assertEquals("本步工作已完成。", report.quote());
        assertFalse(report.positiveConclusion(1));
        assertFalse(shown("auto_start"));
    }

    @Test void pauseAndResumeNeverAuthorizeRepairOfAMalformedEnvelope() throws Exception {
        answer = "{broken";
        start();
        press("pause");
        press("resume");
        var stopped = settle(Status.BLOCKED);
        assertEquals(1, calls.size());
        assertEquals(1, stopped.used());
        assertEquals(Action.INTERRUPT, stopped.history().getLast().action());
        assertNull(stopped.history().getLast().report());
        assertTrue(stopped.gaps().getLast().contains("未请求修正"));
        assertFalse(shown("auto_start"));
    }

    @Test void stoppingFromAnotherSchedulerKeepsTheStopAndTheOriginalConclusion() throws Exception {
        start();
        try (var other = new ResearchScheduler(room.notebook, 1, ready -> fail("Unexpected dispatch"))) {
            other.change(room.paper.id(), ResearchRun::stop);
        }
        var result = settle(Status.STOPPED);
        assertEquals("缺少原始资料。", assertHeld(result).reply());
        assertEquals(Status.BLOCKED, result.resume().status());
        assertFalse(shown("auto_start"));
    }

    @Test void aPauseCannotAuthorizeAnAnswerUnderChangedRules() throws Exception {
        answer = BLOCKED.replace("核对原文", "核对原文 PRIVATE_GAP");
        start();
        var sent = saved().pending();
        press("pause");
        Files.writeString(home.resolve("math_research_public/opening.md"), "Replaced opening rule");
        var paused = settle(Status.PAUSED);
        assertEquals(Status.BLOCKED, paused.phase());
        assertEquals(1, paused.used());
        assertEquals(1, paused.total());
        var interrupted = paused.history().getLast();
        assertEquals(Action.INTERRUPT, interrupted.action());
        assertEquals(sent, interrupted.attempt());
        assertNull(interrupted.report());
        assertEquals(List.of("本轮规范或核准范围已变化，请重新核对后继续。"), paused.gaps());

        press("resume");
        assertEquals(Status.BLOCKED, saved().status());
        assertTrue(shown("manual_review"));
        assertFalse(shown("auto_start"));
        assertFalse(room.automating());
        openTimeline();
        assertTrue(room.report.contains("规范或核准范围已变化"));
        assertFalse(room.report.contains("缺少原始资料") || room.report.contains("PRIVATE_GAP"));
        assertEquals(1, calls.size());
    }
}
