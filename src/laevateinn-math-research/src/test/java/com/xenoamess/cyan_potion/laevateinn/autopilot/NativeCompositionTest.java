package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft.Declaration;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.hash;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class NativeCompositionTest {
    private static final String NATIVE = "laevateinn.proof.nativeRoot";
    private static final String RULE = "A finite Boolean word has weight one per false and two per true. "
            + "A composition is an ordered list of ones and twos, allowing the empty list for zero.";
    private static final String CLAIM = "Replacing false by one and true by two gives a weight-preserving "
            + "bijection between these words and compositions, with inverse given by testing for two.";

    // Only the inverse on the natural-number side requires a domain hypothesis.
    private static String encode(String term) { return "(List.map Nat.succ (List.map Bool.toNat " + term + "))"; }
    private static String decode(String term) { return "(List.map (Nat.beq 2) " + term + ")"; }
    private static String parts(String term) { return term + " ⊆ List.cons 1 (List.cons 2 List.nil)"; }

    private static final Declaration BIJECTION = new Declaration("Steps.composition",
            "(w : List Bool) (a : List Nat) : (" + parts("a") + " → " + encode(decode("a")) + " = a) ∧ "
                    + parts(encode("w")) + " ∧ " + decode(encode("w")) + " = w ∧ List.sum " + encode("w")
                    + " = List.count false w + 2 * List.count true w", """
            induction w with
            | nil =>
              constructor
              simp [List.subset_def]
              intro h
              symm
              apply Eq.trans (Eq.symm (List.map_id a))
              apply List.map_congr_left
              intro n hn
              apply Or.elim (h hn)
              intro ho
              rw [ho]
              rfl
              intro ht
              rw [ht]
              rfl
              simp
            | cons b t ih =>
              constructor
              exact And.left ih
              apply Or.elim (Bool.eq_false_or_eq_true b)
              intro ht
              simp only [ht, List.map_cons, List.cons_subset, List.sum_cons, ih]
              simp [Nat.mul_add, Nat.add_left_comm, Nat.add_comm]
              intro hf
              simp only [hf, List.map_cons, List.cons_subset, List.sum_cons, ih]
              simp [Nat.add_assoc, Nat.add_left_comm]
              rfl""");

    private static Stage.Context propose(Path root, Declaration declaration) throws Exception {
        var game = Path.of(".");
        var profile = root.resolve("profile");
        var book = new Notebook(game, profile, root.resolve("collection"));
        String lock = "leanprover/lean4:v" + System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        String id = book.start(book.topics().add("Word compositions", "Translate steps to parts.").id(), lock).id();
        book.saveDraft(id, "Word compositions", String.join("\n", RULE, CLAIM,
                "Each replacement preserves the weight of that letter and the two replacements undo each other."));
        var policy = new RuleLoader(game.resolve("math_research_public")).snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var run = book.saveRun(id, ResearchRun.start(id, 4).dispatch(revision, policy));
        var context = new Stage.Context(book, game, profile, run, 1, 70, revision);
        var data = JSON.createObjectNode();
        data.putArray("claims").addObject().put("target", BIJECTION.target()).put("statement", CLAIM)
                .put("line", 2).put("premises", RULE).put("evidenceLine", 3);
        data.set("declarations", JSON.valueToTree(List.of(declaration)));
        var pending = new ProofStage().apply(context, new Stage.Answer(data, "proposal", false), null);
        assertTrue(pending.requiresPlayer(), pending.gaps()::toString);
        assertTrue(pending.receipts().isEmpty());
        assertTrue(book.store().readEvidence(id, "research/proofs/candidates/v1.json").isPresent(), pending.gaps()::toString);
        assertTrue(ClaimDesk.reviewed(book, id, 1, profile).isEmpty());
        assertTrue(book.store().readEvidence(id, "lean/Challenge.lean").isEmpty());
        assertTrue(book.store().readEvidence(id, "lean/Solution.lean").isEmpty());
        assertFalse(ProofStage.current(context));
        return context;
    }

    @Test void bothDirectionsFitOneUnapprovedCandidate(@TempDir Path root) throws Exception {
        propose(root, BIJECTION);
    }

    private static Stage.Evidence replay(Stage.Context c) throws Exception {
        var form = ClaimDesk.template(c.notebook(), c.id(), 1, c.home(), c.profile())
                .replace("启用候选=否", "启用候选=是").replace("全文核定=否", "全文核定=是");
        ClaimDesk.save(c.notebook(), c.id(), 1, c.home(), c.profile(), form);
        assertFalse(ProofStage.current(c));
        String previous = System.setProperty(NATIVE, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var review = new Stage.Answer(JSON.readTree("{\"claims\":[]}"), "review", false);
            return new ProofStage().apply(c, review, null);
        } finally {
            if (previous == null) System.clearProperty(NATIVE);
            else System.setProperty(NATIVE, previous);
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void nativeKernelAndComparatorCheckTheRangeBothInversesAndTheWeight(@TempDir Path root) throws Exception {
        var c = propose(root, BIJECTION);
        var result = replay(c);
        assertTrue(result.gaps().isEmpty(), result.gaps()::toString);
        assertTrue(ProofStage.currentSummary(c).orElseThrow().contains("两项同时通过 1/1"));
        var receipt = result.receipts().stream().filter(r -> r.check() == StepReport.Check.LOCAL_PROOFS)
                .findFirst().orElseThrow();
        var path = "research/proofs/" + receipt.location().substring("sha256:".length()) + ".json";
        var store = c.notebook().store();
        var replay = JSON.readValue(store.readEvidence(c.id(), path).orElseThrow(), Formalization.Replay.class);
        assertEquals(c.revision(), replay.revision());
        assertEquals(List.of(Formalization.Tool.LEAN, Formalization.Tool.COMPARATOR),
                replay.runs().stream().map(Formalization.Run::tool).toList());
        var solution = hash(store.readEvidence(c.id(), "lean/Solution.lean").orElseThrow());
        String header = "theorem " + BIJECTION.target() + " " + BIJECTION.statement();
        for (var run : replay.runs()) {
            assertFalse(run.isolated());
            assertEquals(solution, run.inputs().solutionSha256());
            assertEquals(1, run.targets().size());
            var target = run.targets().getFirst();
            assertEquals(BIJECTION.target(), target.target());
            assertEquals(hash(header.getBytes(UTF_8)), target.statementSha256());
            assertTrue(target.dependenciesAudited());
            assertEquals(Set.of("propext", "Quot.sound"), Set.copyOf(target.axioms()));
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void anIncorrectWeightFailsEvenWhenTheMapsAreInverse(@TempDir Path root) throws Exception {
        var incorrect = new Declaration(BIJECTION.target(), BIJECTION.statement().replace("2 *", "3 *"), BIJECTION.proof());
        var c = propose(root, incorrect);
        var result = replay(c);
        assertTrue(result.gaps().stream().anyMatch(gap -> gap.contains("本机 Lean 核验未完成（solution）")), result.gaps()::toString);
        assertTrue(result.receipts().stream().noneMatch(r -> r.check() == StepReport.Check.LOCAL_PROOFS));
        assertFalse(ProofStage.current(c));
    }
}
