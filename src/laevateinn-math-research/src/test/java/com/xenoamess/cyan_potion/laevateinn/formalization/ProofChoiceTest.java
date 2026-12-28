package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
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

class ProofChoiceTest {
    // Positions distinguish repeated occurrences. Wrapping each index in some reserves none for the basic choice.
    private static final String INDICES = "(List.filter (fun j : Nat => BEq.beq (List.getD p j Option.none) "
            + "(Option.some true)) (List.range (List.length p)))";
    private static final String CHOICES = "(List.cons Option.none (List.map Option.some " + INDICES + "))";
    private static final String BASIC = "List.count Option.none " + CHOICES + " = 1";
    private static final String COUNT = "List.count (Option.some i) " + CHOICES;
    private static final String TOTAL = "List.length " + CHOICES + " = 1 + List.count (Option.some true) p";
    private static final String CUT = "List.append p (List.cons Option.none s)";
    private static final String PREFIX = "(p : List (Option Bool)) ";
    private static final String INDEXED = PREFIX + "(i : Nat) ";

    private static String eligible(String word) {
        return "i < List.length p ∧ List.getD " + word + " i Option.none = Option.some true";
    }

    private static final List<Declaration> PROOFS = List.of(
            new Declaration("Ticket.basic", PREFIX + ": " + BASIC, "simp [List.count_eq_zero]"),
            new Declaration("Ticket.position", INDEXED + ": 0 < " + COUNT + " ↔ " + eligible("p"),
                    "simp [List.count_pos_iff]"),
            new Declaration("Ticket.number", "(l : List Nat) (i : Nat) : List.count (Option.some i) "
                    + "(List.cons Option.none (List.map Option.some l)) = List.count i l",
                    "simp [List.count_eq_countP, List.countP_map, Function.comp_def]"),
            new Declaration("Ticket.redCount", PREFIX + ": List.length " + INDICES + " = List.count (Option.some true) p", """
                    induction p with
                    | nil => rfl
                    | cons b t ih =>
                      rw [← List.countP_eq_length_filter, List.count_cons, ← ih]
                      simp [List.range_succ_eq_map, List.countP_map, Function.comp_def, List.countP_cons]
                      simp [List.countP_eq_length_filter]"""),
            new Declaration("Ticket.total", PREFIX + ": " + TOTAL, "rw [← Ticket.redCount]\nsimp [Nat.add_comm]"),
            new Declaration("Ticket.atRed", INDEXED + "(h : i < List.length p) "
                    + "(hr : List.getD p i Option.none = Option.some true) : " + COUNT + " = 1", """
                    rw [Ticket.number, List.count_filter, List.count_range]
                    simp [h]
                    simp
                    exact hr"""),
            new Declaration("Ticket.exactly", INDEXED + ": " + COUNT + " = 1 ↔ " + eligible("p"), """
                    constructor
                    intro hc
                    rw [← Ticket.position, hc]
                    decide
                    intro hr
                    exact Ticket.atRed p i (And.left hr) (And.right hr)"""),
            new Declaration("Ticket.absent", INDEXED + ": " + COUNT + " = 0 ↔ ¬ (" + eligible("p") + ")",
                    "simp [List.count_eq_zero]"),
            new Declaration("Ticket.before", "(p s : List (Option Bool)) (i : Nat) : (" + eligible("p")
                    + ") ↔ (" + eligible("(" + CUT + ")") + ")", """
                    simp [List.append_eq, List.getElem?_append]
                    intro hi
                    simp [hi]"""),
            new Declaration("Ticket.marked", "(w p s : List (Option Bool)) (i : Nat) (h : w = " + CUT + ") : "
                    + BASIC + " ∧ (" + COUNT + " = 1 ↔ " + eligible("w") + ") ∧ (" + COUNT + " = 0 ↔ ¬ ("
                    + eligible("w") + ")) ∧ " + TOTAL, """
                    rw [h, Ticket.exactly, Ticket.absent, Ticket.before p s i, Ticket.basic, Ticket.total]
                    simp"""));
    private static final List<String> TARGETS = PROOFS.stream().map(Declaration::target).toList();

    private static ProofDraft assemble(String statement, String proof) throws IOException {
        var test = new Declaration("Check.positions", statement, proof);
        return ProofDraft.assemble(List.of(test.target()), JSON.valueToTree(List.of(test)));
    }

