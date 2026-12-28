package com.xenoamess.cyan_potion.laevateinn.formalization;

import java.util.Arrays;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Immutable definitions shared by the generated Challenge and Solution. Change names for a new version. */
public final class ProofPrelude {
    private ProofPrelude() {}

    // The two recursions are independent. Neither assumes a relationship between the enumerated
    // words and the numeric sequence. No imports, tactics, axioms or conclusions belong here.
    static final String TEXT = """
            def MathCoreV1.words (n : Nat) : Prod (List (List Bool)) (List (List Bool)) :=
              (Nat.rec (Prod.mk List.nil (List.cons List.nil List.nil)) (fun _ p => Prod.mk (Prod.snd p) (HAppend.hAppend (List.map (List.cons true) (Prod.fst p)) (List.map (List.cons false) (Prod.snd p)))) n : Prod (List (List Bool)) (List (List Bool)))

            def MathCoreV1.fib (n : Nat) : Prod Nat Nat :=
              (Nat.rec (Prod.mk 0 1) (fun _ p => Prod.mk (Prod.snd p) (Prod.fst p + Prod.snd p)) n : Prod Nat Nat)

            """;
    private static final byte[] PREFIX = TEXT.getBytes(UTF_8);

    /** Strip only the exact built-in version. The caller still checks the original file digest. */
    public static byte[] body(byte[] input) {
        if (input.length >= PREFIX.length && Arrays.equals(input, 0, PREFIX.length, PREFIX, 0, PREFIX.length))
            return Arrays.copyOfRange(input, PREFIX.length, input.length);
        return input;
    }
}
