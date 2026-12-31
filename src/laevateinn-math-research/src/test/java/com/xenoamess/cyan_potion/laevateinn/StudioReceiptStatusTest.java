package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.CallIds;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudioReceiptStatusTest {
    @TempDir Path home;
    private final UUID owner = UUID.randomUUID();
    private final CallIds calls = CallIds.random();

    private StudioBudget.Ticket start(Path profile, String paper, int step, boolean independent, UUID id)
            throws IOException {
        return new StudioBudget(profile).begin(owner, paper, step, independent, "private-model", id);
    }

    @Test
    void onlyTheExactPaperStepRoleAndRequestCountAsEvidence() throws IOException {
        var run = ResearchRun.start("private-paper", 5).dispatch("private-version", "private-rules", calls);
        for (String mismatch : List.of("paper", "step", "role", "id")) {
            var profile = Files.createDirectory(home.resolve(mismatch));
            start(profile, mismatch.equals("paper") ? "other" : run.id(), mismatch.equals("step") ? 6 : 5,
                    !mismatch.equals("role"), mismatch.equals("id") ? UUID.randomUUID() : calls.independent())
                    .finish(Outcome.COMPLETED);
            start(profile, run.id(), 5, false, calls.coordinator()).finish(Outcome.UNKNOWN);
            var status = StudioReceiptStatus.read(profile, run);
            assertTrue(status.summary().contains("独立请求 未匹配到记录"));
            assertTrue(status.summary().contains("协调请求 受理未知"));
            assertTrue(status.releaseBlock().isEmpty());
            String sheet = StudioReview.receiptTemplate(run, status);
            assertTrue(sheet.contains("不代表已发送"));
            for (String secret : List.of("private", owner.toString(), calls.independent().toString(),
                    calls.coordinator().toString(), run.pending().id())) assertFalse(sheet.contains(secret));
            var kept = StudioReview.reconcile(run, sheet.replace("选择=", "选择=保持未知"), status);
            assertEquals(run.pending(), kept.pending());
            assertEquals(Status.UNKNOWN, kept.status());
        }
    }

    @Test
    void eitherRolesAcceptancePreventsRefusalEvenWhenTheOtherRequestWasRejected() throws IOException {
        for (boolean independent : List.of(true, false)) {
            int step = independent ? 5 : 6;
            var profile = Files.createDirectory(home.resolve("step-" + step));
            var run = ResearchRun.start("paper", step).dispatch("draft", "rules", calls);
            start(profile, run.id(), step, true, calls.independent())
                    .finish(independent ? Outcome.COMPLETED : Outcome.REJECTED);
            start(profile, run.id(), step, false, calls.coordinator())
                    .finish(independent ? Outcome.REJECTED : Outcome.FAILED);
            var status = StudioReceiptStatus.read(profile, run);
            String sheet = StudioReview.receiptTemplate(run, status);
            assertTrue(sheet.contains(independent ? "独立请求 已受理" : "协调请求 已受理，未取得完整结果"));
            assertTrue(sheet.contains("记录为未受理") && sheet.contains("不能释放"));
            assertThrows(IllegalArgumentException.class, () -> StudioReview.reconcile(run,
                    sheet.replace("选择=", "选择=确认未受理"), status));
            var lost = StudioReview.reconcile(run, sheet.replace("选择=", "选择=确认结果丢失"), status);
            assertEquals(1, lost.used());
            assertEquals(Status.BLOCKED, lost.status());
        }
    }

    @Test
    void acceptedReconnectBlocksReleaseWithoutResolvingEarlierUnknownSends() throws IOException {
        for (boolean independent : List.of(true, false)) {
            int step = independent ? 5 : 6;
            var profile = Files.createDirectory(home.resolve("reconnect-" + step));
            var run = ResearchRun.start("private-paper", step).dispatch("draft", "rules", calls);
            var root = start(profile, run.id(), step, independent,
                    independent ? calls.independent() : calls.coordinator());
            root.finish(Outcome.UNKNOWN);
            var second = root.reconnect(UUID.randomUUID());
            second.finish(Outcome.UNKNOWN);
            var last = second.reconnect(UUID.randomUUID());
            last.finish(independent ? Outcome.COMPLETED : Outcome.FAILED);

            var status = StudioReceiptStatus.read(profile, run);
            String sheet = StudioReview.receiptTemplate(run, status);
            assertThrows(IllegalArgumentException.class, () -> StudioReview.reconcile(run,
                    sheet.replace("选择=", "选择=确认未受理"), status));
            assertTrue(status.summary().contains(independent ? "独立请求 已受理" : "协调请求 已受理，未取得完整结果"));
            assertTrue(status.summary().contains("受理未知"));
            assertTrue(status.summary().contains("重连 2 次"));
            assertEquals(1, StudioReview.reconcile(run, sheet.replace("选择=", "选择=确认结果丢失"), status).used());
            var receipts = BudgetLog.load(profile).receipts();
            for (var receipt : receipts) {
                assertFalse(sheet.contains(receipt.request().requestId()));
                assertEquals(-1, receipt.usage().inputTokens());
                assertEquals(-1, receipt.usage().outputTokens());
            }
            assertEquals(Outcome.UNKNOWN, receipts.getFirst().usage().outcome());
        }
    }

    @Test
    void neitherAnUnlinkedAcceptanceNorARejectedReconnectCanSettleAnUnknownFirstSend() throws IOException {
        var run = ResearchRun.start("paper", 5).dispatch("draft", "rules", calls);
        var budget = new StudioBudget(home);
        var first = budget.begin(owner, run.id(), 5, true, "model", calls.independent());
        first.finish(Outcome.UNKNOWN);
        var original = StudioReceiptStatus.read(home, run);
        var unrelated = budget.begin(owner, run.id(), 5, true, "model", UUID.randomUUID());
        unrelated.finish(Outcome.UNKNOWN);
        unrelated.reconnect(UUID.randomUUID()).finish(Outcome.COMPLETED);
        assertEquals(original, StudioReceiptStatus.read(home, run));
        first.reconnect(UUID.randomUUID()).finish(Outcome.REJECTED);
        var status = StudioReceiptStatus.read(home, run);
        assertTrue(status.summary().contains("独立请求 受理未知"));
        assertTrue(status.summary().contains("重连 1 次"));
        assertTrue(status.releaseBlock().isEmpty());
        var sheet = StudioReview.receiptTemplate(run, status);
        var held = StudioReview.reconcile(run, sheet.replace("选择=", "选择=保持未知"), status);
        assertEquals(Status.UNKNOWN, held.status());
        assertEquals(0, held.used());
    }

    @Test
    void legacyReservationsNeverBorrowNearbyReceiptsAndUnreadableRecordsCannotRelease() throws IOException {
        var old = ResearchRun.start("paper", 5).dispatch("draft", "rules");
        start(home, old.id(), 5, true, calls.independent()).finish(Outcome.COMPLETED);
        var legacy = StudioReceiptStatus.read(home, old);
        assertTrue(legacy.summary().contains("旧记录") && legacy.summary().contains("人工核对"));
        assertTrue(legacy.releaseBlock().isEmpty());
        var current = ResearchRun.start("paper", 5).dispatch("draft", "rules", calls);
        Files.write(home.resolve("research-budget/requests.bin"), new byte[]{0});
        var damaged = StudioReceiptStatus.read(home, current);
        assertTrue(damaged.summary().contains("无法读取"));
        String sheet = StudioReview.receiptTemplate(current, damaged);
        assertThrows(IllegalArgumentException.class, () -> StudioReview.reconcile(current,
                sheet.replace("选择=", "选择=确认未受理"), damaged));
        assertEquals(Status.UNKNOWN, StudioReview.reconcile(current,
                sheet.replace("选择=", "选择=保持未知"), damaged).status());
    }

    private static final class Dialog implements StudioDecisions.Dialog {
        String text;
        ResearchSession.Edit accept;

        @Override public void edit(String title, String initial, ResearchSession.Edit onConfirm) {
            text = initial;
            accept = onConfirm;
        }

        void choose(String action) throws IOException {
            accept.accept(text.replaceFirst("选择=.*", "选择=" + action));
        }
    }

    private void prepare(Path profile) throws IOException {
        var notebook = new Notebook(home, profile);
        var card = notebook.topics().add("Finite paths", "How many paths can meet at a vertex?");
        String id = notebook.start(card.id(), "stable", 1).id();
        notebook.saveDraft(id, card.title(), "Let T be a tree.");
        var run = notebook.run(id).orElseThrow();
        while (run.step() < 6) {
            var previous = run.dispatch("draft", "rules");
            run = LegacySkip.skip(previous.interrupted(previous.pending().id(), "fixture").recover());
        }
        notebook.saveRun(id, run.dispatch("draft", "rules", calls));
    }

    private Dialog open(ResearchSession s) throws IOException {
        for (String action : List.of("library", "book_0", "research_record")) {
            assertTrue(s.execute("press", JSON.createObjectNode().put("id", action)).path("ok").asBoolean());
        }
        var dialog = new Dialog();
        StudioDecisions.handle(s, s.profile, "reconcile", dialog);
        return dialog;
    }

    private ResearchRun single(Path profile, UUID request, boolean paused) throws IOException {
        var notebook = new Notebook(home, profile);
        var card = notebook.topics().add("Distances", "How many distances occur in a path?");
        String id = notebook.start(card.id(), "stable", 1).id();
        notebook.saveDraft(id, card.title(), "Let P be a path.");
        var pending = notebook.saveRun(id, notebook.run(id).orElseThrow().dispatch("draft", "rules"));
        var grant = new StudioDeskResume.Entry(id, owner, StudioExecution.Mode.CODEX, 70, Instant.now());
        new StudioDispatchReceipt(profile, notebook.collection(), grant).observe(notebook, request, false);
        if (!paused) {
            StudioDeskResume.remember(profile, notebook.collection(), grant);
            return pending;
        }
        // A pause withdraws the automatic start. The request still belongs to the same reservation.
        return notebook.saveRun(id, pending.pause().resume());
    }

    @Test
    void singleRequestReceiptStillProtectsAPaidTurnAfterPauseAndReopening() throws IOException {
        var profile = home.resolve("profile");
        var request = UUID.randomUUID();
        var pending = single(profile, request, true);
        var first = start(profile, pending.id(), pending.step(), false, request);
        first.finish(Outcome.UNKNOWN);
        try (var s = new ResearchSession(home, profile, false)) {
            var dialog = open(s);
            assertTrue(dialog.text.contains("首个请求 受理未知"));
            first.reconnect(UUID.randomUUID()).finish(Outcome.COMPLETED);
            dialog.choose("确认未受理");
            assertTrue(s.message.contains("回执已变化"));
            StudioDecisions.handle(s, profile, "reconcile", dialog);
            assertTrue(dialog.text.contains("首个请求 已受理"));
            assertTrue(dialog.text.contains("不可选「确认未受理」"));
            assertFalse(dialog.text.contains(request.toString()));
            assertFalse(dialog.text.contains(owner.toString()));
            dialog.choose("确认未受理");
            assertTrue(s.message.contains("不能释放"));
            assertEquals(pending, s.notebook.run(pending.id()).orElseThrow());
            dialog.choose("保持未知");
            assertEquals(Status.UNKNOWN, s.run.status());
            assertEquals(pending.pending(), s.run.pending());
            StudioDecisions.handle(s, profile, "reconcile", dialog);
            dialog.choose("确认结果丢失");
            assertEquals(Status.BLOCKED, s.run.status());
            assertEquals(1, s.run.used());
            assertEquals(2, BudgetLog.load(profile).receipts().size());
        }
    }

    @Test
    void singleRequestCanBeSettledManuallyOnlyAfterTheDispatchLeaseIsReleased() throws IOException {
        var profile = home.resolve("profile");
        var request = UUID.randomUUID();
        var pending = single(profile, request, false);
        try (var ticket = start(profile, pending.id(), 1, false, request);
             var s = new ResearchSession(home, profile, false)) {
            var dialog = open(s);
            dialog.choose("确认未受理");
            assertTrue(s.message.contains("未释放名额"));
            assertEquals(pending, s.notebook.run(pending.id()).orElseThrow());
            ticket.finish(Outcome.UNKNOWN);
            StudioDecisions.handle(s, profile, "reconcile", dialog);
            assertEquals(1, StudioDeskResume.read(profile, s.collection).size());
            dialog.choose("保持未知");
            assertEquals(Status.UNKNOWN, s.run.status());
            assertEquals(pending.pending(), s.run.pending());
            assertTrue(StudioDeskResume.read(profile, s.collection).isEmpty());
            StudioDecisions.handle(s, profile, "reconcile", dialog);
            assertTrue(dialog.text.contains("首个请求 受理未知"));
            dialog.choose("确认未受理");
            assertEquals(Status.BLOCKED, s.run.status());
            assertEquals(0, s.run.used());
            assertEquals(1, BudgetLog.load(profile).receipts().size());
        }
    }

    @Test
    void freshAcceptanceWhileTheDialogIsOpenInvalidatesTheOldFormAndStopsRefusal() throws IOException {
        var profile = home.resolve("profile");
        prepare(profile);
        try (var s = new ResearchSession(home, profile, false)) {
            var dialog = open(s);
            var original = s.run;
            assertTrue(dialog.text.contains("未匹配到记录"));
            start(profile, s.paper.id(), 6, true, calls.independent()).finish(Outcome.COMPLETED);
            dialog.choose("确认未受理");
            assertTrue(s.message.contains("回执已变化"));
            StudioDecisions.handle(s, profile, "reconcile", dialog);
            assertTrue(dialog.text.contains("独立请求 已受理"));
            dialog.choose("确认未受理");
            assertTrue(s.message.contains("不能释放"));
            assertEquals(original, s.notebook.run(s.paper.id()).orElseThrow());
            dialog.choose("确认结果丢失");
            assertEquals(1, s.run.used());
            assertEquals(Status.BLOCKED, s.run.status());
        }
    }

    @Test
    void laterRefusalDoesNotUndoAnAcceptanceWhileTheReleaseDialogIsOpen() throws IOException {
        var profile = home.resolve("profile");
        prepare(profile);
        try (var s = new ResearchSession(home, profile, false)) {
            var dialog = open(s);
            var original = s.run;
            var first = start(profile, s.paper.id(), 6, false, calls.coordinator());
            first.finish(Outcome.UNKNOWN);
            StudioDecisions.handle(s, profile, "reconcile", dialog);
            assertTrue(dialog.text.contains("协调请求 受理未知"));
            var accepted = first.reconnect(UUID.randomUUID());
            accepted.finish(Outcome.FAILED);
            accepted.reconnect(UUID.randomUUID()).finish(Outcome.REJECTED);
            dialog.choose("确认未受理");
            assertTrue(s.message.contains("回执已变化"));
            StudioDecisions.handle(s, profile, "reconcile", dialog);
            assertTrue(dialog.text.contains("协调请求 已受理，未取得完整结果"));
            dialog.choose("确认未受理");
            assertTrue(s.message.contains("不能释放"));
            assertEquals(original, s.notebook.run(s.paper.id()).orElseThrow());
            dialog.choose("保持未知");
            assertEquals(Status.UNKNOWN, s.run.status());
            assertEquals(original.pending(), s.run.pending());
        }
    }

    @Test
    void releaseCannotBorrowItsOwnSendLeaseAndAlwaysUnlocksAfterAWriteFailure() throws IOException {
        var local = new StudioBudget(home);
        var other = new StudioBudget(home);
        try (var ticket = local.begin(owner, "paper", 6, false, "model", calls.coordinator())) {
            assertFalse(local.tryConfirmRelease(log -> true));
            ticket.finish(Outcome.REJECTED);
        }
        assertThrows(IOException.class, () -> local.tryConfirmRelease(log -> {
            assertEquals(Outcome.REJECTED, log.receipts().getFirst().usage().outcome());
            assertFalse(other.tryConfirmRelease(ignored -> true));
            throw new IOException("Synthetic checkpoint failure");
        }));
        assertTrue(other.tryConfirmRelease(log -> true));
    }

    @Test
    void aBusyBudgetBlocksOnlyReleaseAndUnrelatedReceiptsDoNotInvalidateReview() throws IOException {
        var profile = home.resolve("profile");
        prepare(profile);
        try (var s = new ResearchSession(home, profile, false)) {
            var dialog = open(s);
            try (var other = start(profile, "other", 1, false, UUID.randomUUID())) {
                dialog.choose("确认未受理");
                assertTrue(s.message.contains("未释放名额"));
                assertEquals(Status.PENDING, s.run.status());
                StudioDecisions.handle(s, profile, "reconcile", dialog);
                dialog.choose("保持未知");
                assertEquals(Status.UNKNOWN, s.run.status());
                StudioDecisions.handle(s, profile, "reconcile", dialog);
                other.finish(Outcome.COMPLETED);
            }
            dialog.choose("确认未受理");
            assertEquals(Status.BLOCKED, s.run.status());
            assertEquals(0, s.run.used());
            assertEquals(1, BudgetLog.load(profile).receipts().size());
        }
    }
}
