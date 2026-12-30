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

class ProofDraftWideNativeTest {
    private static final String CONSTANT = "18446744073709551617";
    private static final Declaration REGROUP = new Declaration("Wide.regroup",
            "(a b c d : Nat) : a + b + (c + d) = a + c + (b + d)", "rw [Nat.add_add_add_comm]");
    private static final List<String> TARGETS = List.of("Wide.regroup", "Wide.weighted");

    // Each side adds 34 nested polynomial coefficients and 34 * 8 tokens, before the leading term.
    private static String polynomial(String leading) {
        String value = leading;
        for (int i = 34; i > 0; i--) value = "(" + i + " * x + x * " + value + ")";
        return value;
    }

    private static Declaration weighted(String rightConstant) {
        String left = polynomial("(leftBlockCount + upperBlockCount + (rightBlockCount + " + CONSTANT + "))");
        String right = polynomial("(leftBlockCount + rightBlockCount + (upperBlockCount + " + rightConstant + "))");
        return new Declaration("Wide.weighted", "(x leftBlockCount upperBlockCount rightBlockCount : Nat) : "
                + left + " = " + right, "rw [Wide.regroup leftBlockCount upperBlockCount rightBlockCount "
                + CONSTANT + "]");
    }

    private static Formalization.Inventory prepare(Path root, Declaration weighted) throws IOException {
        LeanToolchains.lock(root, System.getProperty("laevateinn.test.nativeVersion", "4.37.1"));
        // The original three-field JSON may arrive in any order. References follow the inventory.
        var draft = ProofDraft.assemble(TARGETS, JSON.valueToTree(List.of(weighted, REGROUP)));
        assertEquals(List.of(REGROUP, weighted), draft.declarations());
        for (var file : draft.files().entrySet()) Files.write(root.resolve(file.getKey()), file.getValue());
        var claims = new ArrayList<Formalization.Claim>();
        for (var lemma : draft.declarations()) {
            String header = "theorem " + lemma.target() + " " + lemma.statement();
            claims.add(new Formalization.Claim("C" + (claims.size() + 1), lemma.target(),
                    sha256(header.getBytes(UTF_8)), true));
        }
        byte[] register = JSON.writeValueAsBytes(Map.of("claims", claims));
        byte[] tex = "Regrouping the leading coefficient preserves the polynomial over the naturals.".getBytes(UTF_8);
        Files.write(Files.createDirectories(root.resolve("manuscript")).resolve("main.tex"), tex);
        Files.write(Files.createDirectories(root.resolve("research")).resolve("claims.json"), register);
        return new Formalization.Inventory("fixed", "wide", sha256(register), Map.of("main.tex", sha256(tex)),
                true, List.of(), claims);
    }

    @Test void recoveredInputsRetainEveryCoefficientAndRewriteArgument(@TempDir Path root) throws IOException {
        var weighted = weighted(CONSTANT);
        var inventory = prepare(root, weighted);
        var inputs = NativeProofInputs.freeze(ProofSource.freeze(new ProofInputs(root), inventory));
        assertEquals(TARGETS, inputs.targets());
        String head = "theorem Wide.weighted " + weighted.statement() + " := by";
        assertTrue(new String(inputs.challenge(), UTF_8).endsWith(head + " sorry\n"));
        assertTrue(new String(inputs.solution(), UTF_8).endsWith(head + "\n  " + weighted.proof() + "\n"));
    }

    @Test void wideDeclarationsStillRejectMalformedTermsAndForwardReferences() {
        var valid = weighted(CONSTANT);
        for (var invalid : List.of(weighted(CONSTANT + "@"), weighted(CONSTANT + ")"),
                new Declaration(valid.target(), valid.statement(), valid.proof().replace(CONSTANT, "unknownCount")),
                new Declaration(valid.target(), valid.statement(), "sorry"))) {
            assertThrows(ProofDraft.InvalidDeclaration.class,
                    () -> ProofDraft.assemble(TARGETS, JSON.valueToTree(List.of(REGROUP, invalid))));
        }
        assertThrows(ProofDraft.InvalidDeclaration.class,
                () -> ProofDraft.assemble(TARGETS.reversed(), JSON.valueToTree(List.of(REGROUP, valid))));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void kernelAndComparatorCheckWidePolynomialAndLeanRejectsChangedCoefficient(@TempDir Path root) throws Exception {
        String previous = System.setProperty(NativeProofReplay.ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var outcome = LocalProofVerifier.verify(root, prepare(root, weighted(CONSTANT)));
            assertTrue(outcome.result().passed(), outcome.result()::report);
            assertEquals(Set.of("C1", "C2"), outcome.result().both());
            var replay = JSON.readValue(outcome.replayBytes(), Formalization.Replay.class);
            assertEquals(List.of(Formalization.Tool.LEAN, Formalization.Tool.COMPARATOR),
                    replay.runs().stream().map(Formalization.Run::tool).toList());
            for (var run : replay.runs()) {
                assertEquals(TARGETS, run.targets().stream().map(Formalization.Target::target).toList());
                for (var target : run.targets()) {
                    assertTrue(target.accepted() && target.statementMatches() && target.dependenciesAudited(), target.target());
                    assertFalse(target.hasPlaceholders());
                    assertEquals(List.of(), target.axioms());
                }
            }

            // At x = 1 the two sides now differ by one. Give the false statement its own matching inventory.
            Path changed = Files.createDirectory(root.resolve("changed"));
            var invalid = prepare(changed, weighted("18446744073709551618"));
            var rejected = LocalProofVerifier.verify(changed, invalid);
            assertFalse(rejected.environmentUnavailable(), rejected.result()::report);
            assertTrue(rejected.result().inventoryVerified(), rejected.result()::report);
            assertFalse(rejected.result().passed());
            assertTrue(rejected.result().both().isEmpty());
            var audit = JSON.readValue(JSON.readTree(rejected.replayBytes()).path("nativeAudit").traverse(JSON),
                    NativeProofReplay.Audit.class);
            assertTrue(audit.commands().stream().anyMatch(step -> step.name().equals("solution")
                    && !step.timedOut() && Integer.valueOf(1).equals(step.exitCode())), rejected.result()::report);
        } finally {
            if (previous == null) System.clearProperty(NativeProofReplay.ROOT);
            else System.setProperty(NativeProofReplay.ROOT, previous);
        }
    }
}
