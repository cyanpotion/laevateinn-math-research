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

class ProofDraftInductionTest {
    // Each conjunction leaves a sibling goal. Each zero case introduces a nested induction on m.
    private static final Declaration LONG = new Declaration("Trial.multiple",
            "(n m : Nat) (w : List Bool) : " + "n + m = m + n ∧ ".repeat(45)
                    + "m + n = n + m ∧ List.reverse (List.reverse w) = w", """
            constructor
            induction n with
            | zero =>
              induction m with
              | zero => rfl
              | succ k ih =>
                rw [Nat.add_succ, Nat.succ_add]
                rw [ih]
            | succ k ih =>
              rw [Nat.succ_add, Nat.add_succ]
              rw [ih]
            """.repeat(45) + """
            constructor
            induction m with
            | zero =>
              induction n with
              | zero => rfl
              | succ k ih =>
                rw [Nat.add_succ, Nat.succ_add]
                rw [ih]
            | succ k ih =>
              rw [Nat.succ_add, Nat.add_succ]
              rw [ih]
            induction w with
            | nil => rfl
            | cons b t ih =>
              induction t with
              | nil => rfl
              | cons c u ih1 => rw [List.reverse_reverse]""");

    private static final List<Declaration> EXAMPLES = List.of(
            new Declaration("Trial.odd",
                    "(n : Nat) : (Nat.rec 0 (fun i s => s + (2 * i + 1)) n : Nat) = n * n", """
                    induction n with
                    | zero => rfl
                    | succ k ih =>
                      rw [Nat.mul_succ, Nat.succ_mul k k, ← ih, Nat.add_assoc]
                      rw [← Nat.add_assoc k k 1, ← Nat.two_mul k]"""),
            new Declaration("Trial.bound", "(n : Nat) : 1 ≤ 2 ^ n", """
                    induction n with
                    | zero => exact Nat.le_refl 1
                    | succ k ih =>
                      rw [Nat.pow_succ, Nat.mul_two]
                      exact Nat.le_trans ih (Nat.le_add_right (2 ^ k) (2 ^ k))"""),
            new Declaration("Trial.gauss", "(n : Nat) : 2 * List.sum (List.range n) + n = n * n", """
                    induction n with
                    | zero => rfl
                    | succ k ih =>
                      rw [List.range_succ, List.sum_append, List.sum_singleton, Nat.mul_add]
                      rw [Nat.mul_succ, Nat.succ_mul k k, ← ih, Nat.two_mul k]
                      simp only [Nat.add_assoc]"""),
            new Declaration("Trial.oddMap",
                    "(n : Nat) : List.sum (List.map (fun i : Nat => 2 * i + 1) (List.range n)) = n * n", """
                    induction n with
                    | zero => rfl
                    | succ k ih =>
                      rw [List.range_succ, List.map_append, List.sum_append, List.map_singleton, List.sum_singleton, ih]
                      rw [Nat.mul_succ, Nat.succ_mul k k, Nat.two_mul k]
                      simp only [Nat.add_assoc]"""), LONG);
    private static final List<String> TARGETS = EXAMPLES.stream().map(Declaration::target).toList();

    private static Formalization.Inventory examples(Path root) throws IOException {
        LeanToolchains.lock(root, System.getProperty("laevateinn.test.nativeVersion", "4.37.1"));
        var claims = new ArrayList<Formalization.Claim>();
        var register = JSON.createObjectNode();
        var rows = register.putArray("claims");
        for (var item : EXAMPLES) {
            String id = "C" + (claims.size() + 1);
            String header = "theorem " + item.target() + " " + item.statement();
            claims.add(new Formalization.Claim(id, item.target(), sha256(header.getBytes(UTF_8)), true));
            rows.addObject().put("id", id).put("target", item.target());
        }
        byte[] reg = JSON.writeValueAsBytes(register);
        byte[] tex = """
                The first n odd numbers sum to n squared (recursion and list versions).
                For natural n, 2^n is at least one.
                Twice the sum from zero to n exclusive, plus n, equals n squared.
                A conjunction of 45 copies of addition commutativity, its converse, and list reversal twice.
                """.getBytes(UTF_8);
        Files.write(Files.createDirectories(root.resolve("manuscript")).resolve("main.tex"), tex);
        Files.write(Files.createDirectories(root.resolve("research")).resolve("claims.json"), reg);
        var draft = ProofDraft.assemble(TARGETS, JSON.valueToTree(EXAMPLES));
        for (var entry : draft.files().entrySet()) Files.write(root.resolve(entry.getKey()), entry.getValue());
        return new Formalization.Inventory("fixed", "trial", sha256(reg), Map.of("main.tex", sha256(tex)),
                true, List.of(), claims);
    }

