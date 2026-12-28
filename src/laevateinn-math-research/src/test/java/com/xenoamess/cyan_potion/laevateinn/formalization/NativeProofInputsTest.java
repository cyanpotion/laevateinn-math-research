package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class NativeProofInputsTest {
    private static final String FIRST = "Example.swap";
    private static final String SECOND = "Example.keep";
    private static final String STATEMENT = "(a b : Nat) (h : a = b) : b = a";
    private static final String IMPLICATION = ": True → True";
    private static final String COMMANDS = "\n#print axioms Example.swap\n#print axioms Example.keep\n";
    private static final List<String> TARGETS = List.of(FIRST, SECOND);
    @TempDir Path root;
    private Formalization.Inventory inventory;
    private ProofSource source;
    private String[] parts;

    @BeforeEach void canonicalDraft() throws IOException {
        var rows = JSON.createArrayNode();
        rows.addObject().put("target", SECOND).put("statement", IMPLICATION).put("proof", "intro h\nexact h");
        rows.addObject().put("target", FIRST).put("statement", STATEMENT).put("proof", "rw [← h]");
        var draft = ProofDraft.assemble(TARGETS, rows);
        LeanToolchains.lock(root, "4.29.0");
        for (var file : draft.files().entrySet()) Files.write(root.resolve(file.getKey()), file.getValue());
        inventory = new Formalization.Inventory("r1", "session", "", Map.of(), true, List.of(),
                List.of(claim(FIRST, STATEMENT), claim(SECOND, IMPLICATION)));
        source = ProofSource.freeze(new ProofInputs(root), inventory);
        parts = new String(source.payload(), US_ASCII).lines()
                .map(line -> new String(Base64.getDecoder().decode(line), UTF_8)).toArray(String[]::new);
    }

    private static Formalization.Claim claim(String name, String statement) {
        return new Formalization.Claim(name, name, sha256(("theorem " + name + " " + statement).getBytes(UTF_8)), true);
    }

    // Recompute all digests so the grammar and byte comparisons must detect the alteration themselves.
    private ProofSource edited(String[] files) throws IOException {
        var bytes = new ByteArrayOutputStream();
        for (String text : files) {
            bytes.writeBytes(Base64.getEncoder().encode(text.getBytes(UTF_8)));
            bytes.write('\n');
        }
        var inputs = new Formalization.Inputs(source.inputs().toolchain(), sha256(files[1].getBytes(UTF_8)),
                "Challenge", sha256(files[2].getBytes(UTF_8)), "Solution", sha256(files[3].getBytes(UTF_8)),
                sha256(files[4].getBytes(UTF_8)));
        return new ProofSource(inputs, JSON.readTree(files[4]), bytes.toByteArray());
    }

    private void reject(int index, String replacement) throws IOException {
        assertNotEquals(parts[index], replacement);
        String[] files = parts.clone();
        files[index] = replacement;
        if (index == 3) files[5] = replacement + COMMANDS;
        ProofSource changed = edited(files);
        var error = assertThrows(LocalProofVerifier.Diagnostic.class, () -> NativeProofInputs.freeze(changed));
        assertFalse(error.getMessage().contains(FIRST));
        assertNull(error.getCause());
    }

    @Test void actualProtocolRestoresOnlyDetachedCanonicalData() throws IOException {
        var inputs = NativeProofInputs.freeze(source);
        assertEquals(TARGETS, inputs.targets());
        assertEquals(Formalization.AXIOMS, inputs.axioms());
        assertThrows(UnsupportedOperationException.class, () -> inputs.targets().clear());
        assertThrows(UnsupportedOperationException.class, () -> inputs.axioms().clear());
        source.payload()[0] = 0;
        ((ObjectNode) source.config()).removeAll();
        inputs.challenge()[0] = 0;
        inputs.solution()[0] = 0;
        inputs.audit()[0] = 0;
        inputs.config()[0] = 0;
        assertArrayEquals(parts[2].getBytes(UTF_8), inputs.challenge());
        assertArrayEquals(parts[3].getBytes(UTF_8), inputs.solution());
        assertArrayEquals(parts[4].getBytes(UTF_8), inputs.config());
        assertArrayEquals((parts[3] + COMMANDS).getBytes(UTF_8), inputs.audit());
        assertFalse(inputs.toString().contains(FIRST));
    }

    @Test void broaderIsolatedReplaySyntaxIsNotAllowedInNativePreflight() throws IOException {
        for (String prefix : List.of("import Init\n", "-- commentary\n", "public section\n", "module\n", "\n")) {
            Files.writeString(root.resolve("lean/Solution.lean"), prefix + parts[3]);
            ProofSource broader = ProofSource.freeze(new ProofInputs(root), inventory);
            assertThrows(IOException.class, () -> NativeProofInputs.freeze(broader));
        }
    }

    @Test void nestedInductionAfterTwentyThousandTacticLinesRoundTripsByteForByte() throws IOException {
        String statement = "(a b : Nat) : a + b = a + b";
        String proof = "symm\n".repeat(20_000) + """
                induction a with
                | zero => rfl
                | succ x ih =>
                  induction b with
                  | zero => rfl
                  | succ y ih2 => rfl""";
        var rows = JSON.createArrayNode();
        rows.addObject().put("target", FIRST).put("statement", statement).put("proof", proof);
        var draft = ProofDraft.assemble(List.of(FIRST), rows);
        for (var file : draft.files().entrySet()) Files.write(root.resolve(file.getKey()), file.getValue());
        var one = new Formalization.Inventory("r1", "session", "", Map.of(), true, List.of(),
                List.of(claim(FIRST, statement)));
        var frozen = NativeProofInputs.freeze(ProofSource.freeze(new ProofInputs(root), one));
        assertArrayEquals(draft.files().get("lean/Solution.lean"), frozen.solution());
        String text = new String(frozen.solution(), UTF_8);
        assertEquals(20_010, text.lines().count());
        assertTrue(text.contains("    induction b with\n    | zero =>\n      rfl"));
    }

    @Test void largeInventoryBindsEveryDeclarationAndTheLastAuditCommand() throws IOException {
        var names = IntStream.rangeClosed(1, 20_001).mapToObj(n -> switch (n) {
            case 1 -> "X".repeat(241);
            case 2 -> "Long.".repeat(20_000) + "last";
            default -> "Example.generated" + n;
        }).toList();
        String statement = "(n : Nat) : n = n";
        var rows = JSON.createArrayNode();
        for (String name : names) rows.addObject().put("target", name).put("statement", statement).put("proof", "rfl");
        var files = ProofDraft.assemble(names, rows).files();
        for (var file : files.entrySet()) Files.write(root.resolve(file.getKey()), file.getValue());
        var many = new Formalization.Inventory("r1", "session", "", Map.of(), true, List.of(),
                names.stream().map(name -> claim(name, statement)).toList());
        var packed = ProofSource.freeze(new ProofInputs(root), many);
        assertTrue(packed.payload().length > 4 * 1024 * 1024);
        var frozen = NativeProofInputs.freeze(packed);
        assertEquals(names, frozen.targets());
        assertArrayEquals(files.get("lean/Challenge.lean"), frozen.challenge());
        assertArrayEquals(files.get("lean/Solution.lean"), frozen.solution());
        assertArrayEquals(files.get("lean/comparator.json"), frozen.config());
        var audit = new StringBuilder(new String(frozen.solution(), UTF_8)).append('\n');
        for (String name : names) audit.append("#print axioms ").append(name).append('\n');
        assertArrayEquals(audit.toString().getBytes(UTF_8), frozen.audit());
        // Alter only the final audit command, with all file digests and the Base64 framing still intact.
        byte[] payload = packed.payload();
        int i = payload.length - 8;
        payload[i] = (byte) (payload[i] == 'A' ? 'B' : 'A');
        assertThrows(LocalProofVerifier.Diagnostic.class, () -> NativeProofInputs.freeze(packed));
    }

    @Test void onlyOriginalDraftGrammarAndExactFormattingAreAllowed() throws IOException {
        for (String tactic : List.of("native_decide", "sorry", "admit", "run_tac pure ()", "macro t", "simp -- note",
                "/- note -/ simp", "rfl\n  #check Nat", "exact h\n#print axioms Example.keep", "exact unknown",
                "rw  [← h]", "rw [← h] ", "\trfl", "rfl\u200b", "symm\n  ".repeat(33) + "sorry")) {
            reject(3, parts[3].replace("rw [← h]", tactic));
        }
        reject(3, parts[3].replace("\n", "\r\n"));
        reject(3, parts[3].replace("theorem ", "public theorem "));
        reject(3, parts[3].stripTrailing());
        reject(3, parts[3].replace("  intro h\n", ""));
        reject(3, parts[3].replace(SECOND, FIRST));
        reject(3, parts[3].replace(IMPLICATION, ": True"));
        reject(2, parts[2].replace(" sorry", " trivial"));
        reject(2, "import Std\n" + parts[2]);
        reject(2, parts[2].replace(STATEMENT, ": True"));
        for (String bad : List.of(": IO Unit", ": True /- hidden -/", ": True := by sorry", ": atLeast 1")) {
            var files = parts.clone();
            files[2] = files[2].replace(STATEMENT, bad);
            files[3] = files[3].replace(STATEMENT, bad).replace("rw [← h]", "trivial");
            files[5] = files[3] + COMMANDS;
            ProofSource changed = edited(files);
            assertThrows(IOException.class, () -> NativeProofInputs.freeze(changed));
        }
    }

    @Test void projectManifestConfigAndOrderedAuditMustAllMatch() throws IOException {
        reject(0, parts[0] + "# comment\n");
        reject(1, parts[1].replace("LocalReplay", "Other"));
        reject(4, parts[4] + "\n");
        reject(4, parts[4].replace("propext", "sorryAx"));
        reject(4, parts[4].replace(FIRST, SECOND));
        reject(4, parts[4].replace("[\"" + FIRST + "\",\"" + SECOND + "\"]",
                "[\"" + SECOND + "\",\"" + FIRST + "\"]"));
        reject(4, parts[4].replace("{", "{\"external_kernels\":[],"));
        reject(5, parts[3]);
        reject(5, parts[5].replace(FIRST, SECOND));
        reject(5, parts[5] + "#print axioms Example.swap\n");
        reject(5, parts[5] + "#check Nat\n");
        reject(5, parts[3] + "\n#print axioms Example.keep\n#print axioms Example.swap\n");
        reject(5, parts[5].replace("rw [← h]", "rfl"));
    }

    @Test void staleInputsOrDetachedConfigurationCannotBeUsed() throws IOException {
        var files = parts.clone();
        files[3] = files[3].replace("rw [← h]", "exact h.symm");
        files[5] = files[3] + COMMANDS;
        ProofSource equivalent = edited(files);
        assertDoesNotThrow(() -> NativeProofInputs.freeze(equivalent));
        var stale = new ProofSource(source.inputs(), source.config(), equivalent.payload());
        assertThrows(IOException.class, () -> NativeProofInputs.freeze(stale));
        ((ObjectNode) source.config()).put("solution_module", "Different");
        assertThrows(IOException.class, () -> NativeProofInputs.freeze(source));
    }

    @Test void framingAndDecodingViolationsDoNotLeakSourceText() {
        String valid = new String(source.payload(), US_ASCII);
        for (String bad : List.of("", "\n", valid + "\n", valid + "QQ==\n", valid.stripTrailing(),
                valid.replace("\n", "\r\n"), valid.replace("=", ""), valid.substring(valid.indexOf('\n') + 1),
                "!" + valid.substring(1))) {
            assertNotEquals(valid, bad);
            var changed = new ProofSource(source.inputs(), source.config(), bad.getBytes(US_ASCII));
            assertThrows(LocalProofVerifier.Diagnostic.class, () -> NativeProofInputs.freeze(changed));
        }
        String[] invalidUtf8 = valid.split("\n", -1);
        invalidUtf8[3] = Base64.getEncoder().encodeToString(new byte[]{(byte) 0xc3, 0x28});
        var malformed = new ProofSource(source.inputs(), source.config(), String.join("\n", invalidUtf8).getBytes(US_ASCII));
        assertThrows(LocalProofVerifier.Diagnostic.class, () -> NativeProofInputs.freeze(malformed));
        assertThrows(IOException.class, () -> NativeProofInputs.freeze(null));
        assertThrows(IOException.class, () -> NativeProofInputs.freeze(new ProofSource(null, null, null)));
    }
}
