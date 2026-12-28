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

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ProofPascalNativeTest {
    // Row zero contains a single 1 followed by zeros. Each successor row adds adjacent entries.
    private static String choose(String row, String column) {
        return "(Nat.rec (fun x : Nat => Nat.casesOn x 1 (fun _ => 0)) "
                + "(fun _ f x => Nat.casesOn x 1 (fun y => f y + f (Nat.succ y))) "
                + row + " " + column + " : Nat)";
    }

    private static String prefix(String row, String count) {
        return "(Nat.rec 0 (fun i s => s + " + choose(row, "i") + ") " + count + " : Nat)";
    }

    private static String sum(String count) {
        return "List.sum (List.map (fun i : Nat => " + choose("n", "i") + ") (List.range " + count + "))";
    }

    private static List<Declaration> declarations() {
        String sn = "(Nat.succ n)", sm = "(Nat.succ m)", sk = "(Nat.succ k)";
        String ssn = "(Nat.succ " + sn + ")", ssm = "(Nat.succ " + sm + ")";
        String row = prefix("n", sn), extra = prefix("n", ssn);
        return List.of(
                new Declaration("Pascal.origin", ": " + choose("0", "0") + " = 1", "rfl"),
                new Declaration("Pascal.beyond", "(k : Nat) : " + choose("0", sk) + " = 0", "rfl"),
                new Declaration("Pascal.base", "(n : Nat) : " + choose("n", "0") + " = 1", """
                        induction n with
                        | zero => rfl
                        | succ t ih => rfl"""),
                new Declaration("Pascal.step", "(n k : Nat) : " + choose(sn, sk) + " = "
                        + choose("n", "k") + " + " + choose("n", sk), "rfl"),
                new Declaration("Pascal.next", "(n m : Nat) : " + prefix("n", sm) + " = "
                        + prefix("n", "m") + " + " + choose("n", "m"), "rfl"),
                new Declaration("Pascal.nextRow", "(n m : Nat) : " + prefix(sn, ssm) + " = "
                        + prefix(sn, sm) + " + (" + choose("n", "m") + " + " + choose("n", sm) + ")", "rfl"),
                new Declaration("Pascal.prefix", "(n m : Nat) : " + prefix(sn, sm) + " = "
                        + prefix("n", "m") + " + " + prefix("n", sm), """
                        induction m with
                        | zero =>
                          rw [Pascal.next n 0, Pascal.base]
                          rfl
                        | succ k ih =>
                          rw [Pascal.nextRow n k, ih, Nat.add_add_add_comm]"""),
                new Declaration("Pascal.outside", "(n k : Nat) : " + choose("n", "(Nat.succ (n + k))") + " = 0", """
                        induction n generalizing k with
                        | zero => rfl
                        | succ t ih =>
                          rw [Nat.succ_add, Pascal.step, ih, Nat.zero_add]
                          exact ih (Nat.succ k)"""),
                new Declaration("Pascal.diag", "(n : Nat) : " + choose("n", sn) + " = 0", "exact Pascal.outside n 0"),
                new Declaration("Pascal.extend", "(n : Nat) : " + extra + " = " + row + " + " + choose("n", sn), "rfl"),
                new Declaration("Pascal.diagPrefix", "(n : Nat) : " + prefix(sn, ssn) + " = " + row + " + " + extra,
                        "exact Pascal.prefix n (Nat.succ n)"),
                new Declaration("Pascal.last", "(n : Nat) : " + extra + " = " + row,
                        "rw [Pascal.extend n, Pascal.diag, Nat.add_zero]"),
                new Declaration("Pascal.total", "(n : Nat) : " + row + " = 2 ^ n", """
                        induction n with
                        | zero => rfl
                        | succ k ih =>
                          rw [Pascal.diagPrefix k, Pascal.last, ih, Nat.pow_succ, Nat.mul_two]"""),
                new Declaration("Pascal.bridge", "(n m : Nat) : " + sum("m") + " = " + prefix("n", "m"), """
                        induction m with
                        | zero => rfl
                        | succ k ih =>
                          rw [List.range_succ, List.map_append, List.sum_append, List.map_singleton, List.sum_singleton, ih]"""),
                new Declaration("Pascal.chooseRow", "(n : Nat) : " + sum(sn) + " = 2 ^ n",
                        "rw [Pascal.bridge, Pascal.total]"));
    }

    private static final List<Declaration> PROOFS = declarations();
    private static final List<String> TARGETS = PROOFS.stream().map(Declaration::target).toList();

    private static Formalization.Inventory prepare(Path root) throws IOException {
        LeanToolchains.lock(root, System.getProperty("laevateinn.test.nativeVersion", "4.37.1"));
        var draft = ProofDraft.assemble(TARGETS, JSON.valueToTree(PROOFS));
        for (var file : draft.files().entrySet()) Files.write(root.resolve(file.getKey()), file.getValue());
        var claims = new ArrayList<Formalization.Claim>();
        for (var lemma : PROOFS) {
            String header = "theorem " + lemma.target() + " " + lemma.statement();
            claims.add(new Formalization.Claim("C" + (claims.size() + 1), lemma.target(),
                    sha256(header.getBytes(UTF_8)), true));
        }
        byte[] register = JSON.writeValueAsBytes(Map.of("claims", claims));
        byte[] tex = "For every natural n, the sum of entries 0 through n of Pascal's row n is 2^n.".getBytes(UTF_8);
        Files.write(Files.createDirectories(root.resolve("manuscript")).resolve("main.tex"), tex);
        Files.write(Files.createDirectories(root.resolve("research")).resolve("claims.json"), register);
        return new Formalization.Inventory("fixed", "pascal", sha256(register), Map.of("main.tex", sha256(tex)),
                true, List.of(), claims);
    }

    @Test void nativeInputsPreserveTheGeneralizedInductionAndFullRowSum(@TempDir Path root) throws IOException {
        var inventory = prepare(root);
        var inputs = NativeProofInputs.freeze(ProofSource.freeze(new ProofInputs(root), inventory));
        assertEquals(TARGETS, inputs.targets());
        String solution = new String(inputs.solution(), UTF_8);
        assertTrue(solution.contains("induction n generalizing k with"));
        assertTrue(solution.contains("theorem Pascal.chooseRow (n : Nat) : " + sum("(Nat.succ n)") + " = 2 ^ n := by"));
        assertFalse(solution.contains("sorry"));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void kernelAndComparatorCheckEveryLemmaThroughTheListSum(@TempDir Path root) throws Exception {
        var inventory = prepare(root);
        String previous = System.setProperty(NativeProofReplay.ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var outcome = LocalProofVerifier.verify(root, inventory);
            assertTrue(outcome.result().passed(), outcome.result()::report);
            assertEquals(PROOFS.size(), outcome.result().both().size());
            var replay = JSON.readValue(outcome.replayBytes(), Formalization.Replay.class);
            assertEquals(List.of(Formalization.Tool.LEAN, Formalization.Tool.COMPARATOR),
                    replay.runs().stream().map(Formalization.Run::tool).toList());
            for (var run : replay.runs()) {
                assertEquals(TARGETS, run.targets().stream().map(Formalization.Target::target).toList());
                for (var target : run.targets()) {
                    assertTrue(target.dependenciesAudited(), target.target());
                    boolean usesLists = target.target().equals("Pascal.bridge") || target.target().equals("Pascal.chooseRow");
                    assertEquals(usesLists ? List.of("propext") : List.of(), target.axioms(), target.target());
                }
            }
        } finally {
            if (previous == null) System.clearProperty(NativeProofReplay.ROOT);
            else System.setProperty(NativeProofReplay.ROOT, previous);
        }
    }
}
