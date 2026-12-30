package com.xenoamess.cyan_potion.laevateinn.formalization;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static org.junit.jupiter.api.Assertions.*;

class ProofWordGrammarTest {
    private static final String FIB = "Prod.snd (MathCoreV1.fib n)";
    private static final String DISTANCE = "(List.count true w + List.length w)";
    private static final String COUNT = "(n : Nat) : (∀ w : List Bool, List.count w (Prod.snd (MathCoreV1.words n))"
            + " = Bool.toNat (Nat.beq " + DISTANCE + " n))";
    private static final String UNFOLD = "simp only [MathCoreV1.words, MathCoreV1.fib] at ih ⊢";
    private static final String STEP = "induction n with\n| zero =>\nrfl\n| succ k ih =>\n" + UNFOLD + "\nrfl";

    private static void parse(String target, String statement, String proof) throws IOException {
        var declarations = JSON.createArrayNode();
        declarations.addObject().put("target", target).put("statement", statement).put("proof", proof);
        ProofDraft.assemble(List.of(target), declarations);
    }

    private static void reject(String statement) {
        assertThrows(ProofDraft.InvalidDeclaration.class, () -> parse("Words.test", statement, "rfl"), statement);
    }

    @Test void promptKeepsUnfoldTacticAndCompositionTermsInTheirOwnSlots() {
        String instructions = ProofDraft.instructions();
        assertTrue(instructions.contains("归纳后继支可单写 " + UNFOLD + " 以展开定义"));
        assertTrue(instructions.contains("有序组成可用 List.map Nat.succ (List.map Bool.toNat w)"));
        assertTrue(instructions.contains("和 List.map (Nat.beq 2) a（判断部件是否为 2）"));
        assertTrue(instructions.contains("a ⊆ List.cons 1 (List.cons 2 List.nil) 要求每项都是 1 或 2"));
    }

    @Test void projectionsRequireBuiltinNameAndExplicitNaturalInConclusion() throws IOException {
        String statement = "(n : Nat) : " + FIB + " = " + FIB;
        parse("Words.test", statement, "rfl");
        for (String invalid : List.of("Prod.third (MathCoreV1.fib n)", "MathCoreV1.fib n", "Prod.snd n",
                "Prod.fst (User.words n)", FIB + " n", FIB.replace(" n)", " 1)"), FIB.replace(" n)", " k)"),
                FIB.replace(" n)", " (Nat.succ n))"), FIB.replace(" n)", " (" + FIB + "))")))
            reject(statement.replace(FIB, invalid));
        reject(statement.replace("Nat", "Bool"));
        reject("(n : Nat) (h : " + FIB + " = 1) : n = n");
        parse("Words.test", "(n : Nat) : " + "(".repeat(60) + FIB + ")".repeat(60) + " = " + FIB, "rfl");
        assertThrows(IOException.class, () -> parse("MathCoreV1.words", statement, "rfl"));
    }

    @Test void oneWordHasNoScopeInLaterExpressionsOrProofTerms() throws IOException {
        parse("Words.test", COUNT, "apply List.rec");
        parse("Words.test", COUNT.replace(DISTANCE, "(Nat.succ " + DISTANCE + ")"), "apply List.rec");
        reject(COUNT + " ∧ w = w");
        reject(COUNT + " ∧ (∀ v : List Bool, v = v)");
        reject(COUNT.replace("∀ w", "∀ n"));
        reject(COUNT.replace("List Bool,", "List Nat,"));
        reject(COUNT.replace("∀ w", "∀ w x"));
        reject(COUNT.replace("List Bool,", "List Bool, (∀ v : List Bool, v = v) ∧"));
        reject(COUNT.replace("List.length w", "List.length n"));
        reject(COUNT.replace("true", "false"));
        reject(COUNT.replace(DISTANCE + " n", DISTANCE + " w"));
        assertThrows(IOException.class, () -> parse("Words.test", COUNT, "exact w"));
        assertThrows(IOException.class, () -> parse("Words.test", COUNT, "exact " + FIB));
    }

    @Test void specialUnfoldRequiresBuiltinAndMatchingSuccessorHypothesis() throws IOException {
        parse("Words.test", COUNT, STEP);
        assertThrows(IOException.class, () -> parse("Words.test", "(n : Nat) : n = n", STEP));
        assertThrows(IOException.class, () -> parse("Words.test", COUNT, UNFOLD));
        assertThrows(IOException.class, () -> parse("Words.test", COUNT, STEP.replace("k ih", "k ih2")));
        assertThrows(IOException.class, () -> parse("Words.test", COUNT, STEP.replace("zero =>\nrfl", "zero =>\n" + UNFOLD)));
        assertThrows(IOException.class, () -> parse("Words.test", COUNT, STEP.replace("at ih ⊢", "at *")));
    }
}
