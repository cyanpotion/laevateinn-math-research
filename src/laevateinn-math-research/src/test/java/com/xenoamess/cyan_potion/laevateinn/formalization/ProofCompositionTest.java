package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft.Declaration;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft.InvalidDeclaration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static org.junit.jupiter.api.Assertions.*;

class ProofCompositionTest {
    private static final String PREFIX = "(w : List Bool) (a : List Nat) : ";

    private static String encode(String term) { return "List.map Nat.succ (List.map Bool.toNat " + term + ")"; }
    private static String decode(String term) { return "List.map (Nat.beq 2) " + term; }
    private static String parts(String term) { return term + " ⊆ List.cons 1 (List.cons 2 List.nil)"; }

    private static ProofDraft draft(String statement, String proof) throws IOException {
        var row = new Declaration("Steps.translate", statement, proof);
        return ProofDraft.assemble(List.of(row.target()), JSON.valueToTree(List.of(row)));
    }

    private static void invalid(String expression) {
        assertThrows(InvalidDeclaration.class, () -> draft(PREFIX + expression, "rfl"), expression);
    }

    @Test void theTemplatesAreIndependentOfNamesAndClaims() throws IOException {
        for (String term : List.of(encode("w"), decode("a"), parts("a"))) {
            assertTrue(ProofDraft.instructions().contains(term));
        }
        var forward = "(" + encode("hxy98") + ")";
        var back = "(" + decode("a7") + ")";
        var statement = "(hxy98 : List Bool) (a7 : List Nat) (h : " + parts("a7") + ") : "
                + parts(forward) + " ∧ " + decode(forward) + " = hxy98 ∧ " + encode(back) + " = a7";
        assertEquals(statement, draft(statement, "constructor").declarations().getFirst().statement());
        var term = "(" + decode("a") + ")";
        draft(PREFIX + term + " = " + term, "exact Eq.refl " + term);
        draft("(w : List Bool) : List.length (" + encode("w") + ") = List.length w", "simp");
    }

    @Test void neitherTheFunctionsNorSubsetAreGeneralPurposeSyntax() {
        for (String bad : List.of(
                "Bool.toNat true", "Nat.beq 2 1", "List.map Bool.toNat w", "List.map Nat.succ a",
                "List.map (Nat.beq 1) a", "List.map (Nat.beq w) a", "List.map Nat.beq 2 a",
                "List.map (fun n : Nat => Nat.beq 2 n) a", "List.map (fun b : Bool => Nat.succ (Bool.toNat b)) w",
                encode("w").replace("Bool.toNat", "Private.call"), encode("w").replace("Nat.succ", "Nat.pred"),
                encode("x"), decode("x"), encode("List.nil"), decode("List.nil"), encode("(List.reverse w)"),
                decode("(List.append a a)"), encode("(" + encode("w") + ")"), decode("(" + decode("a") + ")"),
                encode("(" + decode("(" + encode("w") + ")") + ")"), decode("(" + encode("(" + decode("a") + ")") + ")"),
                encode("w") + " a", decode("a") + " w", "List.reverse " + encode("w"),
                "a ⊆ a", "List.Subset a a", parts("z"), parts("List.reverse a"), parts("(List.reverse a)"),
                parts("(" + decode("a") + ")"), parts("a").replace("2", "3"), parts("a").replace("1", "0"),
                parts("a").replace("List.nil", "a"), parts("a") + " a", parts("a") + " ⊆ a",
                parts("a").replace("List.cons 2", "List.cons 2 (List.cons 3").replace("List.nil)", "List.nil))"))) {
            invalid(bad);
        }
        assertThrows(InvalidDeclaration.class, () -> draft(PREFIX + "a = a", "exact Eq.refl (" + encode("x") + ")"));
        assertThrows(InvalidDeclaration.class, () -> draft(PREFIX + "a = a", "simp [Bool.toNat]"));
    }

    @Test void eachSkippedParenthesisAndTokenStillCounts() throws IOException {
        var forward = "(" + encode("w") + ")";
        var back = "(" + decode("a") + ")";
        for (var term : List.of(encode("w"), decode("a"), parts("a"), decode(forward), encode(back), parts(forward))) {
            int depth = term.equals(encode(back)) ? 3 : term.contains(forward) ? 2 : 1;
            int remaining = 32 - depth;
            draft(PREFIX + "(".repeat(remaining) + term + ")".repeat(remaining), "rfl");
            invalid("(".repeat(remaining + 1) + term + ")".repeat(remaining + 1));
            int start = term.contains("⊆") ? term.indexOf("⊆") + 1 : "List.map".length();
            for (int i = start; i < term.length(); i++) invalid(term.substring(0, i));
        }
        // 13 binder tokens, 10 for the mapped length, 486 for additions and 3 for the equality.
        var expanded = "List.length " + forward + " + 0".repeat(243);
        draft(PREFIX + expanded + " = List.length w", "simp");
        invalid(expanded + " = 0 + 1");
    }
}
