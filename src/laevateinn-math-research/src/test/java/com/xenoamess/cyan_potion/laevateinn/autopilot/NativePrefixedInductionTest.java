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

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.hash;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class NativePrefixedInductionTest {
    private static final String NATIVE = "laevateinn.proof.nativeRoot";
    private static final String WORDS = "Let u, v and w be finite Boolean words.";
    private static final String PREFIX = "If u is no longer than v, then wu is no longer than wv.";
    private static final String NUMBERS = "Let a, b and n be natural numbers with a at most b.";
    private static final String SHIFT = "Adding n on the right or on the left preserves the inequality.";
    private static final Declaration LENGTHS = new Declaration("Padding.prefixed",
            "(u v w : List Bool) : List.length u ≤ List.length v → "
                    + "List.length (List.append w u) ≤ List.length (List.append w v)", """
            intro h
            induction w with
            | nil => exact h
            | cons b t ih => exact Nat.succ_le_succ ih""");
    private static final Declaration TRANSLATION = new Declaration("Padding.translated",
            "(a b n : Nat) (h : a ≤ b) : a + n ≤ b + n ∧ n + a ≤ n + b", """
            constructor
            exact Nat.add_le_add_right h n
            induction n with
            | zero =>
              rw [Nat.zero_add, Nat.zero_add]
              exact h
            | succ k ih =>
              rw [Nat.succ_add, Nat.succ_add]
              exact Nat.succ_le_succ ih""");

    private static Stage.Context propose(Path root, Declaration lengths) throws Exception {
        var game = Path.of(".");
        var profile = root.resolve("profile");
        var book = new Notebook(game, profile, root.resolve("collection"));
        String lock = "leanprover/lean4:v" + System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        String id = book.start(book.topics().add("Common padding", "Compare lengths after padding.").id(), lock).id();
        book.saveDraft(id, "Common padding", String.join("\n", WORDS, PREFIX,
                "The empty prefix changes nothing. Each extra letter increases both lengths by one.",
                NUMBERS, SHIFT, "Use right monotonicity. On the left, start at zero and take successors."));
        var policy = new RuleLoader(game.resolve("math_research_public")).snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var run = book.saveRun(id, ResearchRun.start(id, 4).dispatch(revision, policy));
        var context = new Stage.Context(book, game, profile, run, 1, 70, revision);
        var data = JSON.createObjectNode();
        var claims = data.putArray("claims");
        claims.addObject().put("target", LENGTHS.target()).put("statement", PREFIX)
                .put("line", 2).put("premises", WORDS).put("evidenceLine", 3);
        claims.addObject().put("target", TRANSLATION.target()).put("statement", SHIFT)
                .put("line", 5).put("premises", NUMBERS).put("evidenceLine", 6);
        data.set("declarations", JSON.valueToTree(List.of(lengths, TRANSLATION)));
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

    @Test void bothInductionsCanBeProposedBeforeReview(@TempDir Path root) throws Exception {
        propose(root, LENGTHS);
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
    void leanAndComparatorCheckBothInductionsAfterTheirOpeningTactics(@TempDir Path root) throws Exception {
        var c = propose(root, LENGTHS);
        var result = replay(c);
        assertTrue(result.gaps().isEmpty(), result.gaps()::toString);
        assertTrue(ProofStage.currentSummary(c).orElseThrow().contains("两项同时通过 2/2"));
        var receipt = result.receipts().stream().filter(r -> r.check() == StepReport.Check.LOCAL_PROOFS)
                .findFirst().orElseThrow();
        var path = "research/proofs/" + receipt.location().substring("sha256:".length()) + ".json";
        var store = c.notebook().store();
        var replay = JSON.readValue(store.readEvidence(c.id(), path).orElseThrow(), Formalization.Replay.class);
        assertEquals(c.revision(), replay.revision());
        assertEquals(List.of(Formalization.Tool.LEAN, Formalization.Tool.COMPARATOR),
                replay.runs().stream().map(Formalization.Run::tool).toList());
        var solution = store.readEvidence(c.id(), "lean/Solution.lean").orElseThrow();
        String source = new String(solution, UTF_8);
        assertTrue(source.contains("  intro h\n  induction w with\n  | nil =>\n    exact h\n"));
        assertTrue(source.contains("  constructor\n  exact Nat.add_le_add_right h n\n  induction n with\n  | zero =>\n"));
        var proofs = List.of(LENGTHS, TRANSLATION);
        for (var run : replay.runs()) {
            assertFalse(run.isolated());
            assertEquals(hash(solution), run.inputs().solutionSha256());
            assertEquals(proofs.size(), run.targets().size());
            for (int i = 0; i < proofs.size(); i++) {
                var proof = proofs.get(i);
                var checked = run.targets().get(i);
                assertEquals(proof.target(), checked.target());
                String header = "theorem " + proof.target() + " " + proof.statement();
                assertEquals(hash(header.getBytes(UTF_8)), checked.statementSha256());
                assertTrue(checked.dependenciesAudited());
                assertTrue(checked.axioms().isEmpty());
            }
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void originalBoundCannotReplaceTheSuccessorProof(@TempDir Path root) throws Exception {
        var incorrect = new Declaration(LENGTHS.target(), LENGTHS.statement(),
                LENGTHS.proof().replace("exact Nat.succ_le_succ ih", "exact h"));
        var c = propose(root, incorrect);
        var result = replay(c);
        assertTrue(result.gaps().stream().anyMatch(gap -> gap.contains("本机 Lean 核验未完成（solution）")), result.gaps()::toString);
        assertTrue(result.receipts().stream().noneMatch(r -> r.check() == StepReport.Check.LOCAL_PROOFS));
        assertFalse(ProofStage.current(c));
    }
}
