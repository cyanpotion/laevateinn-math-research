package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioReproofPreviewTest {
    private static ResearchRun answer(ResearchRun ready, String revision, String text, UUID opinion) {
        var sent = ready.dispatch(revision, "rules");
        var checks = StepReport.required(ready.step()).stream().map(check ->
                new StepReport.Receipt(check, revision, check.name() + ready.used(), "record-" + ready.used())).toList();
        var report = new StepReport(revision, text, StepReport.Meaning.COMPLETE, text, List.of(), checks);
        if (opinion != null) report = report.withOpinion(4, opinion, "a".repeat(64));
        return sent.finish(sent.pending().id(), report);
    }

    private static void click(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen + " " + room.message));
        assertTrue(button.path("nativeOnly").asBoolean(), id);
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), () -> room.message);
    }

    @ParameterizedTest
    @CsvSource({"5,true", "6,true", "5,false", "6,false"})
    void restoredReviewPreviewsOnlyTheNecessaryReturnToProof(int step, boolean changed, @TempDir Path home)
            throws Exception {
        var profile = home.resolve("profile");
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        var owner = advisor.addAccount("本机演示");
        var book = new Notebook(home, profile);
        var card = book.topics().add("Trees", "How many edges?");
        var id = book.startReviewed(card, null, 4, Notebook.Harness.DIRECT).id();
        book.saveDraft(id, 0, "Trees", "A tree with one vertex has no edges.");
        String first = Stage.revisionOf(book, id);
        var opinion = UUID.randomUUID();
        var review = answer(ResearchRun.start(id, 4, 4), first, "本版全文所有数学结论均已完成形式化证明。", opinion);
        if (step == 6) {
            review = answer(review, first, "首轮审稿完成", null);
            review = answer(review, first, "两轮分数一样，不再有建设性的审稿意见，论文不再有提高空间。", null);
        }
        var prior = new ProofScratch.Draft("previous problem", "previous solution");
        var oldScratch = new ProofScratch(profile, id, first, owner.toString(), "DIRECT");
        oldScratch.save(prior);
        StageHistory.append(profile, id, 4, owner.toString(), "DIRECT", opinion.toString(), first,
                "private opinion", "private diagnostics");

        // The edit can reach disk before an intervening instruction quarantines the reply.
        var sent = review.dispatch(first, "rules", ResearchRun.CallIds.random());
        if (changed) book.saveDraft(id, 1, "Trees", "A tree with two vertices has one edge.");
        String current = Stage.revisionOf(book, id);
        var saved = book.saveRun(id, sent.instruct("edit", "请补查边界条件。")
                .finish(sent.pending().id(), current, StepReport.unverified(current, "已处理。")));
        assertEquals(ResearchRun.Action.QUARANTINE, saved.history().getLast().action());
        assertEquals(step, saved.step());
        assertEquals(ResearchRun.Status.READY, saved.status());
        var history = StageHistory.read(profile, id, 4, owner.toString(), "DIRECT");

        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            advisor.login(owner);
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
            room.openQueued(id);
            assertEquals(saved, room.run);
            var previews = new ArrayList<String>();
            room.editor = (title, text, accept) -> {
                previews.add(text);
                room.approval.review("委托自动研究", title, text, false, accept);
            };
            click(room, "auto_start");
            assertTrue(room.approval.showing(), room.message);
            var preview = previews.getFirst();
            assertEquals(changed, preview.contains("先回第 4 步核验新版全文，再回第 " + step + " 步继续"));
            assertEquals(changed, preview.contains("旧版证明只供参考"));
            assertEquals(changed, preview.contains(prior.challenge()));
            assertEquals(changed, preview.contains(prior.solution()));
            assertFalse(preview.contains("private opinion") || preview.contains("private diagnostics"));
            assertEquals(saved, room.run);
            assertEquals(saved, room.notebook.run(id).orElseThrow());
            click(room, "approval_cancel");
            assertFalse(room.approval.showing() || room.researchInProgress());
            assertEquals(saved, room.run);
            assertNull(room.consent.binding(id));
        }
        var reopened = new Notebook(home, profile);
        assertEquals(saved, reopened.run(id).orElseThrow());
        assertEquals(current, Stage.revisionOf(reopened, id));
        assertEquals(history, StageHistory.read(profile, id, 4, owner.toString(), "DIRECT"));
        assertEquals(prior, oldScratch.load().orElseThrow());
        if (changed) assertTrue(new ProofScratch(profile, id, current, owner.toString(), "DIRECT").load().isEmpty());
        assertTrue(BudgetLog.load(profile).receipts().isEmpty());
    }
}