    @Test void selectorsStayBoundToOneListAndALocalIndex() throws IOException {
        String args = "(p q : List (Option Bool)) (b : Bool) (i : Nat) : List.length ";
        for (String value : List.of("Option.none", "(Option.some false)", "(Option.some b)")) {
            var indices = INDICES.replace("(Option.some true)", value).replace("j", "hix");
            assemble(args + indices + " ≤ List.length p", "simp");
        }
        for (String invalid : List.of(
                INDICES.replace("j", "i"), INDICES.replace("j", "unbounded"),
                INDICES.replace("getD p j", "getD q j"), INDICES.replace("getD p j", "getD p i"),
                INDICES.replace("length p", "length q"), INDICES.replace("length p", "length j"),
                INDICES.replace("length p", "length (List.reverse p)"),
                INDICES.replace("BEq.beq", "Private.test"), INDICES.replace("Option.none", "Option.some b"),
                INDICES.replace("Option.some true", "Option.some j"), INDICES.replace("Option.some true", "Option.some x"),
                INDICES.replace("Option.some true", "Option.some (Bool.not b)"),
                INDICES.replace("List.getD p j Option.none", "Option.some true"),
                INDICES.replace("getD p", "getD z").replace("length p", "length z"),
                "(List.filter (fun j : Nat => true) (List.range (List.length p)))",
                "(List.filter b p)", "(List.map Option.some (List.reverse p))", "(List.map Option.some p q)",
                "(List.map (fun x => Option.some x) p)", "(List.map Option.some x)", "(List.map Option.some)")) {
            assertThrows(ProofDraft.InvalidDeclaration.class, () -> assemble(args + invalid + " = 0", "simp"), invalid);
        }
        assertThrows(ProofDraft.InvalidDeclaration.class, () -> assemble(args + INDICES + " = j", "simp"));
        assertThrows(ProofDraft.InvalidDeclaration.class, () -> assemble(args + INDICES + " = 0", "exact j"));
    }

    @Test void templatesRespectDepthAndTokenLimitsAndRejectTruncation() throws IOException {
        var args = PREFIX + ": List.length ";
        var plain = INDICES.substring(1, INDICES.length() - 1);
        var mapped = "List.map Option.some " + INDICES;
        for (String term : List.of(plain, mapped)) {
            int depth = term.equals(plain) ? 30 : 29;
            assemble(args + "(".repeat(depth) + term + ")".repeat(depth) + " = 0", "simp");
            assertThrows(ProofDraft.InvalidDeclaration.class, () ->
                    assemble(args + "(".repeat(depth + 1) + term + ")".repeat(depth + 1) + " = 0", "simp"));
            for (int i = term.indexOf(' '); i < term.length(); i++) {
                String partial = term.substring(0, i);
                assertThrows(ProofDraft.InvalidDeclaration.class, () -> assemble(args + partial, "simp"), partial);
            }
        }
        String oversized = args + INDICES + (" + List.length " + INDICES).repeat(17) + " = 0";
        assertTrue(oversized.length() < 4096);
        assertThrows(ProofDraft.InvalidDeclaration.class, () -> assemble(oversized, "simp"));
    }

    @Test void lookupNeedsACompleteListIndexAndDefault() throws IOException {
        String args = INDEXED + ": ";
        assemble(args + "List.getD (List.reverse p) 0 Option.none = Option.none", "simp");
        for (String term : List.of("List.getD", "List.getD p", "List.getD p i", "List.getD p x Option.none",
                "List.getD q i Option.none", "List.getD (List.reverse q) i Option.none", "List.getD p i p",
                "List.getD (List.reverse p i Option.none", "List.getD p i Option.none p",
                "List.getD (Private.call p) i Option.none", "List.getD p (i + 1) Option.none")) {
            assertThrows(ProofDraft.InvalidDeclaration.class, () -> assemble(args + term + " = Option.none", "simp"), term);
        }
    }

