package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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

class ProofDraftTest {
    private static final String A = "Example.identity";
    private static final String B = "Example.implies";
    private static final String STATEMENT = "(n : Nat) : n = n";

    private static ObjectNode row(String name, String statement, String proof) {
        return JSON.createObjectNode().put("target", name).put("statement", statement).put("proof", proof);
    }

    private static ArrayNode one(String statement, String proof) {
        return JSON.createArrayNode().add(row(A, statement, proof));
    }

    private static Formalization.Claim claim(String id, String target, String header) {
        return new Formalization.Claim(id, target, sha256(header.getBytes(UTF_8)), true);
    }

    @Test void deterministicBytesMatchIndependentHeadersAndThePassiveFreezer(@TempDir Path root) throws IOException {
        var expected = List.of(A, B);
        var rows = JSON.createArrayNode().add(row(B, ": True → True", "intro h\r\n  exact h "))
                .add(row(A, "  (n : Nat)  : n = n ", " rfl "));
        var draft = ProofDraft.assemble(expected, rows);
        assertEquals(List.of(new ProofDraft.Declaration(A, STATEMENT, "rfl"),
                new ProofDraft.Declaration(B, ": True → True", "intro h\nexact h")), draft.declarations());
        Map<String, byte[]> files = draft.files();
        assertEquals(Set.of("lean/Challenge.lean", "lean/Solution.lean", "lean/comparator.json",
                "lean/lake-manifest.json"), files.keySet());
        assertEquals("""
                theorem Example.identity (n : Nat) : n = n := by sorry
                theorem Example.implies : True → True := by sorry
                """, new String(files.get("lean/Challenge.lean"), UTF_8));
        assertEquals("""
                theorem Example.identity (n : Nat) : n = n := by
                  rfl
                theorem Example.implies : True → True := by
                  intro h
                  exact h
                """, new String(files.get("lean/Solution.lean"), UTF_8));
        var canonical = ProofDraft.assemble(expected, one(STATEMENT, "rfl")
                .add(row(B, ": True → True", "intro h\nexact h")));
        LeanToolchains.lock(root, "4.29.0");
        for (var file : files.entrySet()) {
            assertArrayEquals(canonical.files().get(file.getKey()), file.getValue());
            Files.write(root.resolve(file.getKey()), file.getValue());
        }
        var inventory = new Formalization.Inventory("r1", "reviewed", "", Map.of(), true, List.of(), List.of(
                claim("A", A, "theorem Example.identity (n : Nat) : n = n"),
                claim("B", B, "theorem Example.implies : True → True")));
        var frozen = ProofSource.freeze(new ProofInputs(root), inventory);
        assertEquals(JSON.valueToTree(expected), frozen.config().get("theorem_names"));
        assertEquals(0, frozen.config().get("definition_names").size());
        assertEquals(sha256(files.get("lean/Solution.lean")), frozen.inputs().solutionSha256());
        assertEquals(sha256(files.get("lean/Challenge.lean")), frozen.inputs().challengeSha256());
        // A mismatched proposal cannot be replayed against a previously reviewed statement digest.
        Files.write(root.resolve("lean/Challenge.lean"), ProofDraft.assemble(expected, one(": True", "trivial")
                .add(row(B, ": True → True", "intro h\nexact h"))).files().get("lean/Challenge.lean"));
        assertThrows(IOException.class, () -> ProofSource.freeze(new ProofInputs(root), inventory));
    }

    @Test void earlierLemmasFollowInventoryOrderEvenWithShuffledRows() throws IOException {
        String lemma = "Paths.Count.pointed";
        for (String proof : List.of("exact Paths.Count.pointed n", "apply Paths.Count.pointed",
                "exact Eq.symm (Paths.Count.pointed n)", "rw [Paths.Count.pointed n]",
                "simp only [Paths.Count.pointed]", "rw [← Paths.Count.pointed]")) {
            var rows = JSON.createArrayNode().add(row(B, STATEMENT, proof)).add(row(lemma, STATEMENT, "rfl"));
            var draft = ProofDraft.assemble(List.of(lemma, B), rows);
            assertEquals(lemma, draft.declarations().getFirst().target());
            assertEquals(proof, draft.declarations().getLast().proof());
            assertThrows(ProofDraft.InvalidDeclaration.class, () -> ProofDraft.assemble(List.of(B, lemma), rows));
        }
    }

