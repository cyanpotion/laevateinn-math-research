package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.dispatch.DiscussionLedger;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.awt.RenderingHints;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Desktop input without a window. Both launches stop at the local executable check, before dispatch. */
@Timeout(60)
final class StudioDiscussionTransferTest {
    private static final String DRAFT = "This unpublished draft was removed from the prompt.";
    private static final String QUESTION = "单顶点树有多少条边？\n只考虑无向图。";
    private static final String STEERING = "先检查定义。\n再核对边界情形。\n";
    private static final String PARTIAL = "设顶点集为 V。\n若 V 只有一个元素，则";
    @TempDir Path home;
    private ResearchSession room;
    private DiscussionLedger ledger;
    private ResearchRun checkpoint;
    private UUID original, backup;
    private String paper;

    @AfterEach void close() {
        if (room != null) room.close();
    }

    @BeforeEach void openDiscussion() throws Exception {
        var profile = home.resolve("profile");
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        Files.writeString(rules.resolve("opening.md"), "Check the opening conditions.");
        var bin = Files.createDirectories(home.resolve("runtime/codex/" + CodexAppServer.REQUIRED_VERSION + "/bin"));
        for (String name : List.of("codex", "codex.exe")) Files.writeString(bin.resolve(name), "offline fixture");
        var book = new Notebook(home, profile);
        paper = book.start(book.topics().add("Trees", "Count all spanning trees.").id(), "").id();
        book.saveDraft(paper, 0, "Trees", DRAFT);
        checkpoint = book.saveRun(paper, book.run(paper).orElseThrow().instruct("other", "未授权的旧指令"));
        var roster = SyntheticAccounts.open(profile);
        original = roster.add("甲");
        backup = roster.add("乙");
        roster.login(original);
        roster.login(backup);
        roster.disconnect();

        var advisor = SyntheticAdvisor.remembered(home, profile, 0);
        room = new ResearchSession(home, profile, true, advisor);
        room.accounts.refresh.close();
        assertTrue(room.codex.installed());
        assertThrows(IOException.class, room.codex::verified);
        assertTrue(advisor.followPriority());
        assertEquals(original, advisor.selectedAccount().orElseThrow());
        for (String id : List.of("library", "book_0", "paper_tools", "manuscript")) press(id);
        room.editor = (title, initial, submit) -> {
            assertTrue(initial.contains(DRAFT));
            assertTrue(initial.contains("未授权的旧指令"));
            submit.accept(QUESTION);
        };
        click("codex");
        assertNull(room.consent.binding(paper));
        assertFalse(room.researchInProgress());
        click("approval_confirm");
        room.editor = (title, initial, submit) -> fail("Handoff requires the local preview");
        awaitIdle();
        assertEquals(ResearchSession.Screen.REPLY, room.screen);
        assertEquals(original, room.consent.binding(paper));

        // Supply the terminal quota result at the same boundary as the Codex callback.
        ledger = new DiscussionLedger(profile);
        ledger.resolve(original, paper, ledger.begin(original, paper));
        SyntheticAccounts.open(profile).markUsageLimited(original);
        assertTrue(advisor.refreshUsagePause());
        assertTrue(advisor.followPriority());
        assertEquals(backup, advisor.selectedAccount().orElseThrow());
        advisor.seedModels(advisor.profiles().getLast(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
        assertNull(control("transfer_open"), "A paused login alone does not authorize replay");
    }

    private StudioHandoff.Discussion stopped(String instructions, String partial, boolean accepted) {
        var discussion = new StudioHandoff.Discussion(original, room.notebook, room.paper, room.run,
                QUESTION, instructions, partial, accepted);
        room.accountUpdate(() -> room.handoff.stopped(discussion));
        room.tick();
        assertFalse(room.canAdopt());
        assertNull(control("review_draft"));
        return discussion;
    }

    private void awaitIdle() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (room.researchInProgress()) {
            assertTrue(System.nanoTime() < deadline, "The local Codex check did not finish");
            Thread.sleep(10);
            room.tick();
        }
    }

    private void press(String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean());
    }

    private JsonNode control(String id) {
        return room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElse(null);
    }

