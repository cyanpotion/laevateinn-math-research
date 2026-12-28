package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RevisionProofTest {
    @TempDir Path home;
    private final UUID opinion = UUID.randomUUID();
    private Path profile;
    private Notebook book;
    private String id, first, second;

    @BeforeEach void open() throws IOException {
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        id = book.start(book.topics().add("Trees", "How many leaves?").id(), null, 2).id();
        first = save(0);
        second = save(1);
    }

    private String save(int edition) throws IOException {
        book.saveDraft(id, edition, "Trees", "Version " + (edition + 1));
        return Stage.revisionOf(book, id);
    }

    private void remember(String owner, String harness, String request, String revision) throws IOException {
        StageHistory.append(profile, id, 4, owner, harness, request, revision, "opinion", "notes");
    }

    private Optional<String> previous(String revision) throws IOException {
        return RevisionProof.previous(book, id, revision, profile, "author", "CODEX");
    }

    private ResearchRun pass(String revision, boolean reviewed) {
        var run = ResearchRun.start(id, 4, 2).dispatch(revision, "rules");
        var local = StepReport.required(4).stream()
                .map(check -> new StepReport.Receipt(check, revision, "local", check.name())).toList();
        String text = "本版全文所有数学结论均已完成形式化证明。";
        var report = new StepReport(revision, text, StepReport.Meaning.COMPLETE, text, List.of(), local);
        if (reviewed) report = report.withOpinion(4, opinion, "a".repeat(64));
        var next = run.finish(run.pending().id(), report);
        assertEquals(5, next.step());
        return next;
    }

    private ResearchRun skip(ResearchRun run, String revision) {
        while (run.used() < run.groupLimit()) {
            var pending = run.dispatch(revision, "rules");
            var rows = run.step() == 1
                    ? List.of(new StepReport.Receipt(StepReport.Check.DERIVATIVE, revision, "local", "goal"))
                    : List.<StepReport.Receipt>of();
            run = pending.finish(pending.pending().id(), new StepReport(revision, "待核对",
                    StepReport.Meaning.INCOMPLETE, "待核对", List.of(), rows));
        }
        return run.skip();
    }

    private ResearchRun revise(ResearchRun run, String current) {
        var pending = run.dispatch(first, "rules");
        var report = new StepReport(current, "已修订", StepReport.Meaning.INCOMPLETE, "已修订",
                List.of(ResearchRun.REVISION_PROOF_GAP), List.of(), 1);
        var next = pending.finish(pending.pending().id(), current, report);
        assertEquals(4, next.step());
        return next;
    }

    @ParameterizedTest @ValueSource(ints = {5, 6})
    void followsTheActualEditAcrossReloadAndAnotherProofRequest(int step) throws Exception {
        var run = pass(first, true);
        if (step == 6) run = skip(run, first);
        var revised = book.saveRun(id, revise(run, second));
        remember("author", "CODEX", opinion.toString(), first);
        assertEquals(Optional.of(first), previous(second));
        assertTrue(previous(first).isEmpty());
        var retry = book.saveRun(id, revised.stop().resume().dispatch(second, "rules"));
        book = new Notebook(home, profile);
        assertEquals(Optional.of(first), previous(second));
        assertEquals(retry, book.run(id).orElseThrow());
        String newest = save(2);
        assertTrue(previous(second).isEmpty());
        assertTrue(previous(newest).isEmpty());
    }

    @ParameterizedTest @ValueSource(strings = {"inline", "file", "mismatch", "malformed", "unsafe", "missing"})
    void onlyRestoreAnInlineInventoryFromTheMatchingCompletedAnswer(String variant) throws Exception {
        book.saveRun(id, revise(pass(first, true), second));
        var store = new ProofScratch(profile, id, first, "author", "CODEX");
        var draft = new ProofScratch.Draft("problem", "solution", variant.equals("file") ? "[{}]" : "");
        if (!variant.equals("missing")) store.save(draft);
        String text = "本版全文所有数学结论均已完成形式化证明。";
        String claims = """
                [{"line":1,"statement":"Result","target":"Example.one","premises":"无","evidenceLine":2}]""";
        String reply = """
                {"status":"COMPLETE","summary":"%s","quote":"%s","gaps":[],"data":{"claims":%s}}"""
                .formatted(text, text, claims);
        if (variant.equals("mismatch")) reply = reply.replace(text, "另一份答复");
        if (variant.equals("malformed")) reply = reply.replace("evidenceLine", "extra");
        if (variant.equals("unsafe")) reply = reply.replace("Result", "/home/user/private");
        StageHistory.append(profile, id, 4, "author", "CODEX", "coordinator", first, reply, "not an inventory");
        remember("author", "CODEX", opinion.toString(), first);
        var restored = RevisionProof.draft(book, id, second, profile, "author", "CODEX");
        if (variant.equals("missing")) {
            assertTrue(restored.isEmpty());
        } else {
            assertEquals(variant.equals("inline") ? claims : draft.claims(), restored.orElseThrow().claims());
            assertEquals(draft, store.load().orElseThrow());
        }
        assertTrue(new ProofScratch(profile, id, second, "author", "CODEX").load().isEmpty());
    }

    @Test void requiresTheIndependentRequestWithinThisExactBinding() throws Exception {
        book.saveRun(id, revise(pass(first, true), second));
        remember("author", "CODEX", "coordinator", first);
        remember("author", "DIRECT", opinion.toString(), first);
        remember("another", "CODEX", opinion.toString(), first);
        assertTrue(previous(second).isEmpty());
        assertTrue(RevisionProof.previous(book, id, second, profile, "author", "DIRECT").isEmpty());
        remember("author", "CODEX", opinion.toString(), second);
        assertTrue(previous(second).isEmpty());
    }

    @Test void neverBridgesAnInterveningEdition() throws Exception {
        var third = save(2);
        book.saveRun(id, revise(pass(first, true), third));
        remember("author", "CODEX", opinion.toString(), first);
        assertTrue(previous(third).isEmpty());
    }

    @Test void aLegacyPassCannotIdentifyTheWorkspaceOwner() throws Exception {
        book.saveRun(id, revise(pass(first, false), second));
        remember("author", "CODEX", "local", first);
        assertTrue(previous(second).isEmpty());
    }

    @Test void aDerivativeCannotUseThePriorQuestionsRevisionEvenAtTheSameEdition() throws Exception {
        var pending = revise(pass(first, true), second).dispatch(second, "rules");
        var overlap = new StepReport.Receipt(StepReport.Check.OVERLAP, second, "local", "record");
        var report = new StepReport(second, "发现重复", StepReport.Meaning.COLLISION, "发现重复",
                List.of(), List.of(overlap));
        var derived = pending.finish(pending.pending().id(), report).derive();
        for (int step = 1; step <= 3; step++) derived = skip(derived, second);
        var restarted = book.saveRun(id, derived);
        assertEquals(4, restarted.step());
        remember("author", "CODEX", opinion.toString(), first);
        assertTrue(previous(second).isEmpty());
    }
}
