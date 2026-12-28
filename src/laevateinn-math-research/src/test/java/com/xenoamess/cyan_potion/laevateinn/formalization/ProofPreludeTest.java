package com.xenoamess.cyan_potion.laevateinn.formalization;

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
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofPrelude.TEXT;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ProofPreludeTest {
    private static final String TARGET = "Example.keep";
    private static final String FIB = "Prod.fst (MathCoreV1.fib n)";
    @TempDir Path root;
    private Formalization.Inventory inventory;
    private String challenge;
    private String solution;

    private void prepare(String term) throws IOException {
        LeanToolchains.lock(root, "4.37.1");
        String statement = "(n : Nat) : " + term + " = " + term;
        var declarations = JSON.createArrayNode();
        declarations.addObject().put("target", TARGET).put("statement", statement).put("proof", "rfl");
        var draft = ProofDraft.assemble(List.of(TARGET), declarations);
        for (var file : draft.files().entrySet()) Files.write(root.resolve(file.getKey()), file.getValue());
        String header = "theorem " + TARGET + " " + statement;
        challenge = header + " := by sorry\n";
        solution = header + " := by\n  rfl\n";
        var claim = new Formalization.Claim("A", TARGET, sha256(header.getBytes(UTF_8)), true);
        inventory = new Formalization.Inventory("edition", "session", "", Map.of(), true, List.of(), List.of(claim));
    }

    private ProofSource freeze() throws IOException {
        return ProofSource.freeze(new ProofInputs(root), inventory);
    }

    private void prefixes(String left, String right) throws IOException {
        Files.writeString(root.resolve("lean/Challenge.lean"), left + challenge);
        Files.writeString(root.resolve("lean/Solution.lean"), right + solution);
    }

    private void checkFiles(String prefix) throws IOException {
        var frozen = freeze();
        var nativeInputs = NativeProofInputs.freeze(frozen);
        assertEquals(List.of(TARGET), nativeInputs.targets());
        assertTrue(frozen.config().get("definition_names").isEmpty());
        assertEquals(prefix + challenge, new String(nativeInputs.challenge(), UTF_8));
        assertEquals(prefix + solution, new String(nativeInputs.solution(), UTF_8));
        assertEquals(sha256(nativeInputs.challenge()), frozen.inputs().challengeSha256());
        assertEquals(sha256(nativeInputs.solution()), frozen.inputs().solutionSha256());
        assertEquals(prefix + solution + "\n#print axioms " + TARGET + "\n", new String(nativeInputs.audit(), UTF_8));
    }

    @Test void changingTheApprovedBytesRequiresANewDefinitionVersion() {
        assertEquals("a977e9710b2bdc8c931ce72ba19796cc944c4c038c569adff171305c7b370030", sha256(TEXT.getBytes(UTF_8)));
    }

    @Test void bundledDefinitionsStayInBothDigestsAndTheAuditButAreNotTargets() throws IOException {
        prepare(FIB);
        checkFiles(TEXT);
        Files.writeString(root.resolve("lean/Solution.lean"), TEXT + solution.replace(FIB, "n"));
        assertThrows(IOException.class, this::freeze);
    }

    @Test void bothSidesNeedTheExactSamePrefixEvenForAnUnusedDefinition() throws IOException {
        prepare(FIB);
        prefixes("", TEXT);
        assertThrows(IOException.class, this::freeze);
        prefixes(TEXT, "");
        assertThrows(IOException.class, this::freeze);
        String changed = TEXT.replace("List.cons true", "List.cons false");
        assertNotEquals(TEXT, changed);
        for (String invalid : List.of(changed, TEXT.replace("\n", "\r\n"), "\n" + TEXT, TEXT + TEXT,
                TEXT + "def Other.extra : Nat := 0\n", "def Other.extra : Nat := 0\n")) {
            prefixes(invalid, invalid);
            assertThrows(IOException.class, this::freeze);
            prefixes(TEXT, invalid);
            assertThrows(IOException.class, this::freeze);
        }
    }

    @Test void nativeRecoveryRegeneratesTheRequiredPrefixDespiteRecomputedHashes() throws IOException {
        prepare("Prod.snd (MathCoreV1.words n)");
        checkFiles(TEXT);
        prefixes("", "");
        var missing = freeze();
        assertThrows(IOException.class, () -> NativeProofInputs.freeze(missing));
    }

    @Test void oldFilesStayByteIdenticalAndCannotAcquireASuperfluousNativePrefix() throws IOException {
        prepare("n");
        checkFiles("");
        prefixes(TEXT, TEXT);
        var extra = freeze();
        assertThrows(IOException.class, () -> NativeProofInputs.freeze(extra));
    }
}
