package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft.Declaration;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft.InvalidDeclaration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.util.List;
import java.util.stream.Stream;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class ProofCompositionShapeTest {
    private static final String PARAMETERS = "(w : List Bool) (a : List Nat) : ";
    private static final String PARTS = " ⊆ List.cons 1 (List.cons 2 List.nil)";
    private static final String ENCODE = "List.map Nat.succ (List.map Bool.toNat w)";
    private static final String DECODE = "List.map (Nat.beq 2) a";
    private static final String BACK = "List.map (Nat.beq 2) (" + ENCODE + ")";
    private static final String CLAIM = "(a" + PARTS + " → (List.map Nat.succ (List.map Bool.toNat ("
            + DECODE + "))) = a) ∧ (" + ENCODE + ")" + PARTS + " ∧ (" + BACK + ") = w ∧ List.sum ("
            + ENCODE + ") = List.count false w + 2 * List.count true w";

    // Only the parser is exercised here. NativeCompositionTest checks the complete proof separately.
    private static Declaration parse(String expression) throws IOException {
        var row = new Declaration("Shapes.translate", PARAMETERS + expression, "constructor");
        return ProofDraft.assemble(List.of(row.target()), JSON.valueToTree(List.of(row))).declarations().getFirst();
    }

    private static Stream<Arguments> shapes() {
        String range = "(" + ENCODE + ")" + PARTS;
        return Stream.of(
                arguments("canonical", CLAIM),
                arguments("bare image", CLAIM.replace(range, ENCODE + PARTS)),
                arguments("twice grouped image", CLAIM.replace(range, "((" + ENCODE + "))" + PARTS)),
                arguments("grouped variable", CLAIM.replace("a" + PARTS, "(a)" + PARTS)),
                arguments("grouped inverse argument", CLAIM.replace("(" + DECODE + ")", "((" + DECODE + "))")),
                arguments("bare round trip", CLAIM.replace("(" + BACK + ")", BACK)),
                arguments("grouped range assertion", CLAIM.replace(range, "(" + range + ")")),
                arguments("grouped successor", CLAIM.replace("List.map Nat.succ", "List.map (Nat.succ)")),
                arguments("grouped forward argument", CLAIM.replace(BACK, "List.map (Nat.beq 2) ((" + ENCODE + "))")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("shapes")
    void equivalentGroupingPreservesTheSubmittedStatement(String name, String expression) throws IOException {
        if (!name.equals("canonical")) assertNotEquals(CLAIM, expression);
        assertEquals(PARAMETERS + expression, parse(expression).statement());
    }

    @Test void redundantGroupingKeepsTheScopeAndOriginalText() throws IOException {
        String term = "(".repeat(4096) + ENCODE + ")".repeat(4096);
        parse("(" + term + ")" + PARTS);
        String claim = "((" + term + "))" + PARTS;
        assertEquals(PARAMETERS + claim, parse(claim).statement());
        assertThrows(InvalidDeclaration.class, () -> parse(claim.replace(" w)", " z)")));
    }

    @Test void groupingCannotIntroduceNewNamesFunctionsOrDomains() {
        for (String expression : List.of(
                "(z)" + PARTS,
                "(" + ENCODE.replace("w)", "w") + PARTS,
                "((" + ENCODE + ")" + PARTS,
                "((" + ENCODE.replace(" w)", " z)") + "))" + PARTS,
                "List.map (Nat.beq 2) ((z)) = w",
                ENCODE.replace("Nat.succ", "(Nat.pred)") + PARTS,
                ENCODE.replace("Bool.toNat", "((Private.call))") + PARTS,
                "List.map (fun x : Nat => Nat.beq 2 x) (a) = w",
                "List.map (Nat.beq 2) ((List.reverse a)) = w",
                "((" + DECODE + "))" + PARTS,
                "((a))" + PARTS.replace("2", "3"),
                "(a) ⊆ [1, 2]",
                "(a)" + PARTS + " a",
                ENCODE + PARTS + PARTS,
                "List.map Nat.succ (List.map Bool.toNat ((" + BACK + "))) = a")) {
            assertThrows(InvalidDeclaration.class, () -> parse(expression), expression);
        }
    }
}
