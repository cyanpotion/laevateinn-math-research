package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Claim;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Inventory;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ProofSourceCoverageTest {
    private static final String FIRST = "theorem Trial.first : True";
    private static final String LAST = "theorem Trial.last (n : Nat) : n = n";

    @TempDir Path root;

    private Inventory reviewed() throws IOException {
        LeanToolchains.lock(root, "4.37.1");
        var rows = JSON.createArrayNode();
        rows.addObject().put("target", "Trial.last").put("statement", "(n : Nat) : n = n").put("proof", "rfl");
        rows.addObject().put("target", "Trial.first").put("statement", ": True").put("proof", "trivial");
        var draft = ProofDraft.assemble(List.of("Trial.first", "Trial.last"), rows);
        for (var file : draft.files().entrySet()) Files.write(root.resolve(file.getKey()), file.getValue());
        byte[] source = "Truth and reflexivity.".getBytes(UTF_8);
        byte[] claims = """
                {"claims":[{"id":"B","target":"Trial.last"},{"id":"A","target":"Trial.first"}]}
                """.getBytes(UTF_8);
        Files.write(Files.createDirectories(root.resolve("manuscript")).resolve("main.tex"), source);
        Files.write(Files.createDirectories(root.resolve("research")).resolve("claims.json"), claims);
        return new Inventory("edition", "session", sha256(claims), Map.of("main.tex", sha256(source)),
                true, List.of(), List.of(new Claim("A", "Trial.first", sha256(FIRST.getBytes(UTF_8)), true),
                        new Claim("B", "Trial.last", sha256(LAST.getBytes(UTF_8)), true)));
    }

    @Test void everySolutionNeedsItsOwnProofBeforeReplay() throws Exception {
        var inventory = reviewed();
        var frozen = ProofSource.freeze(new ProofInputs(root), inventory);
        assertEquals(List.of("Trial.first", "Trial.last"), NativeProofInputs.freeze(frozen).targets());
        String first = FIRST + " := by trivial\n";
        String last = LAST + " := by\n  -- proof follows\n  rfl\n";
        Files.writeString(root.resolve("lean/Solution.lean"), first + last);
        ProofSource.freeze(new ProofInputs(root), inventory);
        for (String missing : List.of(FIRST + " := by\n" + last,
                first + LAST + " := by\n\n  -- unfinished\n", first, first + first)) {
            Files.writeString(root.resolve("lean/Solution.lean"), missing);
            var outcome = LocalProofVerifier.verify(root, inventory, (cmd, bytes) -> fail("unexpected process"));
            assertTrue(outcome.result().inventoryVerified());
            assertFalse(outcome.result().passed());
            assertTrue(outcome.result().both().isEmpty());
        }
    }

    @Test void anEmptyTheoremNameIsReportedAsADeclarationGap() throws Exception {
        var inventory = reviewed();
        Files.writeString(root.resolve("lean/Solution.lean"), FIRST + " := by trivial\npublic theorem    := by rfl\n");
        var outcome = LocalProofVerifier.verify(root, inventory, (cmd, bytes) -> fail("unexpected process"));
        assertTrue(outcome.result().inventoryVerified());
        assertFalse(outcome.result().passed());
        assertTrue(outcome.result().report().contains("声明头"));
    }

    @Test void targetNamesCannotReuseKernelExports() {
        for (String name : List.of("Nat.add", "String", "Quot.sound", "Classical.choice", "propext")) {
            var rows = JSON.createArrayNode();
            rows.addObject().put("target", name).put("statement", ": True").put("proof", "trivial");
            assertThrows(IOException.class, () -> ProofDraft.assemble(List.of(name), rows), name);
        }
    }
}
