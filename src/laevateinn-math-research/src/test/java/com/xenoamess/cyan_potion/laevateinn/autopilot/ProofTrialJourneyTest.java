package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft.Declaration;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.hash;
import static org.junit.jupiter.api.Assertions.*;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
final class ProofTrialJourneyTest {
    private static final Path GAME = Path.of(".");
    private static final String NATIVE = "laevateinn.proof.nativeRoot";
    private static final String BAD = "exact And.left (TrialPrivate.initial x79 h)";
    private static final String FIX = "exact And.right (TrialPrivate.initial x79 h)";
    @TempDir Path profile;
    private String previousRoot;
    private Stage.Context c;

    private Notebook reopen() throws IOException {
        return new Notebook(GAME, profile, profile.resolve("collection"));
    }

    @BeforeEach void stagePartialBatch() throws IOException {
        previousRoot = System.setProperty(NATIVE, profile.resolve("missingPrivateTools").toString());
        var book = reopen();
        String lock = "leanprover/lean4:v" + System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        String id = book.start(book.topics().add("Pairs", "Check initial values.").id(), lock).id();
        book.saveDraft(id, "Pairs", "Initial pair.\nSecond projection.\nReverse equality.\nNext pair.");
        var rows = List.of(
                new ClaimDesk.Row("V1C1", List.of(1), "Initial pair.", "无", "正文第 1 行", "TrialPrivate.initial"),
                new ClaimDesk.Row("V1C2", List.of(2), "Second projection.", "无", "正文第 2 行", "TrialPrivate.second"),
                new ClaimDesk.Row("V1C3", List.of(3), "Reverse equality.", "无", "正文第 3 行", "TrialPrivate.reverse"),
                new ClaimDesk.Row("V1C4", List.of(4), "Next pair.", "无", "正文第 4 行", "TrialPrivate.next"));
        ClaimDesk.propose(book, id, 1, profile, rows);
        String rules = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var first = ResearchRun.start(id, 4).dispatch(revision, rules);
        var report = new StepReport(revision, "证明未完成。", StepReport.Meaning.INCOMPLETE, "未完成", List.of("缺少证明"), List.of());
        var ready = book.saveRun(id, first.finish(first.pending().id(), report));
        c = new Stage.Context(book, GAME, profile, ready, 1, 70, revision);

        // The fixed prelude shifts diagnostic line numbers. Only Lean can reject this well-formed projection.
        var declarations = List.of(
                new Declaration("TrialPrivate.initial",
                        "(n : Nat) (h : n = 0) : Prod.fst (MathCoreV1.fib n) = 0 ∧ Prod.snd (MathCoreV1.fib n) = 1",
                        "rw [h]\nexact And.intro rfl rfl"),
                new Declaration("TrialPrivate.second", "(x79 : Nat) (h : x79 = 0) : Prod.snd (MathCoreV1.fib x79) = 1", BAD),
                new Declaration("TrialPrivate.reverse", "(y : Nat) (h : y = 0) : 1 = Prod.snd (MathCoreV1.fib y)",
                        "symm\nexact TrialPrivate.second y h"));
        ProofBatchStore.save(c, rules, rows, JSON.valueToTree(declarations));
    }

    @AfterEach void restoreTools() {
        if (previousRoot == null) System.clearProperty(NATIVE);
        else System.setProperty(NATIVE, previousRoot);
    }

    private ProofCorrection open() throws IOException {
        return ProofCorrection.open(reopen(), c.id(), 1, GAME, profile);
    }

    private Map<Path, String> files() throws IOException {
        var result = new HashMap<Path, String>();
        try (var paths = Files.walk(profile)) {
            for (var file : paths.filter(Files::isRegularFile).toList())
                result.put(profile.relativize(file), hash(Files.readAllBytes(file)));
        }
        return result;
    }

    private String trial(ProofCorrection edit, int number) throws Exception {
        var before = files();
        String result = edit.trial(number);
        assertEquals(before, files());
        for (String marker : List.of("TrialPrivate", "x79", "MathCoreV1", "And.left", "And.right",
                "missingPrivateTools", profile.toString(), "Solution.lean"))
            assertFalse(result.contains(marker));
        return result;
    }

    @Test void refusesOutOfRangeAndReportsMissingToolsPrivately() throws Exception {
        var edit = open();
        assertEquals(3, edit.size());
        var before = files();
        assertThrows(ProofCorrection.InvalidEdit.class, () -> edit.trial(0));
        assertThrows(ProofCorrection.InvalidEdit.class, () -> edit.trial(4));
        String result = trial(edit, 1);
        assertTrue(result.contains("未试编") || result.contains("未完成"), result);
        assertFalse(result.contains("试编通过"));
        assertEquals(before, files());
    }

    @Test void correctionAndNewEditionEachInvalidateAnOpenTrial() throws Exception {
        var edit = open();
        edit.save(2, edit.template(2).replace(BAD, FIX));
        var corrected = files();
        assertThrows(ProofCorrection.Unavailable.class, () -> edit.trialPreview(3));
        assertThrows(ProofCorrection.Unavailable.class, () -> edit.trial(1));
        assertEquals(corrected, files());

        var reopened = open();
        c.notebook().saveDraft(c.id(), "Pairs", "Changed text.");
        var changed = files();
        assertThrows(IOException.class, () -> reopened.trialPreview(1));
        assertThrows(IOException.class, () -> reopened.trial(1));
        assertEquals(changed, files());
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    void leanChecksTheDisplayedPrefixWithoutApprovingOrSharingIt() throws Exception {
        System.setProperty(NATIVE, System.getProperty("laevateinn.test.nativeLean"));
        var edit = open();
        String continuation = new ProofStage().context(c);
        assertTrue(continuation.contains("start=4"));
        assertFalse(continuation.contains("TrialPrivate"));
        String first = edit.trialPreview(1);
        assertTrue(first.contains("def MathCoreV1.fib") && first.contains("theorem TrialPrivate.initial"));
        assertFalse(first.contains("TrialPrivate.second"));
        assertTrue(trial(edit, 1).contains("试编通过"));

        String complete = edit.trialPreview(3);
        assertTrue(complete.startsWith(first) && complete.contains(BAD) && complete.contains("TrialPrivate.reverse"));
        String failure = trial(edit, 3);
        assertTrue(failure.contains("第 2 项"), failure);
        // Lean can locate an unsolved goal on the theorem header or the failed tactic itself.
        long header = first.lines().count() + 1;
        assertTrue(failure.contains("预览第 " + header + " 行（命题行）")
                || failure.contains("预览第 " + (header + 1) + " 行（展开后的证明第 1 行）"), failure);
        assertFalse(failure.contains("试编通过"));

        edit.save(2, edit.template(2).replace(BAD, FIX));
        var repaired = open();
        assertEquals(complete.replace(BAD, FIX), repaired.trialPreview(3));
        String success = trial(repaired, 3);
        assertTrue(success.contains("试编通过"), success);
        assertTrue(success.contains("未运行 Comparator"), success);

        var book = reopen();
        assertEquals(c.run(), book.run(c.id()).orElseThrow());
        assertTrue(ClaimDesk.reviewed(book, c.id(), 1, profile).isEmpty());
        for (String name : List.of("research/proofs/candidates/v1.json", "lean/Challenge.lean", "lean/Solution.lean"))
            assertTrue(book.store().readEvidence(c.id(), name).isEmpty());
        assertFalse(ProofStage.current(c));
        assertEquals(continuation, new ProofStage().context(c));
    }
}
