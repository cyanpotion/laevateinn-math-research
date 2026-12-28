package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class ProofCorrectionTest {
    private static final Path GAME = Path.of(".");
    private static final String BAD = "rw [h, List.count_append]\nsimp";
    private static final String FIX = "simp [h]";
    private static final String WRONG_TYPE = "(w : Nat) : List.length (List.reverse w) = List.length w";
    private static final String FIXED_TYPE = WRONG_TYPE.replace("w : Nat", "w : List Bool");
    @TempDir Path profile;
    private Notebook book;
    private Stage.Context c;
    private String rules;

    private Notebook reopen() throws IOException {
        return new Notebook(GAME, profile, profile.resolve("collection"));
    }

    @BeforeEach void setup() throws IOException {
        book = reopen();
        String id = book.start(book.topics().add("Paths", "Count marks.").id(), "leanprover/lean4:v4.37.1").id();
        book.saveDraft(id, "Paths", "First.\nMarked.\nLast.");
        var rows = List.of(
                new ClaimDesk.Row("V1C1", List.of(1), "First.", "无", "正文第 1 行", "Path.first"),
                new ClaimDesk.Row("V1C2", List.of(2), "Marked.", "无", "正文第 2 行", "Path.noMark"),
                new ClaimDesk.Row("V1C3", List.of(3), "Last.", "无", "正文第 3 行", "Path.last"));
        ClaimDesk.propose(book, id, 1, profile, rows);
        rules = book.rules().snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var first = ResearchRun.start(id, 4).dispatch(revision, rules);
        var report = new StepReport(revision, "证明未完成。", StepReport.Meaning.INCOMPLETE, "未完成", List.of("缺少证明"), List.of());
        var ready = first.finish(first.pending().id(), report);
        book.saveRun(id, ready);
        c = new Stage.Context(book, GAME, profile, ready, 1, 70, revision);
        assertThrows(ProofCorrection.Unavailable.class, this::open);
        var prefix = JSON.createArrayNode();
        prefix.addObject().put("target", "Path.first").put("statement", ": (1 : Nat) = 1").put("proof", "rfl");
        prefix.addObject().put("target", "Path.noMark").put("statement",
                "(w u v : List (Option Bool)) (h : w = List.append u (List.cons Option.none v)) : ¬ List.count Option.none w = 0")
                .put("proof", BAD);
        ProofBatchStore.save(c, rules, rows, prefix);
    }

    private ProofCorrection open() throws IOException {
        return ProofCorrection.open(reopen(), c.id(), 1, GAME, profile);
    }

    @Test void fixesOnlyTheInspectedProofAndResumesWithoutSharingIt() throws Exception {
        var edit = open();
        assertEquals(2, edit.size());
        String form = edit.template(2);
        assertTrue(form.endsWith(BAD));
        assertFalse(edit.toString().contains("noMark"));
        edit.save(2, form.replace(BAD, FIX));
        var current = open();
        assertEquals(edit.template(1), current.template(1));
        assertEquals(form.replace(BAD, FIX), current.template(2));
        assertThrows(IOException.class, () -> edit.save(2, form));
        assertEquals(current.template(2), open().template(2));
        assertEquals(c.run(), reopen().run(c.id()).orElseThrow());
        assertTrue(ClaimDesk.reviewed(book, c.id(), 1, profile).isEmpty());
        assertTrue(book.store().readEvidence(c.id(), "research/proofs/candidates/v1.json").isEmpty());
        var prompt = new ProofStage().context(c);
        assertTrue(prompt.contains("start=3"));
        assertFalse(prompt.contains(FIX) || prompt.contains("Path.noMark") || prompt.contains("Option.none"));
    }

    @Test void bothCorrectionModesPreserveLongProofsAndStatements() throws Exception {
        var edit = open();
        String proof = "symm\n".repeat(1700) + "rfl";
        String form = edit.template(1).replace("rfl", proof);
        edit.save(1, form);
        var current = open();
        assertEquals(form, current.template(1));
        String revised = current.declarationTemplate(1).replace("rfl", "symm\nsymm\nrfl");
        current.saveDeclaration(1, revised);
        var saved = open();
        assertEquals(revised, saved.declarationTemplate(1));
        assertEquals(1702, saved.trialPreview(1).lines().filter("  symm"::equals).count());
        String expanded = form.replace(proof, "symm\n".repeat(10_000) + "rfl");
        saved.save(1, expanded);
        var extended = open();
        assertEquals(expanded, extended.template(1));
        String declaration = extended.declarationTemplate(1).replace(" = 1", " ".repeat(4096) + "= 1");
        extended.saveDeclaration(1, declaration);
        assertEquals(declaration, open().declarationTemplate(1));
        assertEquals(10_000, open().trialPreview(1).lines().filter("  symm"::equals).count());
        assertEquals(edit.template(2), open().template(2));
    }

    @Test void correctsAnIllTypedHeaderOnlyInDeclarationModeAndKeepsTheRestOfTheBatch() throws Exception {
        var initial = open();
        var second = initial.template(2);
        // Vocabulary validation admits a Nat where reverse requires a list. Editing tactics cannot fix the type.
        initial.saveDeclaration(1, initial.declarationTemplate(1).replace(": (1 : Nat) = 1", WRONG_TYPE));
        var edit = open();
        assertTrue(edit.trialPreview(2).contains(WRONG_TYPE));
        assertThrows(ProofCorrection.InvalidEdit.class, () -> edit.save(1, edit.template(1).replace(WRONG_TYPE, FIXED_TYPE)));
        var form = edit.declarationTemplate(1).replace(WRONG_TYPE, FIXED_TYPE).replace("rfl", "rw [List.length_reverse]");
        edit.saveDeclaration(1, form);
        assertThrows(IOException.class, () -> edit.trialPreview(2));
        var current = open();
        assertEquals(2, current.size());
        assertEquals(form, current.declarationTemplate(1));
        assertEquals(second, current.template(2));
        var source = current.trialPreview(2);
        assertTrue(source.contains("theorem Path.first " + FIXED_TYPE + " := by\n  rw [List.length_reverse]"));
        assertFalse(source.contains(WRONG_TYPE));
        assertEquals(c.run(), reopen().run(c.id()).orElseThrow());
        assertTrue(ClaimDesk.reviewed(book, c.id(), 1, profile).isEmpty());
        assertTrue(book.store().readEvidence(c.id(), "research/proofs/candidates/v1.json").isEmpty());
        assertTrue(book.store().readEvidence(c.id(), "lean/Solution.lean").isEmpty());
        var prompt = new ProofStage().context(c);
        assertTrue(prompt.contains("start=3"));
        assertFalse(prompt.contains(FIXED_TYPE) || prompt.contains("List.length_reverse") || prompt.contains("Path.first"));
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void leanAcceptsTheSameProofOnlyAfterCorrectingTheParameterType() throws Exception {
        String key = "laevateinn.proof.nativeRoot";
        String prior = System.setProperty(key, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var initial = open();
            String wrong = initial.declarationTemplate(1).replace(": (1 : Nat) = 1", WRONG_TYPE)
                    .replace("rfl", "rw [List.length_reverse]");
            initial.saveDeclaration(1, wrong);
            var edit = open();
            String result = edit.trial(1);
            assertTrue(result.contains("第 1 项") && result.contains("命题行"), result);
            edit.saveDeclaration(1, wrong.replace(WRONG_TYPE, FIXED_TYPE));
            assertTrue(open().trial(1).contains("试编通过"));
            assertEquals(c.run(), reopen().run(c.id()).orElseThrow());
            assertTrue(ClaimDesk.reviewed(book, c.id(), 1, profile).isEmpty());
        } finally {
            if (prior == null) System.clearProperty(key);
            else System.setProperty(key, prior);
        }
    }

    @Test void declarationModeLocksTheLocationTargetAndByDelimiterAndRejectsMalformedInput() throws Exception {
        var edit = open();
        assertThrows(ProofCorrection.InvalidEdit.class, () -> edit.declarationTemplate(0));
        assertThrows(ProofCorrection.InvalidEdit.class, () -> edit.saveDeclaration(3, ""));
        assertThrows(ProofCorrection.InvalidEdit.class, () -> edit.saveDeclaration(1, null));
        var form = edit.declarationTemplate(1);
        assertThrows(ProofCorrection.InvalidEdit.class, () -> edit.save(1, form));
        for (var invalid : List.of(edit.template(1), edit.declarationTemplate(2),
                form.replace("正文第 1 行", "正文第 2 行"), form.replace("theorem ", "lemma "),
                form.replace("Path.first", "Path.firstMore"), form.replace(" := by\n", " :=\n"),
                form.replace(" := by\n", " := by rfl\n"), form.replace(": (1 : Nat) = 1", ""),
                form.replace(": (1 : Nat) = 1", ": secret"), form.replace(" = 1", "\n = 1"),
                form.replace("rfl", " "),
                form.replace("rfl", "secret".repeat(1400)), form.replace("rfl", "exact secret"),
                form + "\ntheorem Path.more : True := by\n  trivial")) {
            var problem = assertThrows(ProofCorrection.InvalidEdit.class, () -> edit.saveDeclaration(1, invalid));
            assertFalse(problem.getMessage().contains("secret"));
        }
        assertEquals(form, open().declarationTemplate(1));
        assertEquals(edit.template(2), open().template(2));
    }

    @Test void staleDeclarationEditCannotUndoAProofEditOnAnotherRow() throws Exception {
        var edit = open();
        var other = open();
        other.save(2, other.template(2).replace(BAD, FIX));
        assertThrows(IOException.class, () -> edit.saveDeclaration(1,
                edit.declarationTemplate(1).replace(": (1 : Nat) = 1", "(n : Nat) : n = n")));
        var current = open();
        assertEquals(edit.template(1), current.template(1));
        assertEquals(other.template(2).replace(BAD, FIX), current.template(2));
    }

    @Test void refusesChangedHeadersOrUnsafeProofWithoutEchoingTheText() throws Exception {
        var edit = open();
        assertThrows(ProofCorrection.InvalidEdit.class, () -> edit.template(0));
        assertThrows(ProofCorrection.InvalidEdit.class, () -> edit.template(3));
        var form = edit.template(2);
        for (var invalid : List.of(edit.template(1), form.replace("¬", ""), form.replace(BAD, "sorry"),
                form.replace(BAD, " "), form.replace(BAD, "secret".repeat(1500)), form.replace(BAD, "exact secret"))) {
            var problem = assertThrows(ProofCorrection.InvalidEdit.class, () -> edit.save(2, invalid));
            assertFalse(problem.getMessage().contains("secret"));
        }
        assertEquals(form, open().template(2));
    }

    @Test void aReservationOrUnsettledResponseFreezesCorrections() throws Exception {
        var edit = open();
        String change = edit.template(2).replace(BAD, FIX);
        var pending = c.run().dispatch(c.revision(), rules);
        for (var run : List.of(pending, pending.uncertain(pending.pending().id()))) {
            book.saveRun(c.id(), run);
            assertThrows(ProofCorrection.Unavailable.class, this::open);
            assertThrows(IOException.class, () -> edit.save(2, change));
            assertThrows(IOException.class, () -> edit.saveDeclaration(2, edit.declarationTemplate(2).replace(BAD, FIX)));
        }
    }

    @Test void aNewEditionCannotInheritAnOpenCorrection() throws Exception {
        var edit = open();
        book.saveDraft(c.id(), "Paths", "Changed text.");
        assertThrows(IOException.class, this::open);
        assertThrows(IOException.class, () -> edit.save(2, edit.template(2).replace(BAD, FIX)));
        assertThrows(IOException.class, () -> edit.saveDeclaration(2, edit.declarationTemplate(2).replace(BAD, FIX)));
    }
}