    @Test void proofReferencesCannotIntroduceAssumptionsCyclesOrUnknownNames() {
        for (String proof : List.of("exact Example.implies n", "rw [Example.unknown n]", "apply Example.identity.more",
                "exact Example.identity n\n  sorry", "simp [Example.identity, Missing.target]")) {
            var rows = one(STATEMENT, "rfl").add(row(B, STATEMENT, proof));
            assertThrows(ProofDraft.InvalidDeclaration.class, () -> ProofDraft.assemble(List.of(A, B), rows), proof);
        }
        var cycle = one(STATEMENT, "exact Example.implies n").add(row(B, STATEMENT, "exact Example.identity n"));
        assertThrows(ProofDraft.InvalidDeclaration.class, () -> ProofDraft.assemble(List.of(A, B), cycle));
        var assumption = one(STATEMENT, "rfl").add(row(B, "(h : Example.identity) : True", "trivial"));
        assertThrows(ProofDraft.InvalidDeclaration.class, () -> ProofDraft.assemble(List.of(A, B), assumption));
        for (String name : List.of("SingleName", "x.symm", "other.target")) {
            var rows = JSON.createArrayNode().add(row(name, STATEMENT, "rfl")).add(row(B, STATEMENT, "exact " + name + " n"));
            assertThrows(ProofDraft.InvalidDeclaration.class, () -> ProofDraft.assemble(List.of(name, B), rows));
        }
    }

    @Test void parsedDeclarationsAndFileContentsAreDetachedFromInputsAndCallers() throws IOException {
        var input = one(STATEMENT, "rfl");
        var draft = ProofDraft.assemble(List.of(A), input);
        input.removeAll();
        var files = draft.files();
        files.get("lean/Challenge.lean")[0] = 0;
        assertEquals('t', draft.files().get("lean/Challenge.lean")[0]);
        assertEquals(STATEMENT, draft.declarations().getFirst().statement());
        assertThrows(UnsupportedOperationException.class, () -> draft.declarations().clear());
        assertThrows(UnsupportedOperationException.class, files::clear);
        assertFalse(draft.declarations().toString().contains(STATEMENT));
        assertTrue(ProofDraft.instructions().contains(A));
    }

    @Test void supportsCoreTermsWithoutAllowingFreeFormTacticScripts() throws IOException {
        String equality = "(a b : Nat) (h : a = b) : b = a";
        String addition = "(a b : Nat) : a + b = b + a";
        for (var row : List.of(row(A, equality, "exact h.symm"), row(A, equality, "exact Eq.symm h"),
                row(A, equality, "rw [← h]"), row(A, equality, "apply Eq.symm\nassumption"),
                row(A, addition, "rw [Nat.add_comm]"), row(A, addition, "exact Nat.add_comm a b"),
                row(A, "(n : Nat) : 0 + n = n", "simp [Nat.zero_add]"),
                row(A, ": (1 : Nat) ≤ 2", "decide"), row(A, ": True", "trivial"),
                row(A, "(p : Prop) (h : (p ∧ p)) : p", "exact And.left h"),
                row(A, "(n : Nat) : Nat.succ n = n + 1", "rfl"))) {
            var candidate = ProofDraft.assemble(List.of(A), JSON.createArrayNode().add(row));
            assertEquals(row.get("proof").textValue(), candidate.declarations().getFirst().proof());
        }
    }

    @Test void exactShapeAndTargetBijectionAreMandatory() {
        var expected = List.of(A);
        assertThrows(IOException.class, () -> ProofDraft.assemble(null, one(STATEMENT, "rfl")));
        assertThrows(IOException.class, () -> ProofDraft.assemble(expected, null));
        assertThrows(IOException.class, () -> ProofDraft.assemble(List.of(), JSON.createArrayNode()));
        assertThrows(IOException.class, () -> ProofDraft.assemble(expected, row(A, STATEMENT, "rfl")));
        var duplicate = one(STATEMENT, "rfl").add(row(A, STATEMENT, "rfl"));
        assertThrows(IOException.class, () -> ProofDraft.assemble(List.of(A, B), duplicate));
        assertThrows(IOException.class, () -> ProofDraft.assemble(List.of(A, A), duplicate));
        assertThrows(IOException.class, () -> ProofDraft.assemble(expected, duplicate));
        for (var invalid : List.of(JSON.nullNode(), row(B, STATEMENT, "rfl"), row(A, STATEMENT, "rfl").put("path", "x"),
                row(A, STATEMENT, "rfl").put("proof", 1), row(A, STATEMENT, "rfl").putNull("statement"),
                row(A, STATEMENT, "rfl").put("target", true), row(A, STATEMENT, "rfl").without("proof"))) {
            assertThrows(IOException.class, () -> ProofDraft.assemble(expected, JSON.createArrayNode().add(invalid)));
        }
        for (String invalid : List.of("", ".", "A.", "A..B", "A.B\n", "../Example", "_root_.A", "a'unsafe",
                "A.sorry", "B.axiom", "import", "Lean.foo", "IO.println", "X.".repeat(20_000) + "sorryAx")) {
            assertThrows(IOException.class, () -> ProofDraft.assemble(List.of(invalid),
                    JSON.createArrayNode().add(row(invalid, STATEMENT, "rfl"))));
        }
    }

