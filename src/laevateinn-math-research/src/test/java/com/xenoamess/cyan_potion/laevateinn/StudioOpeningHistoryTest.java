package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Local authorization only. No model or catalog requests are needed to read an approved opening. */
final class StudioOpeningHistoryTest {
    private static final String ANSWER = "One vertex has degree zero.";
    private static final String DIAGNOSTIC = "Check whether loops are allowed.";
    private static final String SUMMARY = "A boundary case remains.";
    @TempDir Path home;
    private Path profile, policy;
    private ResearchSession room;
    private UUID a, b;
    private String id, revision, rules;
    private ResearchRun ready;

    @BeforeEach void open() throws Exception {
        profile = home.resolve("profile");
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        Path root = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        policy = root.resolve("opening.md");
        Files.writeString(policy, "Review the boundary case.");
        var advisor = SyntheticAdvisor.open(home, profile, (account, browser) -> {});
        room = new ResearchSession(home, profile, false, advisor);
        a = advisor.addAccount("First");
        b = advisor.addAccount("Second");
        advisor.login(a);
        advisor.login(b);
        follow(a);
        var book = room.notebook;
        var card = book.topics().add("Trees", "Count the edges of a tree.");
        id = book.startReviewed(card, "", 10, Notebook.Harness.DIRECT).id();
        revision = Stage.revisionOf(book, id);
        rules = book.rules().snapshot(1, RuleLoader.Role.COORDINATOR).digest();
        ready = book.run(id).orElseThrow();
        room.openQueued(id);
    }

    private void follow(UUID owner) throws IOException {
        assertTrue(room.advisor.followPriority());
        assertEquals(owner, room.advisor.selectedAccount().orElseThrow());
        room.advisor.seedModels(room.advisor.profiles().getFirst(), List.of(new Model("local", "Test", List.of("high"))));
        room.advisor.select("local", "high");
    }

    @AfterEach void close() throws IOException {
        if (room != null) room.close();
        assertTrue(BudgetLog.load(profile).receipts().isEmpty());
    }

    private StudioChannel channel() throws IOException {
        return new StudioChannel(room, id, profile, 70, 1);
    }

    private StageHistory.Opening history(ResearchRun run, String harness) throws IOException {
        return StageHistory.opening(profile, run, revision, rules, a.toString(), harness);
    }

    private ResearchRun record() throws IOException {
        var pending = ready.dispatch(revision, rules);
        UUID request = UUID.randomUUID();
        history(ready, "DIRECT").append(pending, request, ANSWER, DIAGNOSTIC);
        history(ready, "CODEX").append(pending, request, "Other harness", "Other check");
        var report = new StepReport(revision, SUMMARY, StepReport.Meaning.INCOMPLETE, SUMMARY,
                List.of("Check this case."), List.of());
        return room.notebook.saveRun(id, pending.finish(pending.pending().id(), report)
                .withInstructionReceipt(pending.pending(), new ResearchRun.InstructionReceipt(request, true, List.of())));
    }

    @Test void onlyTheExactApprovedHistoryCanReachTheNextOpening() throws Exception {
        var run = record();
        try (var channel = channel()) {
            var preview = room.authorizationText(run, 70, channel);
            assertTrue(preview.contains("上轮开题线索（未核实）\n" + SUMMARY));
            assertTrue(preview.contains(ANSWER));
            assertTrue(preview.contains(DIAGNOSTIC));
            assertFalse(preview.contains("Other harness"));
            assertFalse(preview.contains(a.toString()));
            assertFalse(preview.contains(run.history().getLast().instructionReceipt().coordinator().toString()));
            assertEquals(preview, room.authorizationText(run, 70, channel));
            assertTrue(channel.openingHistory().isEmpty());
            assertFalse(channel.allowsOpeningSummary(SUMMARY));
            channel.approveOpening(run, revision);
            var approved = channel.openingHistory().orElseThrow();
            assertTrue(channel.allowsOpeningSummary(SUMMARY));
            assertFalse(channel.allowsOpeningSummary("Different summary"));
            assertSame(approved, channel.openingHistory().orElseThrow());
            var transcript = approved.transcript(run.dispatch(revision, rules)).text();
            assertTrue(transcript.contains(ANSWER));
            assertTrue(preview.contains(transcript));
            room.advisor.moveAccount(b, 0);
            follow(b);
            assertThrows(IOException.class, channel::openingHistory);
        }
        try (var replacement = channel()) {
            var text = room.authorizationText(run, 70, replacement);
            assertFalse(text.contains(ANSWER));
            assertFalse(text.contains(DIAGNOSTIC));
            replacement.approveOpening(run, revision);
            assertTrue(replacement.openingHistory().orElseThrow().preview().isEmpty());
        }
    }

