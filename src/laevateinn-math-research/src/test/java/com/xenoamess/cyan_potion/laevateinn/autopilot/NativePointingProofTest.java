package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft;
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
import static org.junit.jupiter.api.Assertions.*;

/** A disposable two-claim manuscript. No data or approvals from the comparison paper are used. */
class NativePointingProofTest {
    private static final String NATIVE = "laevateinn.proof.nativeRoot";
    private static final String INTRO = "A marked unit has weight one plus the number of red doubles before it.";
    private static final String EXAMPLE = "Reversal sends red, mark, blue to blue, mark, red with weights two and one.";
    private static final String GENERAL = "For any j earlier doubles, complementary colors give weights summing to 2+j.";
    private static final String PROOF = "Each of the j positions contributes one red across both readings.";
    private static final Declaration REVERSAL = new Declaration("Pointing.reversalExample",
            ": List.reverse (List.cons (Option.some true) (List.cons Option.none (List.cons (Option.some false) List.nil)))"
                    + " = List.cons (Option.some false) (List.cons Option.none (List.cons (Option.some true) List.nil))"
                    + " ∧ 1 + List.count (Option.some true) (List.cons (Option.some true) List.nil) = 2"
                    + " ∧ 1 + List.count (Option.some true) (List.reverse (List.cons (Option.some false) List.nil)) = 1",
            "decide");
    private static final Declaration COMPLEMENT = new Declaration("Pointing.complementaryColorWeights",
            "(w : List Bool) : 1 + List.count true w + (1 + List.count true (List.map Bool.not w)) = 2 + List.length w", """
            induction w with
            | nil => rfl
            | cons b t ih =>
              apply Or.elim (Bool.eq_false_or_eq_true b)
              intro hr
              simp [hr]
              rw [← Nat.add_assoc 2, ← ih]
              simp only [Nat.add_left_comm, Nat.add_comm]
              intro hb
              simp [hb]
              rw [← Nat.add_assoc 2, ← ih]
              simp only [Nat.add_left_comm, Nat.add_comm]""");

    private static Stage.Context start(Path root) throws Exception {
        var game = Path.of(".");
        var profile = root.resolve("profile");
        var book = new Notebook(game, profile, root.resolve("collection"));
        String lock = "leanprover/lean4:v" + System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        String id = book.start(book.topics().add("Pointing", "Count marked weights.").id(), lock).id();
        book.saveDraft(id, "Pointing", String.join("\n", INTRO, EXAMPLE, GENERAL, PROOF));
        var policy = new RuleLoader(game.resolve("math_research_public")).snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var run = book.saveRun(id, ResearchRun.start(id, 4).dispatch(revision, policy));
        return new Stage.Context(book, game, profile, run, 1, 70, revision);
    }

    private static Stage.Answer proposal(Declaration second) {
        var data = JSON.createObjectNode();
        var claims = data.putArray("claims");
        claims.addObject().put("target", REVERSAL.target()).put("statement", EXAMPLE)
                .put("line", 2).put("premises", INTRO).put("evidenceLine", 2);
        claims.addObject().put("target", COMPLEMENT.target()).put("statement", GENERAL)
                .put("line", 3).put("premises", INTRO).put("evidenceLine", 4);
        data.set("declarations", JSON.valueToTree(List.of(REVERSAL, second)));
        return new Stage.Answer(data, "proposal", false);
    }

    @Test void onlyFixedNegationAndTwoCorrectlyScopedCasesAreAllowed() {
        String target = COMPLEMENT.target();
        for (String term : List.of("List.map Bool.not", "List.map Bool.not u", "List.map (Bool.not) w",
                "List.map Bool.not (List.reverse w)", "List.map id w", "Bool.not", "List.map (fun b => b) w")) {
            var bad = new Declaration(target, "(w : List Bool) : " + term + " = w", "rfl");
            assertThrows(ProofDraft.InvalidDeclaration.class, () ->
                    ProofDraft.assemble(List.of(target), JSON.valueToTree(List.of(bad))), term);
        }
        for (String body : List.of("| zero => rfl\n| succ k ih => rfl", "| nil => rfl\n| cons b b ih => rfl",
                "| nil => exact t\n| cons b t ih => rfl", "| nil => intro h\n| cons b t ih => exact h",
                "| nil => rfl\n| cons b t ih => exact w", "| nil => rfl\n| cons b t ih => run_tac",
                "| nil => rfl\n| cons b t ih => induction t with", "| nil => rfl\n| cons b t ih =>")) {
            var bad = new Declaration(target, COMPLEMENT.statement(), "induction w with\n" + body);
            assertThrows(ProofDraft.InvalidDeclaration.class, () ->
                    ProofDraft.assemble(List.of(target), JSON.valueToTree(List.of(bad))), body);
        }
    }

