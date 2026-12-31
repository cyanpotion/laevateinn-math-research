package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Offscreen desktop events with synthetic logins, a local catalog and no live research calls. */
@Timeout(60)
final class StudioApprovalJourneyTest {
    private static final String QUESTION = "How many edges does a tree have?";
    private static final String DRAFT = "A singleton tree has no edges.";
    private static final String DISCUSSION = QUESTION + "\n" + DRAFT + "\n" + "Check the opening conditions.\n".repeat(20);
    private static final String FIRST = "Private lab A", SECOND = "Private lab B";
    private static final String RISK = "风险　主笔命令以当前用户权限读写文件，可向外站发送资料。换号后可见本篇已有文件。";

    @TempDir Path home;
    private ResearchSession room;
    private UUID owner, other;
    private ResearchRun initial;
    private byte[] mask;
    private final ArrayDeque<String> accepted = new ArrayDeque<>();

    @BeforeEach void openPaper() throws Exception {
        var profile = home.resolve("profile");
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        Files.writeString(rules.resolve("opening.md"), "Check the opening conditions.");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        room = new ResearchSession(home, profile, true, advisor);
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        room.accounts.refresh.close();
        owner = advisor.addAccount(FIRST);
        other = advisor.addAccount(SECOND);
        advisor.login(owner);
        advisor.login(other);
        follow(owner);
        press("settings");
        room.nativeCapture(() -> fail("Private previews must stay off the automation framebuffer"));
        mask = room.screenshot();
        assertTrue(mask.length > 0);
        press("pool");
        room.execute("add_topic", JSON.createObjectNode().put("title", "Trees").put("question", QUESTION));
        press("start");
        room.execute("save_draft", JSON.createObjectNode().put("title", "Trees").put("body", DRAFT));
        press("research_record");
        initial = room.notebook.run(room.paper.id()).orElseThrow();
        assertEquals(ResearchRun.Status.READY, initial.status());
        var paper = initial.id();
        room.budget.save(paper, room.budget.template(paper).replace("本篇累计请求=不限", "本篇累计请求=0"));
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void follow(UUID expected) {
        assertTrue(room.advisor.followPriority());
        assertEquals(expected, room.advisor.selectedAccount().orElseThrow());
        room.advisor.seedModels(room.advisor.profiles().getFirst(),
                List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
    }

    private void switchAccount() throws IOException {
        room.advisor.moveAccount(other, 0);
        follow(other);
    }

    private void press(String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private JsonNode control(String id) {
        return room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").textValue()))
                .findFirst().orElse(null);
    }

    private ObjectNode nativePoint(String id) {
        var button = control(id);
        assertNotNull(button, () -> id + " on " + room.screen + " " + room.message);
        assertTrue(button.path("nativeOnly").asBoolean(), id);
        var at = JSON.createObjectNode().put("x", button.path("x").intValue()).put("y", button.path("y").intValue());
        assertThrows(IllegalArgumentException.class, () -> press(id), id);
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at), id);
        return at;
    }

    private void click(String id) {
        assertTrue(room.input("ui_click", nativePoint(id)).path("ok").asBoolean(), () -> id + " " + room.message);
    }

    private void key(String name) {
        assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", name)).path("ok").asBoolean(), name);
    }

    private void privatePreview() throws IOException {
        assertTrue(room.approval.showing(), () -> room.message);
        var state = room.state();
        assertTrue(state.path("shortcuts").isEmpty());
        assertTrue(state.path("controls").valueStream().allMatch(c ->
                c.path("nativeOnly").asBoolean() && c.path("id").asText().startsWith("approval_")));
        assertNotNull(control("approval_cancel"));
        nativePoint("approval_confirm");
        for (String text : List.of(FIRST, SECOND, owner.toString(), other.toString(), initial.id(),
                "same@example.test", "gpt-6-astra", QUESTION, DRAFT)) {
            assertFalse(state.toString().contains(text), text);
        }
        assertArrayEquals(mask, room.screenshot());
        assertFalse(room.researchInProgress());
    }

    private void unchanged(UUID bound) throws IOException {
        assertFalse(room.approval.showing());
        assertNull(control("approval_confirm"));
        assertFalse(room.researchInProgress());
        assertEquals(initial, room.run);
        assertEquals(initial, room.notebook.run(initial.id()).orElseThrow());
        assertEquals(DRAFT, room.notebook.draft(initial.id()).orElseThrow().body());
        assertEquals(bound, room.consent.binding(initial.id()));
        assertTrue(BudgetLog.load(room.profile).receipts().isEmpty());
    }

    // Individual transmissions still have a paged preview and a separate rebind confirmation.
    // Starting automatic research bypasses these panels and cannot rebind an existing paper.
    private void previewTransmission() throws IOException {
        room.accountUpdate(() -> assertDoesNotThrow(() -> room.consent.request(room,
                room.review("核对本次发送", false), initial.id(), "论文讨论", DISCUSSION, accepted::add)));
        room.tick();
        privatePreview();
        assertTrue(accepted.isEmpty());
    }

    @Test void deskPreviewLocksAutomationWhileLocalArrowsPageAndEscapeCancels() throws Exception {
        press("desk");
        nativePoint("auto_start");
        previewTransmission();
        for (String key : List.of("ENTER", "SPACE", "RIGHT", "ESCAPE")) {
            assertThrows(IllegalArgumentException.class,
                    () -> room.execute("ui_key", JSON.createObjectNode().put("key", key)));
        }
        // These commands would normally edit the current paper directly from the desk.
        assertThrows(IllegalArgumentException.class,
                () -> room.execute("instruct", JSON.createObjectNode().put("text", "MCP_ONLY")));
        assertThrows(IllegalArgumentException.class, () -> room.execute("save_draft",
                JSON.createObjectNode().put("title", "Trees").put("body", "MCP_ONLY")));
        assertNull(control("approval_back"));
        assertNotNull(control("approval_next"));
        key("RIGHT");
        assertNotNull(control("approval_back"));
        privatePreview();
        key("LEFT");
        assertNull(control("approval_back"));
        key("DOWN");
        assertNotNull(control("approval_back"));
        key("UP");
        assertNull(control("approval_back"));
        click("approval_next");
        click("approval_back");
        assertNull(control("approval_back"));
        key("ESCAPE");
        assertEquals(ResearchSession.Screen.DESK, room.screen);
        assertTrue(accepted.isEmpty());
        unchanged(null);
    }

    @Test void changedPriorityCannotInheritAnOpenApproval() throws Exception {
        try (var channel = new StudioChannel(room, initial.id(), room.profile, 70, 1)) {
            assertTrue(channel.valid());
            previewTransmission();
            switchAccount();
            assertFalse(channel.valid());
        }
        click("approval_confirm");
        assertTrue(accepted.isEmpty());
        unchanged(null);
    }

    @Test void ordinaryOpeningDisclosesUnlimitedRoundsAndHonorsSeparateRequestBudget() throws IOException {
        assertTrue(initial.unlimited());
        try (var channel = new StudioChannel(room, initial.id(), room.profile, 70, 1)) {
            String text = room.authorizationText(initial, 70, channel);
            assertTrue(text.contains(RISK));
            assertTrue(text.contains("每篇论文的工作目录会保留到后续轮次，重启后也不会清空"));
            assertTrue(text.contains("独立审稿和盲核无 Shell") && text.contains("离线隔离环境"));
            assertFalse(text.contains("仅限本轮隔离副本"));
            assertTrue(text.contains("本步已用 0 轮"));
            assertTrue(text.contains("每步轮次不限"));
            assertTrue(text.contains("每次请求都可能消耗订阅用量"));
            assertTrue(text.contains("同一版论文的两轮评分有分歧"));
            assertTrue(text.contains("独立审稿人不会收到上轮原分和评分依据"));
            assertFalse(text.contains("-1 轮"));
            assertFalse(text.contains("达到本组轮次上限"));
        }
        unchanged(null);
    }

    @Test void singleAndBatchPinTheRiskAboveLongAliasesWithoutChangingTheApprovedMaterial() throws IOException {
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            assertEquals(List.of(RISK), StudioTransferPanel.wrap(canvas.metrics(18), RISK));
            String title = "仅本次 · 账号「" + "研究室".repeat(240) + "」\n" + StudioBudget.RESEARCH_COST;
            String payload = StudioApproval.researchLimits(1, true) + "\n题面\n" + RISK + "\n";
            assertTrue(payload.startsWith(RISK + "\n"));
            for (String heading : List.of("委托自动研究", "批量委托")) {
                var expected = new StudioApprovalPanel(heading, RISK + "\n" + title,
                        payload.substring(RISK.length() + 1), false);
                expected.paint(canvas);
                int[] pinned = canvas.frame.getRGB(78, 181, 766, 66, null, 0, 766);
                expected.turn(Integer.MAX_VALUE);
                expected.paint(canvas);
                int[] last = canvas.frame.getRGB(78, 264, 766, 367, null, 0, 766);
                var approval = new StudioApproval(null, room.profile);
                var accepted = new ArrayDeque<String>();
                approval.review(heading, title, payload, false, accepted::add);
                approval.paint(canvas);
                assertArrayEquals(pinned, canvas.frame.getRGB(78, 181, 766, 66, null, 0, 766));
                while (canvas.find("approval_next") != null) {
                    approval.press(room, "approval_next");
                    approval.paint(canvas);
                }
                assertArrayEquals(pinned, canvas.frame.getRGB(78, 181, 766, 66, null, 0, 766));
                assertArrayEquals(last, canvas.frame.getRGB(78, 264, 766, 367, null, 0, 766));
                assertTrue(accepted.isEmpty());
                approval.press(room, "approval_confirm");
                assertEquals(List.of(payload), List.copyOf(accepted));
            }
        } finally {
            canvas.g.dispose();
        }
    }

