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

/** Separate words encode the path (double or unit) and the colors of its doubles in order. */
class NativeEmptyChoiceTest {
    private static final String NATIVE = "laevateinn.proof.nativeRoot";
    private static final String RULE = "A path is any finite word of doubles and units, including the empty word. "
            + "Each double gets one color in order, red or blue, with equal neighbors forbidden in the color word. "
            + "A mark selects a unit by splitting the path just before and after it.";
    private static final String UNIQUE = "Every path without doubles, including the empty path, has exactly one coloring.";
    private static final String UNMARKED = "Every path without units admits no mark.";

    // true in w denotes a double. In a color word true denotes red and false denotes blue.
    private static String legal(String colors) {
        return "(List.length " + colors + " = List.count true w"
                + " ∧ ¬ List.IsInfix (List.replicate 2 true) " + colors
                + " ∧ ¬ List.IsInfix (List.replicate 2 false) " + colors + ")";
    }

    // Give the witness explicitly and characterize every candidate, including the converse.
    private static final Declaration ONLY_COLOR = new Declaration("EmptyCases.onlyColor",
            "(w c : List Bool) (h : List.count true w = 0) : "
                    + legal("(List.nil : List Bool)") + " ∧ (" + legal("c") + " ↔ c = List.nil)", """
            rw [h]
            simp
            intro hc
            simp [hc]""");
    private static final Declaration NO_MARK = new Declaration("EmptyCases.noMark",
            "(w p s : List Bool) : List.count false w = 0 → ¬ (w = List.append p (List.cons false s))", """
            rw [imp_not_comm]
            intro hh
            rw [hh, List.append_eq, List.count_append]
            simp""");
    private static final List<Declaration> PROOFS = List.of(ONLY_COLOR, NO_MARK);

    private static Stage.Context propose(Path root, List<Declaration> declarations) throws Exception {
        var game = Path.of(".");
        var profile = root.resolve("profile");
        var book = new Notebook(game, profile, root.resolve("collection"));
        String lock = "leanprover/lean4:v" + System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        String id = book.start(book.topics().add("Empty choices", "Count colorings and marks.").id(), lock).id();
        book.saveDraft(id, "Empty choices", String.join("\n", RULE,
                UNIQUE, "The empty color word alternates and is the only word of the required length zero.",
                UNMARKED, "Any split around a marked unit would contribute at least one unit to the total."));
        var policy = new RuleLoader(game.resolve("math_research_public")).snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var run = book.saveRun(id, ResearchRun.start(id, 4).dispatch(revision, policy));
        var c = new Stage.Context(book, game, profile, run, 1, 70, revision);
        var data = JSON.createObjectNode();
        var claims = data.putArray("claims");
        claims.addObject().put("target", ONLY_COLOR.target()).put("statement", UNIQUE)
                .put("line", 2).put("premises", RULE).put("evidenceLine", 3);
        claims.addObject().put("target", NO_MARK.target()).put("statement", UNMARKED)
                .put("line", 4).put("premises", RULE).put("evidenceLine", 5);
        data.set("declarations", JSON.valueToTree(declarations));
        var pending = new ProofStage().apply(c, new Stage.Answer(data, "proposal", false), null);
        assertTrue(pending.requiresPlayer(), pending.gaps()::toString);
        assertTrue(pending.receipts().isEmpty());
        assertTrue(book.store().readEvidence(id, "research/proofs/candidates/v1.json").isPresent(), pending.gaps()::toString);
        return c;
    }

    @Test void restrictedDraftDoesNotApproveEitherClaim(@TempDir Path root) throws Exception {
        var c = propose(root, PROOFS);
        assertTrue(ClaimDesk.reviewed(c.notebook(), c.id(), 1, c.profile()).isEmpty());
        assertTrue(c.notebook().store().readEvidence(c.id(), "lean/Challenge.lean").isEmpty());
        assertTrue(c.notebook().store().readEvidence(c.id(), "lean/Solution.lean").isEmpty());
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
    void nativeReplayChecksTheUniqueWitnessAndEveryPossibleCut(@TempDir Path root) throws Exception {
        var c = propose(root, PROOFS);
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
        var solution = hash(store.readEvidence(c.id(), "lean/Solution.lean").orElseThrow());
        for (var run : replay.runs()) {
            assertFalse(run.isolated());
            assertEquals(solution, run.inputs().solutionSha256());
            assertEquals(PROOFS.size(), run.targets().size());
            for (int i = 0; i < PROOFS.size(); i++) {
                var proof = PROOFS.get(i);
                var target = run.targets().get(i);
                assertEquals(proof.target(), target.target());
                String header = "theorem " + proof.target() + " " + proof.statement();
                assertEquals(hash(header.getBytes(UTF_8)), target.statementSha256());
                assertTrue(target.dependenciesAudited());
                assertEquals(List.of("propext"), target.axioms());
            }
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void aDoubleCannotReplaceTheUnitAtTheMarkedCut(@TempDir Path root) throws Exception {
        // The single-double path supplies a counterexample with empty prefix and suffix.
        var wrongCut = new Declaration(NO_MARK.target(), NO_MARK.statement().replace("List.cons false", "List.cons true"),
                NO_MARK.proof());
        var c = propose(root, List.of(ONLY_COLOR, wrongCut));
        var result = replay(c);
        assertFalse(result.gaps().isEmpty());
        assertTrue(result.receipts().stream().noneMatch(r -> r.check() == StepReport.Check.LOCAL_PROOFS));
        assertFalse(ProofStage.current(c));
    }
}
