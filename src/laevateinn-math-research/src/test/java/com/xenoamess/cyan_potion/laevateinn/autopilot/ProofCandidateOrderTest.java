package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ProofCandidateOrderTest {
    private static final Path GAME = Path.of(".");
    private static final String LEMMA = "Lemma 1. Adding zero on the left leaves n unchanged.";
    private static final String COROLLARY = "Corollary 1. The successor of zero plus n equals the successor of n.";
    private static final String A = "A｜3｜" + LEMMA + "｜n is natural｜｜L4｜Quick.leftZero\n";
    private static final String B = "B｜1｜" + COROLLARY + "｜n is natural｜A｜L2｜Quick.plusOne\n";

    private static Stage.Answer proposal() throws IOException {
        // The manuscript leads with the corollary. The proof inventory puts its lemma first.
        var data = JSON.readTree("""
                {"claims":[
                  {"line":3,"statement":"%s","premises":"n is natural","target":"Quick.leftZero","evidenceLine":4},
                  {"line":1,"statement":"%s","premises":"n is natural","target":"Quick.plusOne","evidenceLine":2}],
                 "declarations":[
                  {"target":"Quick.plusOne","statement":"(n : Nat) : 0 + n + 1 = n + 1","proof":"rw [Quick.leftZero]"},
                  {"target":"Quick.leftZero","statement":"(n : Nat) : 0 + n = n","proof":"exact Nat.zero_add n"}]}
                """.formatted(LEMMA, COROLLARY));
        return new Stage.Answer(data, "proposal", false);
    }

    @Test void activationPreservesPlayerOrderAndBindsEachTargetToItsOwnClaim(@TempDir Path root) throws Exception {
        var profile = root.resolve("profile");
        var collection = root.resolve("collection");
        var book = new Notebook(GAME, profile, collection);
        var id = book.start(book.topics().add("Successor", "Study successors.").id(), "leanprover/lean4:v4.37.1").id();
        book.saveDraft(id, "Successor", String.join("\n", COROLLARY, "Use Lemma 1 before adding one.", LEMMA, "By induction."));
        String header = ClaimDesk.template(book, id, 1, GAME, profile).lines()
                .filter(s -> s.startsWith("#")).collect(Collectors.joining("\n", "", "\n"));
        ClaimDesk.save(book, id, 1, GAME, profile, header + B + A);
        String policy = new RuleLoader(GAME.resolve("math_research_public")).snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        String revision = Stage.revisionOf(book, id);
        var run = book.saveRun(id, ResearchRun.start(id, 4).dispatch(revision, policy));
        var c = new Stage.Context(book, GAME, profile, run, 1, 70, revision);
        var pending = new ProofStage().apply(c, proposal(), null);
        assertTrue(pending.requiresPlayer(), pending.gaps()::toString);
        assertTrue(pending.receipts().isEmpty());

        var restored = new Notebook(GAME, profile, collection);
        String form = ClaimDesk.template(restored, id, 1, GAME, profile)
                .replace("启用候选=否", "启用候选=是").replace("全文核定=否", "全文核定=是");
        assertTrue(form.contains("启用候选=是") && form.endsWith(B + A));
        String swapped = B.replace("Quick.plusOne", "Quick.leftZero") + A.replace("Quick.leftZero", "Quick.plusOne");
        for (String invalid : List.of(form.replace(B, ""), form + "C｜2｜Extra.｜无｜｜L2｜Quick.extra\n",
                form.replace(A, A.replace("Quick.leftZero", "Quick.other")), form.replace(B + A, swapped),
                form.replace(B, B.replace("｜1｜", "｜2｜")), form.replace(B, B.replace(COROLLARY, LEMMA)),
                form.replace("rw [Quick.leftZero]", "rfl"))) {
            assertThrows(IOException.class, () -> ClaimDesk.save(restored, id, 1, GAME, profile, invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> ClaimDesk.save(restored, id, 1, GAME, profile,
                form.replace(B, B.replace("Quick.plusOne", "Quick.leftZero"))));
        assertTrue(restored.store().readEvidence(id, "lean/Challenge.lean").isEmpty());
        assertTrue(restored.store().readEvidence(id, "lean/Solution.lean").isEmpty());
        assertTrue(ClaimDesk.reviewed(restored, id, 1, profile).isEmpty());

        ClaimDesk.save(restored, id, 1, GAME, profile, form);
        var reopened = new Notebook(GAME, profile, collection);
        assertTrue(ClaimDesk.template(reopened, id, 1, GAME, profile).endsWith(B + A));
        var review = ClaimDesk.reviewed(reopened, id, 1, profile).orElseThrow();
        assertEquals(List.of("B", "A"), review.rows().stream().map(ClaimDesk.Row::id).toList());
        var context = new Stage.Context(reopened, GAME, profile, reopened.run(id).orElseThrow(), 1, 70, revision);
        var inventory = ProofStageInventory.read(context, review, "order-check", true);
        assertEquals(List.of("A", "B"), inventory.claims().stream().map(Formalization.Claim::id).toList());
        var solution = new String(reopened.store().readEvidence(id, "lean/Solution.lean").orElseThrow(), UTF_8);
        int lemma = solution.indexOf("theorem Quick.leftZero");
        assertTrue(lemma >= 0 && lemma < solution.indexOf("theorem Quick.plusOne"));
        assertTrue(solution.contains("rw [Quick.leftZero]"));
        assertFalse(ProofStage.current(context));
    }
}