    @Test void firstRejectionNamesTheFieldWithoutCarryingTheUntrustedPayload(@TempDir Path root) throws Exception {
        var context = start(root);
        String t = COMPLEMENT.target();
        var cases = List.of(new Declaration("Private.goal", ": True", "rfl"),
                new Declaration(t, "(p : Rat) : Private.conv p = p", "rfl"),
                new Declaration(t, COMPLEMENT.statement(), "induction w with\n| nil => rfl"),
                new Declaration(t, COMPLEMENT.statement(), COMPLEMENT.proof().replace("simp [hr]", "Private tactic")));
        var hints = List.of("target", "statement", "归纳", "proof 展开后第 7 行");
        for (int i = 0; i < cases.size(); i++) {
            var result = new ProofStage().apply(context, proposal(cases.get(i)), null);
            assertFalse(result.requiresPlayer());
            assertTrue(result.receipts().isEmpty());
            assertEquals(1, result.gaps().size());
            String hint = result.gaps().getFirst();
            assertTrue(hint.contains("declarations 第 2 项") && hint.contains(hints.get(i)), hint);
            assertFalse(hint.contains("Private"));
            assertEquals(hint, ProofStage.nativeFailureAdvice(hint));
            assertEquals("", ProofStage.nativeFailureAdvice(hint + " Private"));
            assertEquals("", ProofStage.nativeFailureAdvice(hint.replace("第 2 项", "第 2147483648 项")));
            if (i == 3) assertEquals("", ProofStage.nativeFailureAdvice(hint.replace("7 行", "2147483648 行")));
            assertTrue(context.notebook().store().readEvidence(context.id(), "research/proofs/candidates/v1.json").isEmpty());
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void nativeReplayAuditsTheExampleAndTheUnboundedPrefix(@TempDir Path root) throws Exception {
        var c = start(root);
        var stage = new ProofStage();
        var pending = stage.apply(c, proposal(COMPLEMENT), null);
        assertTrue(pending.requiresPlayer(), pending.gaps().toString());
        assertTrue(pending.receipts().isEmpty());
        var form = ClaimDesk.template(c.notebook(), c.id(), 1, c.home(), c.profile())
                .replace("启用候选=否", "启用候选=是").replace("全文核定=否", "全文核定=是");
        ClaimDesk.save(c.notebook(), c.id(), 1, c.home(), c.profile(), form);
        assertFalse(ProofStage.current(c));
        String previous = System.setProperty(NATIVE, System.getProperty("laevateinn.test.nativeLean"));
        Stage.Evidence result;
        try {
            result = stage.apply(c, new Stage.Answer(JSON.readTree("{\"claims\":[]}"), "review", false), null);
        } finally {
            if (previous == null) System.clearProperty(NATIVE);
            else System.setProperty(NATIVE, previous);
        }
        assertTrue(result.gaps().isEmpty(), result.gaps().toString());
        assertTrue(ProofStage.currentSummary(c).orElseThrow().contains("两项同时通过 2/2"));
        var receipt = result.receipts().stream().filter(r -> r.check() == StepReport.Check.LOCAL_PROOFS)
                .findFirst().orElseThrow();
        var path = "research/proofs/" + receipt.location().substring("sha256:".length()) + ".json";
        var replay = JSON.readValue(c.notebook().store().readEvidence(c.id(), path).orElseThrow(), Formalization.Replay.class);
        assertEquals(List.of(Formalization.Tool.LEAN, Formalization.Tool.COMPARATOR),
                replay.runs().stream().map(Formalization.Run::tool).toList());
        for (var run : replay.runs()) {
            assertFalse(run.isolated());
            assertEquals(List.of(REVERSAL.target(), COMPLEMENT.target()),
                    run.targets().stream().map(Formalization.Target::target).toList());
            assertEquals(List.of(), run.targets().getFirst().axioms());
            assertEquals(List.of("propext"), run.targets().getLast().axioms());
        }
    }
}
