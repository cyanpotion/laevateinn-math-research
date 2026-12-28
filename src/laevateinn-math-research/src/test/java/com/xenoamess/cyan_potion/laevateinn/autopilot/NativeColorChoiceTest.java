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
import static org.junit.jupiter.api.Assertions.*;

/** A disposable one-claim manuscript. Red is true, blue is false and the marked unit has no color. */
class NativeColorChoiceTest {
    private static final String NATIVE = "laevateinn.proof.nativeRoot";
    private static final String RULE = "Double steps must alternate red and blue after uncolored units are removed.";
    private static final String CLAIM = "Of the four independent colorings of D S D, exactly red-blue and blue-red are legal.";
    private static final String PROOF = "Removing the marked unit S makes the two doubles adjacent, ruling out both equal pairs.";

    private static final String COLORS = "List.filterMap id (List.cons (Option.some a)"
            + " (List.cons Option.none (List.cons (Option.some b) List.nil)))";
    private static final Declaration CHOICES = new Declaration("DSD.choices",
            "(a b : Bool) : (¬ List.IsInfix (List.replicate 2 true) (" + COLORS + ")"
                    + " ∧ ¬ List.IsInfix (List.replicate 2 false) (" + COLORS + "))"
                    + " ↔ (a = true ∧ b = false) ∨ (a = false ∧ b = true)", """
            apply Or.elim (Bool.eq_false_or_eq_true a)
            intro ha
            apply Or.elim (Bool.eq_false_or_eq_true b)
            intro hb
            rw [ha, hb]
            decide
            intro hc
            rw [ha, hc]
            decide
            intro hd
            apply Or.elim (Bool.eq_false_or_eq_true b)
            intro he
            rw [hd, he]
            decide
            intro hf
            rw [hd, hf]
            decide""");

    private static Stage.Context propose(Path root, Declaration declaration) throws Exception {
        var game = Path.of(".");
        var profile = root.resolve("profile");
        var book = new Notebook(game, profile, root.resolve("collection"));
        String lock = "leanprover/lean4:v" + System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        String id = book.start(book.topics().add("Color choices", "Color two doubles.").id(), lock).id();
        book.saveDraft(id, "Color choices", String.join("\n", RULE, CLAIM, PROOF));
        var policy = new RuleLoader(game.resolve("math_research_public")).snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var run = book.saveRun(id, ResearchRun.start(id, 4).dispatch(revision, policy));
        var c = new Stage.Context(book, game, profile, run, 1, 70, revision);
        var data = JSON.createObjectNode();
        data.putArray("claims").addObject().put("target", declaration.target()).put("statement", CLAIM)
                .put("line", 2).put("premises", RULE).put("evidenceLine", 3);
        data.set("declarations", JSON.valueToTree(List.of(declaration)));
        var pending = new ProofStage().apply(c, new Stage.Answer(data, "proposal", false), null);
        assertTrue(pending.requiresPlayer(), pending.gaps()::toString);
        assertTrue(pending.receipts().isEmpty());
        assertTrue(book.store().readEvidence(id, "research/proofs/candidates/v1.json").isPresent(), pending.gaps()::toString);
        return c;
    }

    @Test void restrictedProofStaysInertUntilReview(@TempDir Path root) throws Exception {
        var c = propose(root, CHOICES);
        var store = c.notebook().store();
        assertTrue(store.readEvidence(c.id(), "lean/Challenge.lean").isEmpty());
        assertTrue(store.readEvidence(c.id(), "lean/Solution.lean").isEmpty());
        assertFalse(ProofStage.current(c));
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
    void nativeReplayClassifiesAllFourPairs(@TempDir Path root) throws Exception {
        var c = propose(root, CHOICES);
        var result = replay(c);
        assertTrue(result.gaps().isEmpty(), result.gaps()::toString);
        assertTrue(ProofStage.currentSummary(c).orElseThrow().contains("两项同时通过 1/1"));
        var receipt = result.receipts().stream().filter(r -> r.check() == StepReport.Check.LOCAL_PROOFS)
                .findFirst().orElseThrow();
        var path = "research/proofs/" + receipt.location().substring("sha256:".length()) + ".json";
        var bytes = c.notebook().store().readEvidence(c.id(), path).orElseThrow();
        var replay = JSON.readValue(bytes, Formalization.Replay.class);
        assertEquals(c.revision(), replay.revision());
        assertEquals(List.of(Formalization.Tool.LEAN, Formalization.Tool.COMPARATOR),
                replay.runs().stream().map(Formalization.Run::tool).toList());
        for (var run : replay.runs()) {
            assertFalse(run.isolated());
            assertEquals(1, run.targets().size());
            var target = run.targets().getFirst();
            assertEquals(CHOICES.target(), target.target());
            assertTrue(target.dependenciesAudited());
            assertEquals(Set.of("propext", "Quot.sound"), Set.copyOf(target.axioms()));
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void nativeReplayRejectsAThirdLegalPair(@TempDir Path root) throws Exception {
        // Checking red-red twice leaves blue-blue legal, contradicting the same two-pair classification.
        String incomplete = CHOICES.statement().replace("List.replicate 2 false", "List.replicate 2 true");
        var c = propose(root, new Declaration(CHOICES.target(), incomplete, CHOICES.proof()));
        var result = replay(c);
        assertTrue(result.gaps().stream().anyMatch(g -> g.contains("两项同时通过 0/1")), result.gaps()::toString);
        assertTrue(result.receipts().stream().noneMatch(r -> r.check() == StepReport.Check.LOCAL_PROOFS));
        assertFalse(ProofStage.current(c));
    }
}
