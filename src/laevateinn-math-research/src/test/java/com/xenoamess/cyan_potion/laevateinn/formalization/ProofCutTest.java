package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ProofCutTest {
    private static final String TARGET = "Pointed.uncoloredCut";
    private static final String ARGS = "(w : List Bool) (i : Nat) (l r : List Bool) : ";
    private static final String STITCH = "(List.append l (List.cons false r))";
    // false is a step of length one. An out-of-bounds slice is empty, never a valid mark.
    private static final String STATEMENT = ARGS
            + "(List.take 1 (List.drop i w) = List.cons false List.nil → "
            + "List.append (List.take i w) (List.cons false (List.drop (i + 1) w)) = w ∧ "
            + "List.length (List.take i w) = i) ∧ "
            + "List.take 1 (List.drop (List.length l) " + STITCH + ") = List.cons false List.nil ∧ "
            + "List.take (List.length l) " + STITCH + " = l ∧ List.drop (List.length l + 1) " + STITCH + " = r ∧ "
            + "List.length " + STITCH + " + List.count true " + STITCH
            + " = (List.length l + List.count true l) + 1 + (List.length r + List.count true r)";
    private static final String PROOF = """
            constructor
            intro h
            constructor
            rw [List.append_eq, ← List.drop_drop, ← List.singleton_append, ← h, List.take_append_drop, List.take_append_drop]
            apply List.length_take_of_le
            apply Nat.le_of_not_ge
            intro he
            apply List.cons_ne_nil false List.nil
            rw [← h]
            simp [he]
            rw [List.append_eq, ← List.drop_drop]
            simp [Nat.add_comm, Nat.add_left_comm, Nat.add_assoc]""";

    private static ProofDraft assemble(String statement, String proof) throws IOException {
        var row = new ProofDraft.Declaration(TARGET, statement, proof);
        return ProofDraft.assemble(List.of(TARGET), JSON.valueToTree(List.of(row)));
    }

    @Test void onlyCompleteSlicesWithBoundIndicesAndListsAreAccepted() throws IOException {
        for (String op : List.of("List.take", "List.drop")) {
            for (String index : List.of("0", "1", "i", "(i + 1)", "(List.length l)", "(List.length l + 1)")) {
                String term = op + " " + index + " " + STITCH;
                assemble(ARGS + term + " = " + term, "exact Eq.refl (" + term + ")");
            }
            for (String args : List.of("", " i", " 2 w", " -1 w", " x w", " (x + 1) w", " (i + 2) w",
                    " (i + i) w", " (i - 1) w", " (i + 1 + 1) w", " (Nat.succ i) w", " (List.length x) w",
                    " (List.length l + i) w", " (List.length (List.reverse l)) w", " (List.length l + 1 w",
                    " i x", " i w w", " i (List.reverse x)", " i (Private.call w)", " i (List.drop x w)",
                    " i (List.take 1)", " i (List.take 1 w) l", " i (fun h => w)")) {
                String term = op + args;
                assertThrows(ProofDraft.InvalidDeclaration.class, () -> assemble(ARGS + term + " = w", "rfl"), term);
                assertThrows(ProofDraft.InvalidDeclaration.class, () ->
                        assemble(ARGS + "w = w", "exact Eq.refl (" + term + ")"), term);
            }
        }
        assertThrows(ProofDraft.InvalidDeclaration.class, () ->
                assemble("(w : List Bool) (h : List.take i w = w) (i : Nat) : True", "trivial"));
        assertThrows(ProofDraft.InvalidDeclaration.class, () ->
                assemble(ARGS + "w = w", "induction i with\n| zero => exact Eq.refl (List.drop k w)\n| succ k ih => rfl"));
        assertTrue(ProofDraft.instructions().contains("List.take 1 (List.drop i w) = List.cons false List.nil"));
    }

    @Test void nestedSlicesRetainTheExpressionDepthAndTokenLimits() throws IOException {
        String term = "List.take 1 (List.drop (List.length l + 1) " + STITCH + ")";
        assemble(ARGS + "(".repeat(29) + term + ")".repeat(29) + " = " + term, "rfl");
        assertThrows(ProofDraft.InvalidDeclaration.class, () ->
                assemble(ARGS + "(".repeat(30) + term + ")".repeat(30) + " = " + term, "rfl"));
        for (int i = "List.take".length(); i < term.length(); i++) {
            String partial = term.substring(0, i);
            assertThrows(ProofDraft.InvalidDeclaration.class, () -> assemble(ARGS + partial, "rfl"), partial);
        }
        String oversized = ARGS + ("List.length (List.take i w) + ").repeat(78) + "0 = 0";
        assertTrue(oversized.length() < 4096);
        assertThrows(ProofDraft.InvalidDeclaration.class, () -> assemble(oversized, "rfl"));
    }

    private static Formalization.Inventory prepare(Path root) throws IOException {
        LeanToolchains.lock(root, System.getProperty("laevateinn.test.nativeVersion", "4.37.1"));
        var draft = assemble(STATEMENT, PROOF);
        for (var file : draft.files().entrySet()) Files.write(root.resolve(file.getKey()), file.getValue());
        String header = "theorem " + TARGET + " " + STATEMENT;
        var claims = List.of(new Formalization.Claim("C1", TARGET, sha256(header.getBytes(UTF_8)), true));
        byte[] register = JSON.writeValueAsBytes(Map.of("claims", claims));
        byte[] tex = ("A path with steps of length one or two and one marked single step corresponds bijectively "
                + "to an ordered pair of arbitrary paths whose combined length is one less.").getBytes(UTF_8);
        Files.write(Files.createDirectories(root.resolve("manuscript")).resolve("main.tex"), tex);
        Files.write(Files.createDirectories(root.resolve("research")).resolve("claims.json"), register);
        return new Formalization.Inventory("fixed", "cut", sha256(register), Map.of("main.tex", sha256(tex)),
                true, List.of(), claims);
    }

    @Test void nativeInputsPreserveBothDirectionsAndTheLengthIdentity(@TempDir Path root) throws IOException {
        var inventory = prepare(root);
        var inputs = NativeProofInputs.freeze(ProofSource.freeze(new ProofInputs(root), inventory));
        assertEquals(List.of(TARGET), inputs.targets());
        assertEquals("theorem " + TARGET + " " + STATEMENT + " := by\n" + PROOF.indent(2),
                new String(inputs.solution(), UTF_8));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void kernelAndComparatorVerifyTheGeneralBijection(@TempDir Path root) throws Exception {
        var inventory = prepare(root);
        String previous = System.setProperty(NativeProofReplay.ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var outcome = LocalProofVerifier.verify(root, inventory);
            assertTrue(outcome.result().passed(), outcome.result()::report);
            assertEquals(1, outcome.result().both().size());
            var replay = JSON.readValue(outcome.replayBytes(), Formalization.Replay.class);
            assertEquals(List.of(Formalization.Tool.LEAN, Formalization.Tool.COMPARATOR),
                    replay.runs().stream().map(Formalization.Run::tool).toList());
            for (var run : replay.runs()) {
                assertEquals(1, run.targets().size());
                var target = run.targets().getFirst();
                assertEquals(TARGET, target.target());
                assertTrue(target.dependenciesAudited());
                assertEquals(List.of("propext"), target.axioms());
            }
        } finally {
            if (previous == null) System.clearProperty(NativeProofReplay.ROOT);
            else System.setProperty(NativeProofReplay.ROOT, previous);
        }
    }
}
