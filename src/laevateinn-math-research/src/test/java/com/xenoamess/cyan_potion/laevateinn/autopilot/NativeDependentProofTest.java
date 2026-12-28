package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ArrayNode;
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

/** Three independently registered claims in a synthetic manuscript, each using the previous result. */
class NativeDependentProofTest {
    private static final String NATIVE = "laevateinn.proof.nativeRoot";
    private static final String INTRO = "A Boolean word has weight one plus its number of true entries.";
    private static final String COUNTS = "The true counts of a word and its complement sum to its length.";
    private static final String WEIGHTS = "The weights of a word and its complement sum to two plus its length.";
    private static final String REVERSED = "After reversing both words the weights still sum to two plus the original length.";
    private static final Declaration PARTITION = new Declaration("Marked.partition",
            "(w : List Bool) : List.count true w + List.count true (List.map Bool.not w) = List.length w", """
            induction w with
            | nil => rfl
            | cons b t ih =>
              apply Or.elim (Bool.eq_false_or_eq_true b)
              intro hr
              simp [hr]
              rw [Nat.add_assoc, Nat.add_comm 1, ← Nat.add_assoc, ih]
              intro hb
              simp [hb]
              rw [← Nat.add_assoc, ih]""");
    private static final Declaration COMPLEMENT = new Declaration("Marked.complement",
            "(w : List Bool) : 1 + List.count true w + (1 + List.count true (List.map Bool.not w)) = 2 + List.length w",
            "rw [Nat.add_add_add_comm, Marked.partition]");
    private static final Declaration REVERSAL = new Declaration("Marked.reversed",
            "(w : List Bool) : 1 + List.count true (List.reverse w)"
                    + " + (1 + List.count true (List.reverse (List.map Bool.not w))) = 2 + List.length w",
            "rw [List.count_reverse, List.count_reverse]\nexact Marked.complement w");
    private static final List<Declaration> PROOFS = List.of(PARTITION, COMPLEMENT, REVERSAL);

    private static Stage.Context start(Path root) throws Exception {
        var game = Path.of(".");
        var profile = root.resolve("profile");
        var book = new Notebook(game, profile, root.resolve("collection"));
        String lock = "leanprover/lean4:v" + System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
        String id = book.start(book.topics().add("Word weights", "Count complementary colors.").id(), lock).id();
        book.saveDraft(id, "Word weights", String.join("\n", INTRO,
                COUNTS, "Exactly one entry in each complementary pair is true.",
                WEIGHTS, "Add the two unit offsets to the count identity.",
                REVERSED, "Reversal preserves each true count, so the weight identity applies."));
        var policy = new RuleLoader(game.resolve("math_research_public")).snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var run = book.saveRun(id, ResearchRun.start(id, 4).dispatch(revision, policy));
        return new Stage.Context(book, game, profile, run, 1, 70, revision);
    }

    private static Stage.Answer proposal(List<Declaration> declarations) {
        var data = JSON.createObjectNode();
        var claims = data.putArray("claims");
        var statements = List.of(COUNTS, WEIGHTS, REVERSED);
        for (int i = 0; i < PROOFS.size(); i++) {
            claims.addObject().put("target", PROOFS.get(i).target()).put("statement", statements.get(i))
                    .put("line", 2 * i + 2).put("premises", INTRO).put("evidenceLine", 2 * i + 3);
        }
        data.set("declarations", JSON.valueToTree(declarations));
        return new Stage.Answer(data, "proposal", false);
    }

    @Test void aReferenceCannotReplaceTheDeclarationOfItsPremise(@TempDir Path root) throws Exception {
        var c = start(root);
        var result = new ProofStage().apply(c, proposal(List.of(PARTITION, REVERSAL)), null);
        assertFalse(result.requiresPlayer());
        assertTrue(result.receipts().isEmpty());
        assertTrue(result.gaps().getFirst().contains("declarations 数量与清单不符"));
        assertTrue(c.notebook().store().readEvidence(c.id(), "research/proofs/candidates/v1.json").isEmpty());
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void nativeReplayAuditsEachLinkOfTheProof(@TempDir Path root) throws Exception {
        var c = start(root);
        var stage = new ProofStage();
        var pending = stage.apply(c, proposal(PROOFS), null);
        assertTrue(pending.requiresPlayer(), pending.gaps()::toString);
        assertTrue(pending.receipts().isEmpty());
        var form = ClaimDesk.template(c.notebook(), c.id(), 1, c.home(), c.profile())
                .replace("启用候选=否", "启用候选=是").replace("全文核定=否", "全文核定=是");
        ClaimDesk.save(c.notebook(), c.id(), 1, c.home(), c.profile(), form);
        assertTrue(ClaimDesk.reviewed(c.notebook(), c.id(), 1, c.profile()).isPresent());
        assertFalse(ProofStage.current(c));

        String previous = System.setProperty(NATIVE, System.getProperty("laevateinn.test.nativeLean"));
        Stage.Evidence result;
        try {
            result = stage.apply(c, new Stage.Answer(JSON.readTree("{\"claims\":[]}"), "review", false), null);
        } finally {
            if (previous == null) System.clearProperty(NATIVE);
            else System.setProperty(NATIVE, previous);
        }
        assertTrue(result.gaps().isEmpty(), result.gaps()::toString);
        assertTrue(ProofStage.currentSummary(c).orElseThrow().contains("两项同时通过 3/3"));
        var receipt = result.receipts().stream().filter(r -> r.check() == StepReport.Check.LOCAL_PROOFS)
                .findFirst().orElseThrow();
        var store = c.notebook().store();
        String path = "research/proofs/" + receipt.location().substring("sha256:".length()) + ".json";
        var bytes = store.readEvidence(c.id(), path).orElseThrow();
        var replay = JSON.readValue(bytes, Formalization.Replay.class);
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
                var checked = run.targets().get(i);
                assertEquals(proof.target(), checked.target());
                String header = "theorem " + proof.target() + " " + proof.statement();
                assertEquals(hash(header.getBytes(UTF_8)), checked.statementSha256());
                assertTrue(checked.dependenciesAudited());
                assertEquals(List.of("propext"), checked.axioms());
            }
        }

        // Drop only the middle comparison in memory. The corollary cannot vouch for its premise.
        var incomplete = JSON.readTree(bytes);
        ((ArrayNode) incomplete.at("/runs/1/targets")).remove(1);
        var inventory = store.readEvidence(c.id(), "research/proofs/" + replay.inventorySha256() + ".json").orElseThrow();
        var partial = Formalization.verify(store.open(c.id()).directory(), c.revision(), replay.session(),
                inventory, JSON.writeValueAsBytes(incomplete));
        assertTrue(partial.inventoryVerified());
        assertEquals(3, partial.lean().size());
        assertFalse(partial.both().contains(replay.runs().getFirst().targets().get(1).id()));
        assertFalse(partial.passed());
        assertEquals(List.of(StepReport.Check.INVENTORY), partial.receipts().stream().map(StepReport.Receipt::check).toList());
    }
}
