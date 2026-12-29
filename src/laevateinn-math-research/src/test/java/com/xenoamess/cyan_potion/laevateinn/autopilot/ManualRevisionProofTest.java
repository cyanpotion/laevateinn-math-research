package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ManualRevisionProofTest {
    @TempDir Path home;
    private final UUID opinion = UUID.randomUUID();
    private final ProofScratch.Draft prior = new ProofScratch.Draft("previous problem", "previous solution");
    private Path profile;
    private Notebook book;
    private String id, first;

    @BeforeEach void open() throws IOException {
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        id = book.start(book.topics().add("Trees", "How many leaves?").id(), null, 4).id();
        first = save(0);
        scratch(first).save(prior);
    }

    private String save(int edition) throws IOException {
        book.saveDraft(id, edition, "Trees", "Version " + (edition + 1));
        return Stage.revisionOf(book, id);
    }

    private ProofScratch scratch(String revision) throws IOException {
        return new ProofScratch(profile, id, revision, "author", "CODEX");
    }

    private ResearchRun answer(ResearchRun run, String text, boolean reviewed) {
        var pending = run.dispatch(first, "rules");
        var receipts = StepReport.required(run.step()).stream().map(check ->
                new StepReport.Receipt(check, first, check.name() + run.used(), "record-" + run.used())).toList();
        var result = new StepReport(first, text, StepReport.Meaning.COMPLETE, text, List.of(), receipts);
        if (reviewed) result = result.withOpinion(4, opinion, "a".repeat(64));
        return pending.finish(pending.pending().id(), result);
    }

    private ResearchRun editing(int step, boolean reviewed) throws IOException {
        var run = answer(ResearchRun.start(id, 4, 4), "本版全文所有数学结论均已完成形式化证明。", reviewed);
        if (step == 6) {
            run = answer(run, "首轮审稿完成", false);
            run = answer(run, "两轮分数一样，不再有建设性的审稿意见，论文不再有提高空间。", false);
        }
        assertEquals(step, run.step());
        return book.saveRun(id, run);
    }

    private void remember(String owner, String harness, String revision) throws IOException {
        StageHistory.append(profile, id, 4, owner, harness, opinion.toString(), revision, "opinion", "notes");
    }

    private Optional<ProofScratch.Draft> draft(String revision) throws IOException {
        return RevisionProof.draft(book, id, revision, profile, "author", "CODEX");
    }

    @ParameterizedTest @ValueSource(ints = {5, 6})
    void previewAndDispatchReadTheSameDraftWithoutCarryingApproval(int step) throws Exception {
        var ready = editing(step, true);
        remember("author", "CODEX", first);
        assertTrue(draft(first).isEmpty());
        var second = save(1);
        assertEquals(Optional.of(prior), draft(second));
        assertEquals(ready, book.run(id).orElseThrow());
        assertTrue(scratch(second).load().isEmpty());

        var returned = book.saveRun(id, ready.reproveIfChanged(second));
        var event = returned.history().getLast();
        assertEquals(ResearchRun.Action.REPROVE, event.action());
        assertNull(event.attempt());
        assertNull(event.report());
        assertEquals(second, event.proofRevision());
        var pending = book.saveRun(id, returned.dispatch(second, "rules"));
        book = new Notebook(home, profile);
        assertEquals(Optional.of(first), RevisionProof.previous(book, id, second, profile, "author", "CODEX"));
        assertEquals(Optional.of(prior), draft(second));
        assertTrue(draft(first).isEmpty());
        assertTrue(scratch(second).load().isEmpty());
        assertFalse(ProofStage.current(new Stage.Context(book, home, profile, pending, 2, 70, second)));
        assertEquals(pending, book.run(id).orElseThrow());
    }

    @ParameterizedTest @ValueSource(strings = {"legacy", "unbound", "intervening"})
    void noFallbackToAnOlderOrUnboundProof(String scenario) throws Exception {
        var ready = editing(5, !scenario.equals("legacy"));
        var current = save(1);
        if (scenario.equals("intervening")) current = save(2);
        if (scenario.equals("unbound")) {
            remember("other", "CODEX", first);
            remember("author", "DIRECT", first);
            remember("author", "CODEX", current);
        } else {
            remember("author", "CODEX", first);
        }
        assertTrue(draft(current).isEmpty());
        assertEquals(ready, book.run(id).orElseThrow());
        book.saveRun(id, ready.reproveIfChanged(current));
        assertTrue(draft(current).isEmpty());
        assertTrue(scratch(current).load().isEmpty());
        assertEquals(prior, scratch(first).load().orElseThrow());
    }
}