    @Test void preservesLongTargetsExactly() throws IOException {
        for (String target : List.of("x".repeat(241), "Long.".repeat(20_000) + "last")) {
            var draft = ProofDraft.assemble(List.of(target),
                    JSON.createArrayNode().add(row(target, STATEMENT, "rfl")));
            assertEquals(target, draft.declarations().getFirst().target());
        }
    }

    @Test void rejectsUnknownSyntaxControlCharactersAndInjectedCommandsInEveryPosition() {
        for (String payload : List.of("#eval IO.println", "#check Nat", "#print axioms", "import Mathlib",
                "open Classical", "axiom fake : False", "unsafe def f", "@[extern]", "[implemented_by x]",
                "by sorry", "sorry", "admit", "native_decide", "run_tac", "run_cmd", "macro", "syntax",
                "def f", "elab", "set_option", "initialize", "exact sorryAx", "exact Classical.choice h",
                "exact (by decide)", "apply IO.Process.run", "exact?", "simp?", "intro _", "exact _",
                "exact unknown", "rw [sorry]", "simp [x,]", "simp [← x]", "rfl <;> trivial", "rfl; done",
                "rfl -- hidden", "rfl /- hidden -/", "rfl\rother", "rfl\u2028", "rfl\u200d", "\trfl", "rfl\0",
                "sh -c echo", "$(echo)", "\u0060cmd\u0060", "untrusted_private_marker", "...", "")) {
            var failure = assertThrows(IOException.class, () ->
                    ProofDraft.assemble(List.of(A), one("(x : Nat) : x = x", payload)), payload);
            assertFalse(failure.getMessage().contains("untrusted_private_marker"));
            assertThrows(IOException.class, () ->
                    ProofDraft.assemble(List.of(A), one(STATEMENT, "rfl\n" + payload)), payload);
            assertThrows(IOException.class, () ->
                    ProofDraft.assemble(List.of(A), one(": " + payload, "rfl")), payload);
        }
        for (String bad : List.of("(n : Nat)", "( : Nat) : True", "(a a : Nat) : True", "(n : x) : True",
                "(n : Nat) (n : Int) : True", "(: True", ": False)", ": True ∧", ": ()", ": Nat--",
                ": True := by sorry", ": True\nimport Foo", ": True\n", ": True\u202e", ": Nat := by",
                ": (-/2)", ": 1 = = 1", "(n : Nat) : n := 1", ": (1 /- 2 -/ : Nat) = 1")) {
            assertThrows(IOException.class, () -> ProofDraft.assemble(List.of(A), one(bad, "rfl")), bad);
        }
    }

    @Test void retainsGrammarChecksWithoutPerDraftLineAndTargetLimits() {
        String numeral = "1".repeat(200);
        assertAccepted(1, "T", ": " + numeral + " = " + numeral, "rfl");
        assertAccepted(1, "T", ": " + "(".repeat(20_000) + "True" + ")".repeat(20_000), "trivial");
        assertAccepted(1, "T", ": " + "True ∧ ".repeat(2048) + "True", "simp");
        assertAccepted(1, "T", "(longIndex1234 : Nat) : longIndex1234 = longIndex1234",
                "exact Eq.refl " + "(".repeat(300) + "longIndex1234" + ")".repeat(300));
        for (String name : List.of("sorry", "admit", "by", "unsafe", "theorem", "run_tac", "true")) {
            assertThrows(IOException.class, () -> ProofDraft.assemble(List.of(A),
                    one("(" + name + " : True) : True", "exact " + name)));
        }
        assertAccepted(1, "T", ": " + " ".repeat(4096) + "True", "trivial");
        assertAccepted(1, "T", STATEMENT, "symm\n".repeat(20_000) + "rfl");
        assertAccepted(20_001, "T", STATEMENT, "rfl");
        assertAccepted(400, "T", STATEMENT, "simp [" + "Nat.add_comm,".repeat(225) + "Nat.mul_comm]");
    }

    private static void assertAccepted(int count, String prefix, String statement, String proof) {
        var targets = new ArrayList<String>();
        var rows = JSON.createArrayNode();
        for (int i = 0; i < count; i++) {
            targets.add(prefix + i);
            rows.add(row(prefix + i, statement, proof));
        }
        assertEquals(count, assertDoesNotThrow(() -> ProofDraft.assemble(targets, rows)).declarations().size());
    }
}
