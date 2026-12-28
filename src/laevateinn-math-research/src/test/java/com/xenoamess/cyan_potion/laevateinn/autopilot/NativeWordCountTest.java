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

class NativeWordCountTest {
    private static final String NATIVE = "laevateinn.proof.nativeRoot";
    private static final String RULE = "In a finite Boolean word, false is a unit step and true is a double step. "
            + "The distance is the number of letters plus the number of true letters. "
            + "Fibonacci numbers start with zero and one and each later term is the sum of the preceding two.";
    private static final String CLAIM = "For every natural number n, the number of uncolored words of distance n "
            + "is F(n + 1), with each such word counted exactly once.";

    // At n = 0 the previous layer is empty, and the current layer contains only the empty word.
    private static final String CURRENT = "(Prod.snd (MathCoreV1.words n))";
    private static final String PREVIOUS = "(Prod.fst (MathCoreV1.words n))";
    private static final String DISTANCE = "(List.count true w + List.length w)";
    private static final Declaration COUNT = new Declaration("Count.paths",
            "(n : Nat) : List.length " + CURRENT + " = Prod.snd (MathCoreV1.fib n) ∧ List.length " + PREVIOUS
                    + " = Prod.fst (MathCoreV1.fib n) ∧ (∀ w : List Bool, List.count w " + CURRENT
                    + " = Bool.toNat (Nat.beq " + DISTANCE + " n) ∧ List.count w " + PREVIOUS
                    + " = Bool.toNat (Nat.beq (Nat.succ " + DISTANCE + ") n))", """
            induction n with
            | zero =>
              apply And.intro rfl
              apply And.intro rfl
              apply List.rec
              exact And.intro rfl rfl
              intro b t h
              exact And.intro rfl rfl
            | succ k ih =>
              simp only [MathCoreV1.words, MathCoreV1.fib] at ih ⊢
              simp [ih]
              apply List.rec
              simp [List.count_eq_countP, List.countP_map, Function.comp_def]
              exact And.intro rfl rfl
              intro b t h
              apply Or.elim (Bool.eq_false_or_eq_true b)
              intro ht
              simp [ht, List.count_eq_countP, List.countP_map, Function.comp_def]
              rw [← List.count_eq_countP]
              simp only [ih]
              simp [List.count_eq_countP]
              rw [Nat.add_assoc, Nat.add_assoc, Nat.add_comm 1]
              exact And.intro rfl rfl
              intro hf
              simp [hf, List.count_eq_countP, List.countP_map, Function.comp_def]
              rw [← List.count_eq_countP]
              simp only [ih]
              simp [List.count_eq_countP]
              exact And.intro rfl rfl""");

    private static Stage.Context propose(Path root, Declaration declaration) throws Exception {
        var game = Path.of(".");
        var profile = root.resolve("profile");
        var book = new Notebook(game, profile, root.resolve("collection"));
        String lock = "leanprover/lean4:v" + System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        var topic = book.topics().add("Fibonacci counts", "Enumerate uncolored paths by distance.");
        String id = book.start(topic.id(), lock).id();
        book.saveDraft(id, "Fibonacci counts", String.join("\n", RULE, CLAIM,
                "Prefixing a unit or double partitions each nonempty layer by the first letter."));
        var policy = new RuleLoader(game.resolve("math_research_public")).snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var run = book.saveRun(id, ResearchRun.start(id, 4).dispatch(revision, policy));
        var context = new Stage.Context(book, game, profile, run, 1, 70, revision);
        var data = JSON.createObjectNode();
        data.putArray("claims").addObject().put("target", COUNT.target()).put("statement", CLAIM)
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

    @Test void enumerationAndCardinalityFitOneUnapprovedCandidate(@TempDir Path root) throws Exception {
        propose(root, COUNT);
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
    void nativeKernelAndComparatorAuditAllWordsAndBothLayers(@TempDir Path root) throws Exception {
        var c = propose(root, COUNT);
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
        var solution = store.readEvidence(c.id(), "lean/Solution.lean").orElseThrow();
        var challenge = store.readEvidence(c.id(), "lean/Challenge.lean").orElseThrow();
        String header = "theorem " + COUNT.target() + " " + COUNT.statement();
        String source = new String(solution, UTF_8);
        int start = source.indexOf(header);
        assertTrue(start > 0);
        String prelude = source.substring(0, start);
        // Pin the independently replayed pair of definitions under the versioned names.
        assertEquals("a977e9710b2bdc8c931ce72ba19796cc944c4c038c569adff171305c7b370030", hash(prelude.getBytes(UTF_8)));
        assertArrayEquals((prelude + header + " := by sorry\n").getBytes(UTF_8), challenge);
        assertFalse(source.contains("sorry"));
        for (var run : replay.runs()) {
            assertFalse(run.isolated());
            assertEquals(hash(challenge), run.inputs().challengeSha256());
            assertEquals(hash(solution), run.inputs().solutionSha256());
            assertEquals(1, run.targets().size());
            var target = run.targets().getFirst();
            assertEquals(COUNT.target(), target.target());
            assertEquals(hash(header.getBytes(UTF_8)), target.statementSha256());
            assertTrue(target.dependenciesAudited());
            assertEquals(Set.of("propext", "Classical.choice", "Quot.sound"), Set.copyOf(target.axioms()));
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void correctLengthsCannotCertifyWrongMultiplicities(@TempDir Path root) throws Exception {
        // Leave both length equations intact, but count distance-n words in the previous layer.
        String wrong = COUNT.statement().replace("List.count w " + CURRENT, "List.count w " + PREVIOUS);
        assertNotEquals(COUNT.statement(), wrong);
        var c = propose(root, new Declaration(COUNT.target(), wrong, COUNT.proof()));
        var result = replay(c);
        assertTrue(result.gaps().stream().anyMatch(gap -> gap.contains("本机 Lean 核验未完成（solution）")),
                result.gaps()::toString);
        assertTrue(result.receipts().stream().noneMatch(r -> r.check() == StepReport.Check.LOCAL_PROOFS));
        assertFalse(ProofStage.current(c));
    }
}