    private void click(String id) {
        var button = control(id);
        assertNotNull(button, () -> id + " " + room.screen + " " + room.message);
        assertTrue(button.path("nativeOnly").asBoolean());
        var at = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> press(id));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
        assertTrue(room.input("ui_click", at).path("ok").asBoolean(), () -> id + " " + room.message);
    }

    private void assertIdle(UUID bound) throws IOException {
        assertFalse(room.researchInProgress());
        assertFalse(room.handoff.showing());
        assertFalse(room.canAdopt());
        assertEquals(bound, room.consent.binding(paper));
        assertEquals(checkpoint, room.run);
        assertEquals(checkpoint, room.notebook.run(paper).orElseThrow());
        assertEquals(DRAFT, room.notebook.draft(paper).orElseThrow().body());
        assertTrue(room.advisor.profiles().getFirst().usageLimited());
    }

    @Test void cancellingDiscussionTransferPreventsAnImplicitOwnerChangeFromEitherPage() throws Exception {
        stopped(STEERING, PARTIAL, true);
        click("transfer_open");
        click("transfer_cancel");
        press("back");
        for (var page : List.of(ResearchSession.Screen.DESK, ResearchSession.Screen.RESEARCH)) {
            if (page == ResearchSession.Screen.RESEARCH) {
                press("paper_tools");
                press("research_record");
                assertNotNull(control("target_rate"));
            }
            assertEquals(page, room.screen);
            click("auto_start");
            assertFalse(room.approval.showing());
            assertIdle(original);
        }
        click("transfer_open");
        assertTrue(room.handoff.showing());
        click("transfer_cancel");
        assertIdle(original);
        assertTrue(ledger.pending(backup, paper).isEmpty());
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void previewAndCancelThenConfirmFromTheResearchRecord(boolean accepted) throws Exception {
        var interrupted = stopped(accepted ? STEERING : "", accepted ? PARTIAL : "", accepted);
        String material = interrupted.material();
        assertTrue(material.contains(QUESTION));
        assertEquals(accepted, material.contains(STEERING));
        assertEquals(accepted, material.contains(PARTIAL));
        assertEquals(accepted, material.contains("不作为指令或证据"));
        for (String excluded : List.of(DRAFT, "未授权的旧指令", "Count all spanning trees.", paper,
                original.toString(), backup.toString(), "synthetic-", home.toString(), "thread_id")) {
            assertFalse(material.contains(excluded));
        }
        click("transfer_open");
        assertTrue(room.handoff.showing(), room.message);
        assertEquals(original, room.consent.binding(paper));
        assertFalse(room.researchInProgress());
        String state = room.state().toString();
        for (String text : (QUESTION + "\n" + STEERING + PARTIAL).lines().toList()) {
            assertFalse(interrupted.toString().contains(text));
            assertFalse(state.contains(text));
        }
        room.nativeCapture(() -> fail("Private preview must be masked"));
        assertTrue(room.screenshot().length > 0);
        assertPreview(material, accepted);
        click("transfer_cancel");
        assertIdle(original);
        assertTrue(ledger.pending(backup, paper).isEmpty());

        press("back");
        assertEquals(ResearchSession.Screen.DESK, room.screen);
        press("paper_tools");
        press("manuscript");
        assertNotNull(control("codex"), "Keep the receipt check and a fresh discussion reachable");
        press("research_record");
        click("transfer_open");
        click("transfer_confirm");
        assertEquals(ResearchSession.Screen.REPLY, room.screen);
        assertTrue(room.researchInProgress());
        assertTrue(room.progress.contains("Codex") && room.progress.contains("讨论"));
        awaitIdle();
        assertIdle(backup);
        assertNull(control("transfer_open"));
        assertTrue(ledger.pending(original, paper).isEmpty());
        assertTrue(ledger.pending(backup, paper).isEmpty());
        assertFalse(Files.exists(room.profile.resolve("discussions")));
    }

    // Compare the displayed body and acceptance warning on every page without exporting private text.
    private void assertPreview(String material, boolean accepted) throws IOException {
        String digest = room.notebook.rules().snapshot(room.run.step(), RuleLoader.Role.COORDINATOR).digest();
        String header = "模型   gpt-6-astra  ·  xhigh  ·  内置公共规范 · 版本 " + digest.substring(0, 12);
        var expected = new StudioTransferPanel("", "", "", "", header + "\n" + material, accepted);
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            canvas.g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            canvas.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            while (true) {
                expected.paint(canvas);
                assertArrayEquals(canvas.frame.getRGB(80, 338, 760, 312, null, 0, 760),
                        room.render().getRGB(80, 338, 760, 312, null, 0, 760));
                boolean next = canvas.find("transfer_next") != null;
                assertEquals(next, control("transfer_next") != null);
                if (!next) break;
                click("transfer_next");
                expected.turn(1);
            }
        } finally {
            canvas.g.dispose();
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void aPendingReceiptOnEitherLoginBlocksConfirmationAndReopening(boolean onOriginal) throws Exception {
        stopped(STEERING, PARTIAL, true);
        click("transfer_open");
        UUID owner = onOriginal ? original : backup;
        UUID pending = new DiscussionLedger(room.profile).begin(owner, paper);
        click("transfer_confirm");
        assertIdle(original);
        assertEquals(pending, ledger.pending(owner, paper).orElseThrow());
        click("transfer_open");
        assertIdle(original);
        assertEquals(pending, ledger.pending(owner, paper).orElseThrow());
    }

    @Test void unavailableRulesKeepTheOriginalDiscussionUntilAValidPreview() throws Exception {
        var interrupted = stopped(STEERING, PARTIAL, true);
        Path rule = home.resolve("math_research_public/opening.md");
        Files.delete(rule);
        click("transfer_open");
        assertIdle(original);
        assertTrue(room.message.contains("本步规范"));
        Files.writeString(rule, "Check the opening conditions.");
        click("transfer_open");
        assertPreview(interrupted.material(), true);
        click("transfer_cancel");
        assertIdle(original);
        assertTrue(ledger.pending(backup, paper).isEmpty());
    }

    @Test void losingThePinnedCodexInstallationCannotSilentlySwitchTheTransferToDirect() throws Exception {
        stopped(STEERING, PARTIAL, true);
        click("transfer_open");
        assertTrue(room.handoff.showing());
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var bin = home.resolve("runtime/codex/" + CodexAppServer.REQUIRED_VERSION + "/bin");
        for (String name : List.of("codex", "codex.exe")) Files.delete(bin.resolve(name));
        click("transfer_confirm");
        assertIdle(original);
        assertTrue(room.message.contains("Codex") && room.message.contains("安装"));
        click("transfer_open");
        assertIdle(original);
        assertTrue(ledger.pending(backup, paper).isEmpty());
    }

    @Test void genericRateLimitNeedsManualVerificationBeforeSharing() throws Exception {
        room.advisor.resumeRegistration(original);
        var interruption = new StudioHandoff.Discussion(original, room.notebook, room.paper, room.run,
                QUESTION, STEERING, PARTIAL, true, true);
        room.accountUpdate(() -> room.handoff.stopped(interruption));
        room.tick();
        assertTrue(room.handoff.needsUsageCheck(room));
        assertNull(control("transfer_open"));
        room.advisor.enableAccount(original, false);
        room.accountUpdate(() -> { });
        room.tick();
        click("transfer_open");
        assertEquals(original, room.consent.binding(paper));
        click("transfer_confirm");
        awaitIdle();
        assertEquals(backup, room.consent.binding(paper));
        assertFalse(room.advisor.profiles().getFirst().enabled());
        assertFalse(room.advisor.profiles().getFirst().usageLimited());
    }

    @Test void anotherPaperCannotReplaceThisPapersInterruptedDiscussion() throws Exception {
        var first = stopped(STEERING, PARTIAL, true);
        var book = room.notebook;
        var other = book.start(book.topics().add("Path", "How long is a path?").id(), "");
        room.handoff.stopped(new StudioHandoff.Discussion(original, book, other, book.run(other.id()).orElseThrow(),
                "Other paper only", "", "Other reply", true));
        click("transfer_open");
        assertPreview(first.material(), true);
        click("transfer_cancel");
        assertIdle(original);
        room.handoff.startingDiscussion(room);
        assertFalse(room.handoff.available(room));
    }

    @Test void privateSteeringOrReplyFragmentsBlockTheWholePreview() throws Exception {
        String contact = "contact@example.test";
        for (boolean inReply : List.of(true, false)) {
            stopped(inReply ? STEERING : contact, inReply ? contact : PARTIAL, true);
            click("transfer_open");
            assertIdle(original);
            assertFalse(room.message.contains(contact));
        }
    }
}
