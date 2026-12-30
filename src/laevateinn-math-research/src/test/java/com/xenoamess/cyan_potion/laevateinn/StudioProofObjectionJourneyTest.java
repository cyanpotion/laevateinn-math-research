package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofSources;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofVerdictTest;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class StudioProofObjectionJourneyTest extends ProofLaunchSettings {
    private static final String CLAIM = "Theorem 1. One equals one.";
    private static final String HEAD = "theorem Trial.one : (1 : Nat) = 1 := by";
    private static final String DETAIL = "请核对正文的覆盖范围，保留复核意见原文。";
    private static final String REPLY = """
            {"status":"COMPLETE","summary":"本版全文所有数学结论均已完成形式化证明。",
             "quote":"本版全文所有数学结论均已完成形式化证明。","gaps":[],
             "data":{"claims":[{"line":1,"statement":"%s","target":"Trial.one","premises":"无","evidenceLine":2}]}}
            """.formatted(CLAIM);

    @Test void missingVerificationRecordsIdentifyTheFailureWithoutInferringAProofResult() {
        var pending = ResearchRun.start("paper", 4, 1).dispatch("v1", "rules");
        String failure = "本机保存复核记录时读写失败，本轮未完成。";
        var run = pending.finish(pending.pending().id(), StepReport.localRetry("v1", failure));
        for (String view : List.of(StudioReview.template(run), StudioTimeline.report(run), StudioStepChecklist.report(run))) {
            assertTrue(view.contains(failure) && view.contains("本轮未取得完整验收回执"), view);
            assertFalse(view.contains("本机核验通过") || view.contains("独立复核未通过")
                    || view.contains("缺少核验") || view.contains("缺少证据"), view);
        }
    }

    @Test void copiedFindingOrMalformedReceiptCannotAnnounceLocalSuccess() {
        var pending = ResearchRun.start("paper", 4, 1).dispatch("v1", "rules");
        String finding = "模型复核依据不足。" + DETAIL;
        var invalid = new StepReport.Receipt(StepReport.Check.COMMIT, "v1", UUID.randomUUID().toString(), "other");
        for (var report : List.of(
                new StepReport("v1", DETAIL, StepReport.Meaning.INCOMPLETE, DETAIL, List.of(finding), List.of()),
                new StepReport("v1", DETAIL, StepReport.Meaning.INCOMPLETE, DETAIL, List.of(finding), List.of(invalid), 1))) {
            var run = pending.finish(pending.pending().id(), report);
            for (String view : List.of(StudioReview.template(run), StudioTimeline.report(run), StudioStepChecklist.report(run))) {
                assertFalse(view.contains("本机核验通过") || view.contains(DETAIL), view);
            }
        }
    }

    @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
    @Test void reopeningDistinguishesVerifiedLocalEvidenceFromAnUnresolvedOpinion(@TempDir Path home)
            throws Exception {
        System.setProperty(StudioProofSettings.NATIVE_ROOT, System.getProperty("laevateinn.test.nativeLean"));
        String lock = "leanprover/lean4:v" + System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        Path profile = home.resolve("profile"), collection = home.resolve("papers");
        var book = new Notebook(Path.of("."), profile, collection);
        String id = book.start(book.topics().add("One", "Prove reflexivity.").id(), lock, 1).id();
        book.saveDraft(id, "One", CLAIM + "\nProof. By reflexivity.");
        var ready = book.saveRun(id, ResearchRun.start(id, 4, 1).instruct("all", "逐项核对全文结论。"));
        String revision = Stage.revisionOf(book, id);
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public ResearchPilot.Response coordinateProof(UUID request, Message message, String current,
                                                                      Consumer<String> activity)
                    throws IOException, InterruptedException {
                assertEquals(revision, current);
                try (var work = PaperWorkspace.author(home, collection, id, current, message.input(), lock, this::valid, null)) {
                    work.restore(new ProofScratch.Draft(HEAD + " sorry\n", HEAD + "\n  rfl\n"));
                    var draft = work.draft();
                    return new ResearchPilot.Response(REPLY, List.of(), new ProofSources(draft.challenge(), draft.solution()));
                }
            }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                assertEquals(4, step);
                assertTrue(independent && !search);
                return ProofVerdictTest.reject(message.input(), "coverage", "UNKNOWN", DETAIL);
            }
        };
        ResearchRun settled;
        try (var pilot = new ResearchPilot(book, Path.of("."), profile, 1, Map.of(4, new ProofStage()), ignored -> {})) {
            // The trial and the full replay each enforce their own native process deadlines.
            settled = pilot.start(ready, 70, revision, channel).toCompletableFuture().get();
        }

        var reopened = new Notebook(Path.of("."), profile, collection);
        var saved = reopened.run(id).orElseThrow();
        assertEquals(settled, saved);
        assertEquals(ResearchRun.Status.LIMIT, saved.status(), saved.gaps()::toString);
        var last = saved.history().getLast();
        assertEquals(ResearchRun.Action.RETRY, last.action());
        assertEquals(List.of(StepReport.Check.COMMIT), last.report().receipts().stream()
                .map(StepReport.Receipt::check).toList());
        assertTrue(last.report().localGaps().getFirst().contains(DETAIL));
        assertTrue(ProofStage.current(new Stage.Context(reopened, Path.of("."), profile, saved, 1, 70, revision)));
        for (var run : List.of(saved, saved.extend())) {
            for (String view : List.of(StudioReview.template(run), StudioTimeline.report(run, reopened, profile),
                    StudioStepChecklist.report(run))) {
                assertTrue(view.contains("本机核验通过，独立复核认为证据不足"), view);
                assertTrue(view.contains("第 4 步尚未通过"), view);
                assertFalse(view.contains("缺少证据") || view.contains("缺少核验 · 同版 Lean")
                        || view.contains("缺少核验 · 全文结论清单") || view.contains("缺少核验  全文结论清单")
                        || view.contains("本步验收通过"), view);
                assertFalse(view.contains(DETAIL) || view.contains("proof-objection-v1"), view);
            }
        }
        assertEquals(saved, reopened.run(id).orElseThrow());
    }
}
