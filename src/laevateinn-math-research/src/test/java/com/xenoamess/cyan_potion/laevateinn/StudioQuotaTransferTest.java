package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Headless desktop events with synthetic sign-ins, a seeded catalog and no network traffic. */
@Timeout(60)
class StudioQuotaTransferTest {
    @TempDir Path home;
    private Path profile;
    private ResearchSession room;
    private UUID original, backup;
    private ResearchRun checkpoint;
    private BudgetLog budget;
    private StudioConsent consent;

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void open(Action outcome) throws Exception { open(outcome, 10); }

    private void open(Action outcome, int limit) throws Exception { open(outcome, limit, false); }

    private void open(Action outcome, int limit, boolean ambiguous) throws Exception {
        open(outcome, limit, ambiguous, outcome == Action.REJECT ? 1 : 5);
    }

    private void open(Action outcome, int limit, boolean ambiguous, int step) throws Exception {
        profile = home.resolve("profile");
        ResponsesJourney.selectDirect(profile);
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"],"5":["review.md"]}}
                """);
        Files.writeString(rules.resolve("opening.md"), "Check the opening conditions.");
        Files.writeString(rules.resolve("review.md"), "Review the frozen draft.");
        var book = new Notebook(home, profile);
        var card = book.topics().add("Trees", "How many edges does a tree have?");
        String paper = book.startReviewed(card, "", limit, Notebook.Harness.DIRECT).id();
        String draft = "A singleton tree has no edges.";
        book.saveDraft(paper, 0, "Trees", draft);
        var roster = SyntheticAccounts.open(profile);
        original = roster.add("甲");
        backup = roster.add("乙");
        roster.login(original);
        roster.login(backup);
        roster.select(original);
        consent = new StudioConsent(profile);
        consent.bind(paper, StudioConsent.previewAccount(roster.profiles()), roster::profiles, () -> {});
        var pending = ResearchRun.start(paper, step, limit)
                .dispatch(Stage.revisionOf(book, paper), "initial-rules");
        String id = pending.pending().id();
        checkpoint = book.saveRun(paper, switch (outcome) {
            case REJECT -> pending.reject(id, ambiguous ? ResearchPilot.RATE_LIMIT_GAP : "本轮未受理，请核对账号、模型、订阅和可用额度。");
            case INTERRUPT -> pending.interrupted(id, "本轮已受理但缺完整结果或检索凭据，请检查账号和检索能力。");
            case DISPATCH -> pending;
            case UNKNOWN -> pending.uncertain(id);
            default -> throw new IllegalArgumentException();
        });
        roster.markUsageLimited(original);
        roster.disconnect();

        var advisor = SyntheticAdvisor.remembered(home, profile, 0);
        room = new ResearchSession(home, profile, true, advisor);
        room.accounts.refresh.close();
        room.editor = (title, initial, submit) -> fail("The handoff must stay inside the game");
        assertTrue(advisor.followPriority());
        assertEquals(backup, advisor.selectedAccount().orElseThrow());
        advisor.seedModels(advisor.profiles().getLast(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
        // Let the real scheduler start, but stop at the paper budget before any inference.
        room.budget.save(paper, room.budget.template(paper).replace("本篇累计请求=不限", "本篇累计请求=0"));
        budget = BudgetLog.load(profile);
        for (String action : List.of("library", "book_0", "paper_tools", "research_record")) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", action)).path("ok").asBoolean());
        }
        assertUnchanged();
    }

    @Test void proofAttachmentRequiresANativeChoiceAndStaleConfirmationRollsBackTheBinding() throws Exception {
        open(Action.INTERRUPT, 10, false, 4);
        String id = checkpoint.id(), revision = Stage.revisionOf(room.notebook, id);
        var source = new ProofScratch(profile, id, revision, original.toString(), "DIRECT");
        var recipient = new ProofScratch(profile, id, revision, backup.toString(), "DIRECT");
        source.save(new ProofScratch.Draft("theorem localA : True := by sorry", "", "["));
        click("transfer_open");
        click("transfer_proof");
        assertUnchanged();
        assertTrue(recipient.load().isEmpty());
        click("transfer_cancel");
        assertUnchanged();
        click("transfer_open");
        click("transfer_proof");
        source.save(new ProofScratch.Draft("theorem localA : True := by sorry", "", "[]"));
        click("transfer_confirm");
        assertNull(control("transfer_confirm"));
        assertUnchanged();
        assertTrue(recipient.load().isEmpty());
        recipient.save(new ProofScratch.Draft("", "theorem localB : True := by trivial"));
        click("transfer_open");
        assertNull(control("transfer_proof"));
        click("transfer_cancel");
        assertUnchanged();
    }

    private void openLongProof() throws Exception {
        open(Action.INTERRUPT, 10, false, 4);
        var source = new ProofScratch(profile, checkpoint.id(), Stage.revisionOf(room.notebook, checkpoint.id()),
                original.toString(), "DIRECT");
        source.save(new ProofScratch.Draft("-- Private proof line\n".repeat(10_000), "theorem last : True := by trivial"));
        click("transfer_open");
    }

    @Test void largeProofCanBeRemovedOrCancelledDuringPaginationAndReopened() throws Exception {
        openLongProof();
        var confirm = nativeControl("transfer_confirm");
        click("transfer_proof");
        assertNull(control("transfer_confirm"));
        assertNull(control("transfer_next"));
        assertFalse(room.state().toString().contains("Private proof line"));
        assertTrue(room.input("ui_click", confirm).path("ok").asBoolean());
        click("transfer_proof");
        assertNotNull(control("transfer_confirm"));
        click("transfer_proof");
        assertNull(control("transfer_confirm"));
        assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE")).path("ok").asBoolean());
        assertFalse(room.handoff.showing());
        assertUnchanged();

        click("transfer_open");
        click("transfer_proof");
        assertNull(control("transfer_confirm"));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (control("transfer_confirm") == null && System.nanoTime() < deadline) {
            Thread.sleep(10);
            room.tick();
        }
        assertEquals(confirm, nativeControl("transfer_confirm"));
        click("transfer_next");
        assertNotNull(control("transfer_back"));
        click("transfer_cancel");
        assertUnchanged();
    }

    @Test void staleProofPagesCannotPublishIntoANewChoiceOrApproveBeforeItsFirstFrame() throws Exception {
        openLongProof();
        var canvas = new StudioCanvas();
        var queue = new LinkedBlockingQueue<Runnable>();
        canvas.g = canvas.frame.createGraphics();
        try {
            click("transfer_proof");
            room.handoff.paint(canvas, queue::add);
            var stale = queue.poll(20, TimeUnit.SECONDS);
            assertNotNull(stale);
            click("transfer_proof");
            click("transfer_proof");
            room.handoff.paint(canvas, queue::add);
            var current = queue.poll(20, TimeUnit.SECONDS);
            assertNotNull(current);
            stale.run();
            room.handoff.paint(canvas, queue::add);
            assertNull(canvas.find("transfer_confirm"));
            room.handoff.press(room, "transfer_confirm");
            assertTrue(room.handoff.showing());
            current.run();
            room.handoff.press(room, "transfer_confirm");
            assertTrue(room.handoff.showing());
            assertUnchanged();
            room.handoff.paint(canvas, queue::add);
            assertNotNull(canvas.find("transfer_confirm"));
            assertNotNull(canvas.find("transfer_next"));
            assertNull(canvas.find("transfer_back"));
            assertTrue(queue.isEmpty());
            click("transfer_cancel");
            assertUnchanged();
        } finally {
            canvas.g.dispose();
        }
    }

    private JsonNode control(String id) {
        return room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").textValue()))
                .findFirst().orElse(null);
    }

    private ObjectNode nativeControl(String id) {
        var button = control(id);
        assertNotNull(button, () -> id + " on " + room.screen + " " + room.message);
        ObjectNode at = JSON.createObjectNode().put("x", button.get("x").asInt()).put("y", button.get("y").asInt());
        assertTrue(button.path("nativeOnly").asBoolean());
        assertThrows(IllegalArgumentException.class, () -> room.execute("press", JSON.createObjectNode().put("id", id)));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
        return at;
    }

    private void click(String id) {
        assertTrue(room.input("ui_click", nativeControl(id)).path("ok").asBoolean(), () -> id + " " + room.message);
    }

    private void assertUnchanged() throws IOException {
        assertFalse(room.researchInProgress());
        assertEquals(checkpoint, room.run);
        assertEquals(checkpoint, room.notebook.run(checkpoint.id()).orElseThrow());
        assertEquals(original, consent.binding(checkpoint.id()));
        assertEquals(budget, BudgetLog.load(profile));
    }

    @ParameterizedTest @EnumSource(value = Action.class, names = {"REJECT", "INTERRUPT"})
    void onlyNativeConfirmationCanRecoverAndRedelegateTheSameCheckpoint(Action outcome) throws Exception {
        open(outcome);
        click("transfer_open");
        assertUnchanged();
        room.nativeCapture(() -> fail("The transfer preview is private"));
        assertTrue(room.screenshot().length > 0);
        click("transfer_cancel");
        assertUnchanged();
        assertNull(control("transfer_confirm"));

        click("transfer_open");
        click("transfer_confirm");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (room.researchInProgress() && System.nanoTime() < deadline) {
            room.tick();
            Thread.sleep(10);
        }
        room.tick();
        assertFalse(room.researchInProgress());
        assertNull(control("transfer_confirm"));
        assertEquals(backup, consent.binding(checkpoint.id()));
        assertTrue(room.advisor.profiles().getFirst().usageLimited());
        var after = room.notebook.run(checkpoint.id()).orElseThrow();
        assertEquals(checkpoint.history(), after.history().subList(0, checkpoint.history().size()));
        assertEquals(Action.RECOVER, after.history().get(checkpoint.history().size()).action());
        assertEquals(checkpoint.step(), after.step());
        assertEquals(checkpoint.used(), after.used());
        if (outcome == Action.REJECT) {
            assertEquals(Action.REJECT, after.history().getLast().action());
            assertTrue(after.gaps().stream().anyMatch(gap -> gap.contains("预算")));
        }
        assertEquals(budget, BudgetLog.load(profile));
    }

    @ParameterizedTest @EnumSource(value = Action.class, names = {"DISPATCH", "UNKNOWN"})
    void aUsageStopCannotTurnAnUnsettledRequestIntoATransfer(Action outcome) throws Exception {
        open(outcome);
        assertNotNull(control("reconcile"));
        assertNull(control("transfer_open"));
        assertNull(control("transfer_confirm"));
        assertUnchanged();
    }

    @Test void anAcceptedLastAttemptStillNeedsAGroupDecision() throws Exception {
        open(Action.INTERRUPT, 1);
        assertNotNull(control("manual_review"));
        assertNull(control("transfer_open"));
        assertUnchanged();
    }

    @Test void aDoubleClickOnlyPreviewsAndAnInstructionKeepsTheInterruptedReceipt() throws Exception {
        open(Action.INTERRUPT);
        room.execute("press", JSON.createObjectNode().put("id", "library"));
        room.execute("press", JSON.createObjectNode().put("id", "book_0"));
        String instruction = "Check the base case first.";
        click("desk_input");
        room.chatText(instruction);
        click("desk_send");
        checkpoint = checkpoint.post(new ResearchRun.Instruction(room.run.instructions().getLast().id(),
                instruction, ResearchRun.MessageKind.CHAT, null, null));
        assertUnchanged();
        for (String id : List.of("paper_tools", "research_record")) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean());
        }
        var at = nativeControl("transfer_open");
        room.input("ui_click", at);
        assertNotNull(control("transfer_confirm"));
        assertEquals(Action.INTERRUPT, StudioHandoff.researchStop(room.run));
        // Repeated release at the same position must not approve sharing.
        room.input("ui_click", at);
        assertNotNull(control("transfer_confirm"));
        assertUnchanged();
        room.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE"));
        assertNull(control("transfer_confirm"));
        assertUnchanged();
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void disablingAnAccountOnlyUnlocksManualHandoffAfterAnActualRateLimit(boolean ambiguous) throws Exception {
        open(Action.REJECT, 10, ambiguous);
        room.advisor.resumeRegistration(original);
        room.accountUpdate(() -> { });
        room.tick();
        assertFalse(room.advisor.profiles().getFirst().usageLimited());
        assertNull(control("transfer_open"));
        assertEquals(ambiguous, room.handoff.needsUsageCheck(room));
        room.advisor.enableAccount(original, false);
        room.accountUpdate(() -> { });
        room.tick();
        assertEquals(ambiguous, control("transfer_open") != null);
        if (ambiguous) {
            click("transfer_open");
            click("transfer_cancel");
            assertFalse(room.advisor.profiles().getFirst().enabled());
        }
        assertUnchanged();
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void signingOutTheOriginalLoginInvalidatesAnOpenResearchHandoff(boolean signInAgain) throws Exception {
        open(Action.INTERRUPT);
        click("transfer_open");
        var confirm = nativeControl("transfer_confirm");
        var prior = room.advisor.profiles().getFirst().identity().orElseThrow();
        assertTrue(room.advisor.logout(original));
        assertTrue(room.advisor.profiles().getFirst().identity().isEmpty());
        if (signInAgain) {
            room.advisor.login(original);
            assertNotSame(prior, room.advisor.profiles().getFirst().identity().orElseThrow());
        }
        assertEquals(backup, room.advisor.selectedAccount().orElseThrow());
        assertTrue(room.input("ui_click", confirm).path("ok").asBoolean());
        assertFalse(room.handoff.showing());
        assertUnchanged();
        // A new delegation can still be reviewed without reactivating the original account.
        click("transfer_open");
        click("transfer_cancel");
        assertUnchanged();
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void revokingPrivateRulesVoidsThePreviewEvenIfTheSameLinesAreReapproved(boolean reapprove) throws Exception {
        open(Action.REJECT);
        var library = Files.createDirectory(home.resolve("private-rules"));
        Files.writeString(library.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{"1":["opening.md"]}}
                """);
        Files.writeString(library.resolve("opening.md"), "Private notes\nCheck the base case.");
        var selection = new RuleSelection(home, profile);
        selection.choosePrivate(library);
        selection.approve(selection.preview("opening.md", "2"));
        click("transfer_open");
        var confirm = nativeControl("transfer_confirm");
        var other = new RuleSelection(home, profile);
        other.revoke("opening.md");
        if (reapprove) other.approve(other.preview("opening.md", "2"));
        assertTrue(room.input("ui_click", confirm).path("ok").asBoolean());
        assertFalse(room.handoff.showing());
        assertEquals(reapprove, selection.status().approvals().containsKey("opening.md"));
        assertUnchanged();
    }

    @Test void anotherWindowPausingTheRecipientVoidsThePreview() throws Exception {
        open(Action.INTERRUPT);
        click("transfer_open");
        var confirm = nativeControl("transfer_confirm");
        SyntheticAccounts.open(profile).markUsageLimited(backup);
        room.input("ui_click", confirm);
        assertUnchanged();
    }

    @Test void researchHandoffRequiresTheSameVerifiedPaperRouteAtConfirmation() throws Exception {
        open(Action.REJECT);
        assertEquals(StudioExecution.Mode.DIRECT, room.activePaperMode);
        assertFalse(room.codex.installed());
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.CODEX);
        click("transfer_open");
        assertTrue(room.handoff.showing());
        room.activePaperMode = StudioExecution.Mode.CODEX;
        click("transfer_confirm");
        assertFalse(room.handoff.showing());
        assertUnchanged();
    }

    @Test void thePreviewCannotOverrideANewerStopFromAnotherWindow() throws Exception {
        open(Action.REJECT);
        click("transfer_open");
        var confirm = nativeControl("transfer_confirm");
        var other = new Notebook(home, profile);
        var halted = other.saveRun(checkpoint.id(), checkpoint.stop());
        room.input("ui_click", confirm);
        assertFalse(room.researchInProgress());
        assertEquals(halted, other.run(checkpoint.id()).orElseThrow());
        assertEquals(original, consent.binding(checkpoint.id()));
        assertEquals(budget, BudgetLog.load(profile));
    }
}
