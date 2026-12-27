package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft.Declaration;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ProofDraftReversalTest {
    // A marked word is a pair of lists split at the distinguished unit, even among adjacent units.
    private static final String COLORS = "List.filterMap id (List.append u (List.cons Option.none v))";
    private static final List<Declaration> EXAMPLES = List.of(
            new Declaration("Marked.split",
                    "(u v : List (Option Bool)) : List.reverse (List.append u (List.cons Option.none v))"
                            + " = List.append (List.reverse v) (List.cons Option.none (List.reverse u))",
                    "simp only [List.append_eq, List.reverse_append, List.reverse_cons, List.append_assoc, List.singleton_append]"),
            new Declaration("Marked.involution",
                    "(u v : List (Option Bool)) : List.reverse (List.reverse u) = u ∧ List.reverse (List.reverse v) = v",
                    "exact And.intro (List.reverse_reverse u) (List.reverse_reverse v)"),
            new Declaration("Marked.alternating",
                    "(w : List (Option Bool)) (b : Bool) :"
                            + " (¬ List.IsInfix (List.replicate 2 b) (List.filterMap id (List.reverse w)))"
                            + " ↔ (¬ List.IsInfix (List.replicate 2 b) (List.filterMap id w))",
                    "rw [List.filterMap_reverse, ← List.reverse_infix, List.reverse_replicate, List.reverse_reverse]"),
            new Declaration("Marked.weight",
                    "(u v : List (Option Bool)) : 1 + List.count (Option.some true) u"
                            + " + (1 + List.count (Option.some true) (List.reverse v))"
                            + " = 2 + List.count (Option.some true) (List.append u (List.cons Option.none v))",
                    "rw [List.append_eq, List.count_append, List.count_reverse, Nat.add_add_add_comm]\nsimp"),
            new Declaration("Marked.length",
                    "(w : List (Option Bool)) : List.count Option.none (List.reverse w)"
                            + " + 2 * List.length (List.filterMap id (List.reverse w))"
                            + " = List.count Option.none w + 2 * List.length (List.filterMap id w)",
                    "rw [List.count_reverse, List.filterMap_reverse, List.length_reverse]"),
            new Declaration("Marked.counts",
                    "(w : List (Option Bool)) : List.count Option.none (List.reverse w) = List.count Option.none w"
                            + " ∧ List.length (List.filterMap id (List.reverse w)) = List.length (List.filterMap id w)",
                    "constructor\nrw [List.count_reverse]\nrw [List.filterMap_reverse, List.length_reverse]"),
            // In a fixed path the right segment reverses the left. If either segment has a
            // double step, its innermost color occurs twice across the marked unit.
            new Declaration("Marked.noFixedPoint",
                    "(u v : List (Option Bool)) : (¬ List.IsInfix (List.replicate 2 true) (" + COLORS + ")"
                            + " ∧ ¬ List.IsInfix (List.replicate 2 false) (" + COLORS + ")"
                            + " ∧ 0 < List.length (" + COLORS + ")) → ¬ (u = List.reverse v ∧ v = List.reverse u)", """
                    rw [imp_not_comm]
                    intro h
                    rw [And.right h]
                    apply Or.elim (List.eq_nil_or_concat (List.filterMap id u))
                    intro hn
                    simp [hn, List.append_eq]
                    intro he
                    apply Exists.elim he
                    intro t ht
                    apply Exists.elim ht
                    intro b hb
                    intro hp
                    apply Or.elim (Bool.eq_false_or_eq_true b)
                    intro hr
                    apply And.left hp
                    simp [hb, hr, List.append_eq]
                    constructor
                    constructor
                    rw [List.append_assoc]
                    rfl
                    intro hf
                    apply And.left (And.right hp)
                    simp [hb, hf, List.append_eq]
                    constructor
                    constructor
                    rw [List.append_assoc]
                    rfl"""));
    private static final List<String> TARGETS = EXAMPLES.stream().map(Declaration::target).toList();

    private static Formalization.Inventory examples(Path root) throws IOException {
        LeanToolchains.lock(root, System.getProperty("laevateinn.test.nativeVersion", "4.37.1"));
        var register = JSON.createObjectNode();
        var rows = register.putArray("claims");
        var claims = new ArrayList<Formalization.Claim>();
        for (var item : EXAMPLES) {
            String id = "C" + (claims.size() + 1);
            String header = "theorem " + item.target() + " " + item.statement();
            claims.add(new Formalization.Claim(id, item.target(), sha256(header.getBytes(UTF_8)), true));
            rows.addObject().put("id", id).put("target", item.target());
        }
        byte[] reg = JSON.writeValueAsBytes(register);
        byte[] tex = """
                None represents a unit step. Some true and some false represent red and blue double steps.
                The marked unit separates u and v. Reversing the word swaps and reverses the two pieces,
                so reversing twice restores both. Ignoring units, a repeated adjacent color occurs in one
                reading exactly when it occurs in the other. The weight is one plus the number of earlier
                red doubles. The two weights sum to two plus the total number of red doubles.
                Reversal preserves length s + 2k and the individual counts s of units and k of doubles.
                In alternating colorings with at least one double step, no marked path is fixed by reversal.
                """.getBytes(UTF_8);
        Files.write(Files.createDirectories(root.resolve("manuscript")).resolve("main.tex"), tex);
        Files.write(Files.createDirectories(root.resolve("research")).resolve("claims.json"), reg);
        var draft = ProofDraft.assemble(TARGETS, JSON.valueToTree(EXAMPLES));
        assertEquals(EXAMPLES, draft.declarations());
        for (var entry : draft.files().entrySet()) Files.write(root.resolve(entry.getKey()), entry.getValue());
        return new Formalization.Inventory("marked", "trial", sha256(reg), Map.of("main.tex", sha256(tex)),
                true, List.of(), claims);
    }

    @Test void allSevenStatementsSurviveTheRestrictedNativeGate(@TempDir Path root) throws IOException {
        var inventory = examples(root);
        var fixed = NativeProofInputs.freeze(ProofSource.freeze(new ProofInputs(root), inventory));
        assertEquals(TARGETS, fixed.targets());
        assertFalse(Files.readString(root.resolve("lean/Solution.lean")).contains("sorry"));
        assertTrue(ProofDraft.instructions().contains("List.filterMap id (List.reverse w)"));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void leanAndComparatorBothCheckEveryReversalClaim(@TempDir Path root) throws Exception {
        var inventory = examples(root);
        String previous = System.setProperty(NativeProofReplay.ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var outcome = LocalProofVerifier.verify(root, inventory);
            assertTrue(outcome.result().passed(), outcome.result()::report);
            assertEquals(Set.of("C1", "C2", "C3", "C4", "C5", "C6", "C7"), outcome.result().both());
            var replay = JSON.readValue(outcome.replayBytes(), Formalization.Replay.class);
            assertEquals(List.of(Formalization.Tool.LEAN, Formalization.Tool.COMPARATOR),
                    replay.runs().stream().map(Formalization.Run::tool).toList());
            for (var run : replay.runs()) {
                assertEquals(TARGETS, run.targets().stream().map(Formalization.Target::target).toList());
                for (var target : run.targets()) {
                    assertTrue(target.accepted() && target.statementMatches() && target.dependenciesAudited(), target.target());
                    assertFalse(target.hasPlaceholders(), target.target());
                    assertEquals(List.of("propext"), target.axioms(), target.target());
                }
            }
        } finally {
            if (previous == null) System.clearProperty(NativeProofReplay.ROOT);
            else System.setProperty(NativeProofReplay.ROOT, previous);
        }
    }

    @Test void listTemplatesRejectOtherSizesFunctionsAndCommandsBeforeLeanRuns() throws IOException {
        String arguments = "(w : List (Option Bool)) (b : Bool) (n : Nat) (f : Bool → Option Bool) : ";
        var pair = new Declaration("Marked.pair", arguments
                + "List.reverse (List.replicate 2 true) = List.replicate 2 true", "rw [List.reverse_replicate]");
        assertEquals(List.of(pair), ProofDraft.assemble(List.of(pair.target()),
                JSON.valueToTree(List.of(pair))).declarations());
        for (String term : List.of("List.replicate", "List.replicate 2", "List.replicate n b",
                "List.replicate 3 b", "List.replicate 999999999999999999 b", "List.replicate (2 ^ n) b",
                "(List.replicate) n b", "List.replicate 2 ^ n b", "List.replicate (2) b", "List.replicate 02 b",
                "List.replicate 2 (List.replicate 2 b)", "List.replicate 2 (List.replicate n b)",
                "List.filterMap", "List.filterMap id", "List.filterMap f w", "List.filterMap (id) w",
                "List.filterMap Option.some w", "List.filterMap (fun i : Bool => Option.some i) w",
                "List.filterMap id (List.map f w)", "List.filterMap id (by sorry)", "id w",
                "List.foldl f n w", "List.reverse (IO.println n)", "List.count (Option.some b) w\n#eval 0")) {
            reject(arguments + term + " = w", "rfl");
            reject(arguments + "w = w", "exact Eq.refl (" + term + ")");
        }
        for (String proof : List.of("rw [List.reverse]", "simp only [List.replicate]",
                "apply Exists.elimAt h", "rw [imp_not_comm, run_tac]", "exact Or.elim (Bool.eq_false_or_eq_true IO)",
                "apply List.eq_nil_or_concat (List.filterMap f w)", "exact List.reverse_infix.symm", "rw [List.reverse_reverse]\nrun_tac", "native_decide")) {
            reject(arguments + "List.reverse (List.reverse w) = w", proof);
        }
    }

    private static void reject(String statement, String proof) {
        var row = new Declaration("Marked.bad", statement, proof);
        assertThrows(IOException.class, () -> ProofDraft.assemble(List.of(row.target()), JSON.valueToTree(List.of(row))),
                statement + "\n" + proof);
    }
}