    @Test void checkedTemplatesRoundTripThroughTheNativeInputGate(@TempDir Path root) throws Exception {
        var inventory = examples(root);
        var fixed = NativeProofInputs.freeze(ProofSource.freeze(new ProofInputs(root), inventory));
        assertEquals(TARGETS, fixed.targets());
        String solution = Files.readString(root.resolve("lean/Solution.lean"));
        assertTrue(solution.contains("  induction n with\n  | zero =>\n    rfl\n  | succ k ih =>\n    rw"));
        assertFalse(solution.contains("sorry"));
        assertTrue(LONG.proof().length() > 8192 && LONG.proof().lines().count() > 32);
        assertTrue(solution.contains("    induction t with\n    | nil =>\n      rfl\n    | cons c u ih1 =>"));
        assertTrue(ProofDraft.instructions().contains(JSON.writeValueAsString(EXAMPLES.getFirst().proof())));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void nativeKernelAndComparatorCheckShortLongAndNestedProofs(@TempDir Path root) throws Exception {
        var inventory = examples(root);
        String previous = System.setProperty(NativeProofReplay.ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var outcome = LocalProofVerifier.verify(root, inventory);
            assertTrue(outcome.result().passed(), outcome.result()::report);
            assertEquals(Set.of("C1", "C2", "C3", "C4", "C5"), outcome.result().both());
            var replay = JSON.readValue(outcome.replayBytes(), Formalization.Replay.class);
            assertEquals(List.of(Formalization.Tool.LEAN, Formalization.Tool.COMPARATOR),
                    replay.runs().stream().map(Formalization.Run::tool).toList());
            for (var run : replay.runs()) {
                assertEquals(TARGETS, run.targets().stream().map(Formalization.Target::target).toList());
                for (var target : run.targets()) {
                    // Lean's List.range_succ and List.sum_append use propext. No extra axiom is needed.
                    boolean usesList = Set.of("Trial.gauss", "Trial.oddMap", "Trial.multiple").contains(target.target());
                    assertEquals(usesList ? List.of("propext") : List.of(), target.axioms(), target.target());
                }
            }
        } finally {
            if (previous == null) System.clearProperty(NativeProofReplay.ROOT);
            else System.setProperty(NativeProofReplay.ROOT, previous);
        }
    }

    private static void invalid(String statement, String proof) {
        var rows = JSON.createArrayNode();
        rows.addObject().put("target", "Trial.bad").put("statement", statement).put("proof", proof);
        assertThrows(IOException.class, () -> ProofDraft.assemble(List.of("Trial.bad"), rows), statement + "\n" + proof);
    }

    @Test void inductionHasExactlyTwoBranchesAndSeparateScopes() {
        String statement = "(n a : Nat) (m : Int) : n = n";
        String start = "induction n with\n";
        for (String body : List.of(
                "| zero => rfl", "| succ k ih => rfl\n| zero => rfl",
                "| zero =>\n| succ k ih => rfl", "| zero => rfl\n| succ k ih =>",
                "| zero => rfl\n| succ k ih => rfl\n| succ j ih1 => rfl",
                "| zero => exact ih\n| succ k ih => rfl", "| zero => exact k\n| succ k ih => rfl",
                "| zero => intro h\n| succ k ih => exact h", "| zero => rfl\n| succ a ih => rfl",
                "| zero => rfl\n| succ k ih => exact n", "| zero => rfl\n| succ k ih => induction k with",
                "| zero => rfl\n| succ k ih => rfl\n" + "rfl\n".repeat(27) + "run_tac IO.println 1")) {
            invalid(statement, start + body);
        }
        for (String variable : List.of("m", "u", "n generalizing n", "n generalizing m", "n generalizing u",
                "n generalizing a a", "m generalizing a")) {
            invalid(statement, "induction " + variable + " with\n| zero => rfl\n| succ k ih => rfl");
        }
        invalid("(w : List Bool) (n : Nat) : w = w",
                "induction w generalizing n with\n| nil => rfl\n| cons b t ih => rfl");
    }

    @Test void siblingGoalsRegainTheirOriginalScopeAndNestedBranchesRemainRestricted() throws Exception {
        String statement = "(n m : Nat) : n = n ∧ m = m";
        String first = "constructor\ninduction n with\n| zero => rfl\n| succ k ih => rfl\n";
        String second = "induction m with\n| zero => rfl\n| succ k ih => rfl";
        var target = "Trial.scopes";
        var flat = new Declaration(target, statement, first + second);
        var draft = ProofDraft.assemble(List.of(target), JSON.valueToTree(List.of(flat)));
        assertTrue(draft.declarations().getFirst().proof().contains("  rfl\ninduction m with"));
        invalid(statement, first + second.replace("| zero => rfl", "| zero => exact ih"));
        invalid(statement, first + second.replace("induction m", "induction k"));
        invalid(statement, first + second.replace("| zero => rfl", "| zero => exact k"));

        String nested = """
                induction n with
                | zero =>
                  induction m with
                  | zero => rfl
                  | succ j ih => rfl
                | succ k ih => rfl""";
        for (String line : List.of("exact ih", "exact j", "exact n", "exact m", "run_tac IO.println 1",
                "exact (by sorry)", "set_option maxHeartbeats 0", "rfl\n#eval 1", "rfl\ntheorem other : True := by trivial"))
            invalid(statement, nested.replace("| zero => rfl", "| zero => " + line));
        invalid(statement, nested.replace("| succ k ih => rfl", "| succ k ih => exact j"));
        invalid(statement, nested.replace("| succ j ih => rfl", "| succ j ih =>"));
        invalid(statement, nested.replace("  | succ j ih => rfl\n", ""));
        assertFalse(ProofDraft.instructions().contains("最多 32 行"));
        assertFalse(ProofDraft.instructions().contains("单次归纳"));
        assertTrue(ProofDraft.instructions().contains("多次或嵌套归纳"));
    }

    @Test void pascalOnlyAcceptsTheClosedRecurrenceWithScopedIndices() throws IOException {
        String choose = "(Nat.rec (fun x : Nat => Nat.casesOn x 1 (fun _ => 0)) "
                + "(fun _ f x => Nat.casesOn x 1 (fun y => f y + f (Nat.succ y))) n k : Nat)";
        assertTrue(ProofDraft.instructions().contains(choose));
        for (String term : List.of(choose.replace("=> 0", "=> 1"), choose.replace(" + ", " * "),
                choose.replace("=> f y", "=> f n"), choose.replace("n k :", "n _ :"),
                choose.replace("n k :", "(n + x) k :"), choose.replace("n k :", "(n + k) z :"),
                choose.replace("n k :", "(Nat.succ n k :"), choose.replace(" : Nat)", " : Int)"),
                (choose + " + ").repeat(11) + choose.replace("n k :", "n unknown :"),
                "Nat.casesOn n 1 (fun _ => 0)")) {
            invalid("(n k : Nat) : " + term + " = n", "rfl");
        }
        String sum = "(Nat.rec 0 (fun i s => s + " + choose.replace("n k :", "n i :") + ") (Nat.succ n) : Nat)";
        for (String term : List.of(sum.replace("n i :", "n s :"), sum.replace("(Nat.succ n)", "(Nat.succ i)"),
                sum + " + i",
                "List.sum (List.map (fun i : Nat => i) (List.range (Nat.succ i)))")) {
            invalid("(n : Nat) : " + term + " = n", "rfl");
        }
        String deep = "(".repeat(90) + choose + ")".repeat(90);
        String upper = "(Nat.succ ".repeat(50) + "n" + ")".repeat(50);
        String nested = sum.replace("(Nat.succ n)", upper);
        String term = "Nat.rec 0 (fun i s => s + " + "(".repeat(60) + "i" + ")".repeat(60) + ") n";
        for (String expr : List.of(deep, nested, term, "Nat.succ " + choose, (choose + " + ").repeat(11) + choose)) {
            var row = new Declaration("T", "(n k : Nat) : " + expr + " = " + expr, "rfl");
            assertEquals(row, ProofDraft.assemble(List.of("T"), JSON.valueToTree(List.of(row))).declarations().getFirst());
        }
        for (int i = 1; i < choose.length(); i++) {
            invalid("(n k : Nat) : " + choose.substring(0, i), "rfl");
        }
    }

    @Test void noArbitraryFunctionOrUnboundNameInsideOrOutsideASum() {
        for (String term : List.of("Nat.rec", "Nat.rec 1 (fun i s => s + i) n",
                "Nat.rec 0 (fun n s => s + n) n", "Nat.rec 0 (fun i i => i + i) n",
                "Nat.rec 0 (fun i s => s * i) n", "Nat.rec 0 (fun i s => s + s) n",
                "Nat.rec 0 (fun i s => s + i - 1) n", "Nat.rec 0 (fun i s => s + i) i",
                "Nat.rec 0 (fun i s => s + (by sorry)) n", "Nat.rec 0 (fun i s => s + i) n + s",
                "Nat.rec 0 (fun i s => s + " + "(".repeat(32) + "z" + ")".repeat(32) + ") n",
                "List.map (fun i : Nat => i) (List.range n)", "List.sum (List.map (fun i => i) (List.range n))",
                "List.sum (List.map (fun i : Nat => i) (List.range n) + n)",
                "List.sum (List.map (fun i : Nat => i) (List.range n)) + i",
                "List.sum (List.map (fun i : Nat => IO.println i) (List.range n))",
                "List.sum (List.map (fun i : Nat => i) (List.range n)", "(fun i : Nat => i) n")) {
            invalid("(n : Nat) : " + term + " = n", "rfl");
        }
    }

    @Test void rewriteAndSimplificationNeverAcceptArbitraryTermsOrCommands() {
        for (String line : List.of("run_tac", "rfl; sorry", "exact sorry", "rw [← ih, *]", "rw [Nat.two_mul (by sorry)]",
                "rw [Nat.succ_mul k unknown]", "rw [Nat.add_assoc k k k z]", "rw [Nat.two_mul k]\n#eval 0",
                "simp only [*, ih]", "simp only [← ih]", "simp only [Nat.add_assoc,]", "simp only [ih] at *")) {
            invalid("(n : Nat) : n = n", "induction n with\n| zero => rfl\n| succ k ih => " + line);
        }
    }
}