    @Test void inductionRemainsScopedAndKeepsThePreviousDiagnostic() {
        String legacy = "proof 归纳须指定显式 Nat 或 List Bool 参数，按类型分别写出两支并使用新变量名。";
        var failure = assertThrows(ProofDraft.InvalidDeclaration.class, () ->
                assemble("(p : List (Option Nat)) : p = p", "induction p with\n| nil => rfl\n| cons b t ih => rfl"));
        assertTrue(failure.getMessage().contains("List (Option Bool)"));
        for (String message : List.of("第 1 项未通过检查。" + legacy, failure.getMessage())) {
            String gap = "declarations " + message;
            assertEquals(gap, ProofStage.nativeFailureAdvice(gap));
            assertEquals("", ProofStage.nativeFailureAdvice(gap + " extra"));
        }
        for (String proof : List.of("induction p with\n| nil => exact ih\n| cons b t ih => rfl",
                "induction p with\n| nil => rfl\n| cons b t ih => exact p",
                "induction p generalizing i with\n| nil => rfl\n| cons b t ih => rfl")) {
            assertThrows(ProofDraft.InvalidDeclaration.class, () -> assemble(INDEXED + ": p = p", proof));
        }
        assertTrue(ProofDraft.instructions().contains(INDICES.substring(1, INDICES.length() - 1)));
        assertTrue(ProofDraft.instructions().contains("优先试 simp [h]"));
    }

    private static Formalization.Inventory prepare(Path root) throws IOException {
        LeanToolchains.lock(root, System.getProperty("laevateinn.test.nativeVersion", "4.37.1"));
        var draft = ProofDraft.assemble(TARGETS, JSON.valueToTree(PROOFS));
        for (var file : draft.files().entrySet()) Files.write(root.resolve(file.getKey()), file.getValue());
        var claims = new ArrayList<Formalization.Claim>();
        for (var lemma : PROOFS) {
            String header = "theorem " + lemma.target() + " " + lemma.statement();
            claims.add(new Formalization.Claim("C" + (claims.size() + 1), lemma.target(), sha256(header.getBytes(UTF_8)), true));
        }
        byte[] register = JSON.writeValueAsBytes(Map.of("claims", claims));
        byte[] tex = ("At a marked unit, take the basic choice or select one earlier red double by its position. "
                + "There is one choice plus the count of red doubles before the mark.").getBytes(UTF_8);
        Files.write(Files.createDirectories(root.resolve("manuscript")).resolve("main.tex"), tex);
        Files.write(Files.createDirectories(root.resolve("research")).resolve("claims.json"), register);
        return new Formalization.Inventory("fixed", "positions", sha256(register), Map.of("main.tex", sha256(tex)),
                true, List.of(), claims);
    }

    @Test void nativeInputsRetainTheCompleteEnumeration(@TempDir Path root) throws IOException {
        var inventory = prepare(root);
        var inputs = NativeProofInputs.freeze(ProofSource.freeze(new ProofInputs(root), inventory));
        assertEquals(TARGETS, inputs.targets());
        String solution = new String(inputs.solution(), UTF_8);
        assertTrue(solution.contains("theorem Ticket.marked " + PROOFS.getLast().statement() + " := by"));
        assertFalse(solution.contains("sorry"));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void kernelAndComparatorCheckEveryIndexAndTheTotal(@TempDir Path root) throws Exception {
        var inventory = prepare(root);
        String previous = System.setProperty(NativeProofReplay.ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var outcome = LocalProofVerifier.verify(root, inventory);
            assertTrue(outcome.result().passed(), outcome.result()::report);
            assertEquals(10, outcome.result().both().size());
            var replay = JSON.readValue(outcome.replayBytes(), Formalization.Replay.class);
            assertEquals(List.of(Formalization.Tool.LEAN, Formalization.Tool.COMPARATOR),
                    replay.runs().stream().map(Formalization.Run::tool).toList());
            for (var run : replay.runs()) {
                assertEquals(TARGETS, run.targets().stream().map(Formalization.Target::target).toList());
                for (var target : run.targets()) {
                    assertTrue(target.dependenciesAudited(), target.target());
                    var axioms = switch (target.target()) {
                        case "Ticket.number" -> Set.of("propext");
                        case "Ticket.before" -> Set.of("propext", "Classical.choice");
                        default -> Set.of("propext", "Classical.choice", "Quot.sound");
                    };
                    assertEquals(axioms, Set.copyOf(target.axioms()), target.target());
                }
            }
        } finally {
            if (previous == null) System.clearProperty(NativeProofReplay.ROOT);
            else System.setProperty(NativeProofReplay.ROOT, previous);
        }
    }
}