    @Test void handoffShowsFileAccessAndNetworkRiskOnTheFirstPageEvenWithExtraNotices() throws IOException {
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        var run = ResearchRun.start(initial.id(), 4, 2);
        try (var channel = new StudioChannel(room, run.id(), room.profile, 70, 4)) {
            String payload = room.authorizationText(run, 70, channel);
            assertEquals(payload.indexOf(RISK), payload.lastIndexOf(RISK));
            for (var mode : StudioExecution.Mode.values()) {
                String summary = "原账号的证明草稿无法核对，本次不附带。\n原账号已手动禁用。请确认已核对用量及接手账号权限。\n"
                        + StudioHandoff.researchSummary(mode, 4);
                var layout = new StudioPreviewLayout();
                layout.prepare(canvas.metrics(18), summary, payload, null);
                String firstPage = String.join("", layout.rows().stream().limit(10).toList());
                assertTrue(firstPage.contains(RISK));
                assertTrue(firstPage.contains("即使不附带原账号的证明草稿，新账号仍可查看工作目录中的已有文件"));
            }
        } finally {
            canvas.g.dispose();
        }
        unchanged(null);
    }

    @Test void previewLimitsAutomaticExtensionsToRepairableChecksInThisDelegation() throws IOException {
        for (int step : List.of(1, 4, 5, 6, 7)) {
            var run = ResearchRun.start(initial.id(), step, 2);
            try (var channel = new StudioChannel(room, run.id(), room.profile, 70, step)) {
                String text = room.authorizationText(run, 70, channel);
                assertTrue(text.contains("第 1 组最多 2 轮，已用 0 轮。新组默认 2 轮。"));
                assertTrue(text.contains("预算不足、权限变化、撞题、遇到无法继续的阻碍或你暂停时会停下"));
                assertTrue(text.contains("暂停时保留进度。重启后遇到未结请求会先核对回执。"));
                assertTrue(text.contains("回到本篇研究对话插话"));
                assertFalse(text.contains("暂停后恢复或重启游戏须再次授权"));
                assertFalse(text.contains("原样确认即开始"));
                assertEquals(step == 4, text.contains("即使不附带原账号的证明草稿"));
                assertFalse(text.contains("次数用尽会停下"));
                assertEquals(step == 7, text.contains("第 7 步达到本组轮次上限会停下"));
                for (String term : List.of("第 4、6 步未通过且可修复时", "第 5 步已保存独立审稿表", "自动续组重新检索", "本组轮次用尽后自动续组，直至通过",
                        "必要时自动回第 4 步补验，通过后返回原步骤", "也会为补验续组", "其他步骤达到本组轮次上限会停下",
                        "续组不增加预算，也不扩大授权范围", "独立审稿（含补审）交表后",
                        "主笔会收到上轮审稿编号、分歧项的原分和依据", "两轮原分保留", "独立审稿人不会收到上轮原分和评分依据")) {
                    assertEquals(step < 7, text.contains(term), term);
                }
                assertTrue(text.indexOf("预算不足、权限变化") < text.indexOf("执行方式　"));
            }
        }
        unchanged(null);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void eitherBlindSearchOrFinalReviewMayUseTheLastBudgetSlot(boolean search) throws Exception {
        var local = new ResearchProvider() {
            @Override public String id() { return "test"; }
            @Override public String label() { return "Test"; }
            @Override public Set<Capability> capabilities() { return Set.of(Capability.WEB_SEARCH); }
            @Override public Session open(Request request) {
                assertNull(request.tools());
                return new Session() {
                    @Override public Result execute(Control control) {
                        return new Result("checked", request.search() ? List.of("https://example.org/topic") : List.of(), 2, 1);
                    }
                    @Override public void close() {}
                };
            }
        };
        var id = initial.id();
        room.budget.save(id, room.budget.template(id).replace("本篇累计请求=0", "本篇累计请求=3"));
        try (var channel = new StudioChannel(room, id, room.profile, 70, 1, new ResearchRoutes(List.of(local)))) {
            var approval = room.authorizationText(initial, 70, channel);
            assertTrue(approval.startsWith("研究原则　正常情况下，玩家应该可以从开题一直放手到论文完成。\n"));
            boolean available = com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler.available();
            assertEquals(!available, approval.contains("尚未找到可用的 pdfLaTeX"));
            assertTrue(approval.startsWith(StudioResearch.authorizationHeading(1) + "\n"));
            for (int step = 2; step <= 6; step++)
                assertEquals(!available, StudioResearch.authorizationHeading(step).contains("消耗订阅用量"));
            assertEquals(StudioResearch.PRINCIPLE, StudioResearch.authorizationHeading(7));
            assertTrue(channel.carryRegisteredSources());
            assertTrue(approval.contains(StudioResearch.SOURCE_CONSENT));
            for (String term : List.of("第 4 步", "第 6 步先盲核再对照", "通过本机验收", "独立只读模型复核",
                    "最多再修正 10 次", "独立请求号", "本机请求预算", "订阅用量", "不另计研究轮次")) {
                assertTrue(approval.contains(term), term);
            }
            var message = new Message("Review.", DRAFT);
            channel.sendObserved(UUID.randomUUID(), message, true, true, 6);
            channel.sendObserved(UUID.randomUUID(), message, true, false, 6);
            channel.sendObserved(UUID.randomUUID(), message, search, true, 6);
            assertThrows(IOException.class, () -> channel.sendObserved(UUID.randomUUID(), message, true, false, 6));
            assertThrows(IOException.class, () -> channel.sendObserved(UUID.randomUUID(), message, false, true, 6));
        }
        var receipts = BudgetLog.load(room.profile).receipts();
        assertEquals(List.of("independent", "coordinator", "independent"),
                receipts.stream().map(r -> r.request().role()).toList());
        assertEquals(3, receipts.stream().map(r -> r.request().requestId()).distinct().count());
    }

    private void prepareAccountChange() throws IOException {
        // Establish the previous paper binding through the consent store, without dispatching a turn.
        var approvals = new ArrayDeque<ResearchSession.Edit>();
        room.consent.request(room.advisor::profiles, (title, body, accept) -> approvals.add(accept),
                reason -> fail(reason), initial.id(), "讨论", DRAFT, approved -> assertEquals(DRAFT, approved));
        approvals.remove().accept(DRAFT);
        switchAccount();
        unchanged(owner);
    }

    private void openSecondConfirmation() throws IOException {
        previewTransmission();
        var first = nativePoint("approval_confirm");
        assertTrue(room.input("ui_click", first).path("ok").asBoolean());
        privatePreview();
        // Releasing twice at the original button cannot authorize another account.
        assertTrue(room.input("ui_click", first).path("ok").asBoolean());
        privatePreview();
        assertEquals(owner, room.consent.binding(initial.id()));
    }

    @Test void replacingTheLoginDuringTheSecondConfirmationPreservesTheOriginalOwner() throws Exception {
        prepareAccountChange();
        openSecondConfirmation();
        room.advisor.login(other);
        click("approval_confirm");
        assertTrue(accepted.isEmpty());
        unchanged(owner);
    }

    @Test void startingCannotRebindAndConfirmingAnAccountChangeCannotStartResearch() throws Exception {
        prepareAccountChange();
        click("auto_start");
        assertTrue(room.message.contains("已关联其他账号"), () -> room.message);
        unchanged(owner);
        openSecondConfirmation();
        click("approval_cancel");
        assertTrue(accepted.isEmpty());
        unchanged(owner);
        openSecondConfirmation();
        click("approval_confirm");
        assertEquals(List.of(DISCUSSION), List.copyOf(accepted));
        unchanged(other);
        click("auto_start");
        assertFalse(room.approval.showing());
        assertEquals(other, room.consent.binding(initial.id()));
        while (room.researchInProgress()) {
            room.tick();
            Thread.sleep(10);
        }
        room.tick();
        var stopped = room.notebook.run(initial.id()).orElseThrow();
        assertEquals(ResearchRun.Status.BLOCKED, stopped.status(), () -> room.message);
        assertTrue(stopped.gaps().stream().anyMatch(gap -> gap.contains("预算")));
        assertEquals(0, stopped.used());
        assertTrue(BudgetLog.load(room.profile).receipts().isEmpty());
    }
}