    @Test void editsAndRuleChangesRequireNewApprovalAndHideOldResults() throws Exception {
        var run = record();
        try (var channel = channel()) {
            assertTrue(room.authorizationText(run, 70, channel).contains(ANSWER));
            Files.writeString(policy, "Updated policy.");
            assertThrows(IOException.class, () -> channel.approveOpening(run, revision));
            assertTrue(channel.openingHistory().isEmpty());
        }
        try (var changed = channel()) {
            assertFalse(room.authorizationText(run, 70, changed).contains(ANSWER));
        }
        Files.writeString(policy, "Review the boundary case.");
        try (var beforeEdit = channel()) {
            assertTrue(room.authorizationText(run, 70, beforeEdit).contains(ANSWER));
            room.notebook.saveDraft(id, 0, "Trees", "The vertex set is nonempty.");
            assertThrows(IOException.class, () -> beforeEdit.approveOpening(run, revision));
        }
        try (var changed = channel()) {
            assertFalse(room.authorizationText(run, 70, changed).contains(ANSWER));
        }
    }

    @Test void anotherWindowAppendingAnAnswerInvalidatesTheDisplayedSnapshot() throws Exception {
        var run = record();
        try (var channel = channel()) {
            assertTrue(room.authorizationText(run, 70, channel).contains(ANSWER));
            history(run, "DIRECT").append(run.dispatch(revision, rules), UUID.randomUUID(), "Later answer", "Later check");
            assertThrows(IOException.class, () -> room.authorizationText(run, 70, channel));
            assertThrows(IOException.class, () -> channel.approveOpening(run, revision));
            assertTrue(channel.openingHistory().isEmpty());
        }
    }

    @Test void approvalForABlockedPaperSurvivesRecoveryButNeverInheritsTheOtherOwnersHistory() throws Exception {
        var pending = record().dispatch(revision, rules);
        var blocked = room.notebook.saveRun(id, pending.interrupted(pending.pending().id(), "Interrupted"));
        room.advisor.moveAccount(b, 0);
        follow(b);
        try (var recipient = channel()) {
            String preview = room.authorizationText(blocked, 70, recipient);
            assertFalse(preview.contains(ANSWER) || preview.contains(DIAGNOSTIC) || preview.contains(SUMMARY));
            var recovered = room.notebook.saveRun(id, blocked.recover());
            recipient.approveOpening(recovered, revision);
            assertTrue(recipient.openingHistory().orElseThrow().transcript(recovered.dispatch(revision, rules))
                    .text().isEmpty());
        }
    }

    @Test void privateMaterialCannotEnterThePreviewThroughAnOldSummaryOrTheNewHistory() throws Exception {
        var pending = ready.dispatch(revision, rules);
        String privateText = "Contact researcher@example.test before publication.";
        var history = history(ready, "DIRECT");
        assertThrows(IOException.class, () -> history.append(pending, UUID.randomUUID(), ANSWER, privateText));
        var report = new StepReport(revision, privateText, StepReport.Meaning.INCOMPLETE,
                privateText, List.of("Check this case."), List.of());
        var old = room.notebook.saveRun(id, pending.finish(pending.pending().id(), report));
        try (var channel = channel()) {
            assertFalse(room.authorizationText(old, 70, channel).contains(privateText));
            channel.approveOpening(old, revision);
            assertTrue(channel.openingHistory().orElseThrow().preview().isEmpty());
            assertFalse(channel.allowsOpeningSummary(privateText));
        }
    }

    @Test void queueStartsEmptyAndCanUseOnlyAnswersSettledDuringThatDelegation() throws Exception {
        try (var queued = channel()) {
            assertThrows(IOException.class, () -> queued.approveOpening(ready, revision));
            queued.prepareQueuedOpening(ready, revision, rules);
            assertTrue(queued.openingHistory().isEmpty());
            queued.approveOpening(ready, revision);
            var authorized = queued.openingHistory().orElseThrow();
            var pending = ready.dispatch(revision, rules);
            assertTrue(authorized.transcript(pending).text().isEmpty());
            UUID request = UUID.randomUUID();
            authorized.append(pending, request, ANSWER, DIAGNOSTIC);
            var report = new StepReport(revision, SUMMARY, StepReport.Meaning.INCOMPLETE, SUMMARY,
                    List.of("Check this case."), List.of());
            var next = pending.finish(pending.pending().id(), report)
                    .withInstructionReceipt(pending.pending(), new ResearchRun.InstructionReceipt(request, true, List.of()));
            assertTrue(authorized.transcript(next.dispatch(revision, rules)).text().contains(ANSWER));
            try (var stale = channel()) {
                assertThrows(IOException.class, () -> stale.prepareQueuedOpening(next, revision, rules));
            }
        }
    }
}
