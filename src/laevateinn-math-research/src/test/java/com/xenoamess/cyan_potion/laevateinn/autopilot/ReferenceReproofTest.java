package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;

class ReferenceReproofTest {
    private static final String BODY = FIRST + "\n# References\n[1] " + CITATION + " " + ORIGIN;

    // Exercise the saved journal and audit packet independently of TeX and Lean.
    private static ResearchRun proved(ResearchRun ready, String revision) {
        assertEquals(4, ready.step());
        var pending = ready.dispatch(revision, "proof");
        var receipts = StepReport.required(4).stream()
                .map(check -> new StepReport.Receipt(check, revision, "fixture", check.name())).toList();
        var report = new StepReport(revision, "本版证明已核验。", StepReport.Meaning.COMPLETE, "证明已核验",
                List.of(), receipts).withOpinion(4, UUID.randomUUID(), "a".repeat(64));
        return pending.finish(pending.pending().id(), report);
    }

    @Test void manualEditsKeepInitialFindingsWithoutReusingTheSealOrInterruptedReader(@TempDir Path home)
            throws Exception {
        copyRules(home, 6);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "Are trees connected?").id(), "", 3).id();
        book.saveDraft(id, "Trees", BODY);
        String first = Stage.revisionOf(book, id);
        var run = proved(ResearchRun.start(id, 4, 3), first);
        while (run.status() == ResearchRun.Status.READY) {
            run = run.dispatch(first, "review");
            run = run.finish(run.pending().id(), StepReport.unverified(first, "未审稿"));
        }
        String rules = book.rules().snapshot(6, RuleLoader.Role.COORDINATOR).digest();
        var pending = book.saveRun(id, run.skip().dispatch(first, rules));
        var context = new Stage.Context(book, home, profile, pending, 1, 70, first);
        var data = audit("旧版初核独有的判断", ORIGIN);
        ((ObjectNode) data.at("/rows/1/checks/MATHEMATICS"))
                .put("result", "FAIL").put("basis", "原文定义不含连通性，需要单独论证。");
        var answer = new Stage.Answer(data, "initial", true);
        var packet = ReferenceStageArchive.packet(context, answer, null, Set.of("I1-C1-MATHEMATICS"));
        packet.put("sealed", true).putArray("issuesBeforeSeal");
        var receipt = new StepReport.Receipt(StepReport.Check.INITIAL, first, answer.requestId(),
                "sha256:" + ReferenceStageArchive.digest(packet.path("coordinator")));
        var report = new StepReport(first, "等待盲核", StepReport.Meaning.INCOMPLETE, "等待盲核",
                List.of("等待盲核"), List.of(receipt, ReferenceStageArchive.save(context, packet)), 1);
        var blind = pending.finish(pending.pending().id(), report).dispatch(first, rules, ResearchRun.CallIds.random());
        run = book.saveRun(id, blind.interrupted(blind.pending().id(), "主笔对照时中断").recover());
        var original = ReferenceStageArchive.previous(new Stage.Context(book, home, profile, run, 1, 70, first));
        assertNotNull(original.initial());
        assertTrue(original.issues().isEmpty());
        assertTrue(run.dispatch(first, rules, ResearchRun.CallIds.random()).interruptedBlindReview().isPresent());

        // Two manual edits and proof passes occur before the next audit can commit any evidence.
        for (String year : List.of("2024", "2023")) {
            book.saveDraft(id, "Trees", BODY.replace("2025", year));
            String revision = Stage.revisionOf(book, id);
            var proof = book.saveRun(id, run.reproveIfChanged(revision));
            assertEquals(revision, proof.history().getLast().proofRevision());
            run = book.saveRun(id, proved(proof, revision));
            assertEquals(6, run.step());
        }
        var reopened = new Notebook(home, profile);
        String revision = Stage.revisionOf(reopened, id);
        var retry = reopened.run(id).orElseThrow().dispatch(revision, rules, ResearchRun.CallIds.random());
        var current = new Stage.Context(reopened, home, profile, reopened.saveRun(id, retry), 3, 70, revision);
        assertTrue(retry.interruptedBlindReview().isEmpty());
        var expected = ReferenceStageArchive.Previous.empty(Set.of("I1-C1-MATHEMATICS"));
        assertEquals(expected, ReferenceStageArchive.previous(current));
        assertEquals(expected, ReferenceStageArchive.previous(current, ReferenceStageInventory.forRevision(
                reopened.draft(id).orElseThrow().body())));
        var stage = new ReferenceStage();
        assertFalse(stage.needsIndependent(current));
        String prompt = stage.context(current);
        assertTrue(prompt.contains("I1-C1-MATHEMATICS"));
        assertFalse(prompt.contains("旧版初核独有的判断"));
    }
}
