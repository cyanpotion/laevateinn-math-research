package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.*;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class FormalizationTest {
    private static final String LOCK = "leanprover/lean4:v4.10.0";
    private static final String REVISION = "frozen-101";
    private static final String SESSION = "local-verifier-23";
    @TempDir Path root;
    private ObjectNode inventory;
    private ObjectNode replay;
    private ArrayNode runs;
    private ObjectNode lean;
    private ObjectNode comparator;

    @BeforeEach
    void simulatedArtifacts() throws IOException {
        LeanToolchains.lock(root, LOCK);
        String manuscript = write("manuscript/main.tex", "Theorem A. See Appendix B.");
        String appendix = write("manuscript/appendix.tex", "Example B.");
        String registered = write("research/claims.json", """
                {"claims":[{"id":"A","target":"Result.a"},{"id":"B","target":"Result.b"}]}
                """);
        String statementA = sha256("statement A".getBytes(UTF_8));
        String statementB = sha256("statement B".getBytes(UTF_8));
        inventory = JSON.valueToTree(new Inventory(REVISION, SESSION, registered,
                Map.of("main.tex", manuscript, "appendix.tex", appendix), true, List.of(),
                List.of(new Claim("A", "Result.a", statementA, true),
                        new Claim("B", "Result.b", statementB, true))));
        String manifest = write("lean/lake-manifest.json", "{\"packages\":[]}");
        String challenge = write("lean/Challenge.lean", "theorem Result.a : True := by sorry\n"
                + "theorem Result.b : True := by sorry\n");
        String solution = write("lean/Solution.lean", "-- a comment mentioning sorry\n"
                + "theorem Result.a : True := by trivial\ntheorem Result.b : True := by trivial\n");
        String config = write("lean/comparator.json", """
                {"challenge_module":"Challenge","solution_module":"Solution","theorem_names":["Result.a","Result.b"],
                 "permitted_axioms":["propext","Classical.choice","Quot.sound"]}
                """);
        var targets = List.of(
                new Target("A", "Result.a", statementA, true, true, true, true, false, List.of(), List.of()),
                new Target("B", "Result.b", statementB, true, true, true, true, false, List.of(), List.of("propext")));
        var build = new Run(Tool.LEAN, new Inputs(LOCK, manifest, "Challenge", challenge, "Solution", solution, ""),
                "4.10.0", "5.0", "Windows", "Windows", true, true, true, List.of("lean", "Solution.lean"),
                "Synthetic kernel results A, B", 0, false, targets);
        var compare = new Run(Tool.COMPARATOR,
                new Inputs(LOCK, manifest, "Challenge", challenge, "Solution", solution, config),
                "test-1", "5.0", "Windows", "Linux", true, true, true, List.of("lake", "comparator", "--json"),
                "Synthetic comparison A, B", 0, false, targets);
        replay = JSON.valueToTree(new Replay(REVISION, SESSION, sha256(JSON.writeValueAsBytes(inventory)),
                List.of(build, compare)));
        runs = (ArrayNode) replay.get("runs");
        lean = (ObjectNode) runs.get(0);
        comparator = (ObjectNode) runs.get(1);
    }

    private String write(String relative, String source) throws IOException {
        Path path = root.resolve(relative);
        Files.createDirectories(path.getParent());
        Files.writeString(path, source);
        return sha256(source.getBytes(UTF_8));
    }

    private static ObjectNode target(ObjectNode run, int index) {
        return (ObjectNode) run.path("targets").get(index);
    }

    private Result verifyArtifacts() throws IOException {
        return verify(root, REVISION, SESSION, JSON.writeValueAsBytes(inventory), JSON.writeValueAsBytes(replay));
    }

    @Test
    void challengeHolesAreDistinctFromSolutionAxiomAuditAndBothReceiptsReachWorkflow() throws IOException {
        var result = verifyArtifacts();
        assertTrue(result.passed(), result.gaps().toString());
        assertEquals(Set.of("A", "B"), result.both());
        assertTrue(result.summary().contains("官方核验未执行"));
        var report = new StepReport(REVISION, "本机两项已全部通过。官方核验未执行。",
                StepReport.Meaning.COMPLETE, "本机两项已全部通过", result.gaps(), result.receipts());
        assertEquals(List.of(), report.gaps(4));
    }

    @Test
    void replyAloneAndMissingOrMalformedToolOutputCannotProveAnything() throws IOException {
        var noProof = verify(root, REVISION, SESSION, null, null);
        assertFalse(noProof.passed());
        assertTrue(noProof.receipts().isEmpty());
        byte[] text = "本机两项已全部通过。".getBytes(UTF_8);
        assertFalse(verify(root, REVISION, SESSION, text, text).inventoryVerified());
        var onlyInventory = verify(root, REVISION, SESSION, JSON.writeValueAsBytes(inventory), text);
        assertTrue(onlyInventory.inventoryVerified());
        assertFalse(onlyInventory.passed());
        assertEquals(StepReport.Check.INVENTORY, onlyInventory.receipts().getFirst().check());
        lean.remove("exitCode");
        assertFalse(verifyArtifacts().passed());
    }

    @Test
    void equalColumnTotalsDoNotProveIntersection() throws IOException {
        ((ArrayNode) lean.get("targets")).remove(1);
        ((ArrayNode) comparator.get("targets")).remove(0);
        var result = verifyArtifacts();
        assertEquals(Set.of("A"), result.lean());
        assertEquals(Set.of("B"), result.comparator());
        assertEquals(Set.of(), result.both());
        assertFalse(result.passed());
        assertEquals(1, result.receipts().size());
    }

    @Test
    void emptyUnreviewedOmittedAndDuplicateClaimsLeaveDenominatorUnknown() throws IOException {
        inventory.put("complete", false);
        assertTrue(verifyArtifacts().summary().contains("清单未核定"));
        inventory.put("complete", true);
        var claims = (ArrayNode) inventory.get("claims");
        claims.add(claims.get(0).deepCopy());
        assertFalse(verifyArtifacts().inventoryVerified());
        claims.remove(2);
        claims.remove(1);
        assertFalse(verifyArtifacts().inventoryVerified());
        claims.removeAll();
        assertFalse(verifyArtifacts().inventoryVerified());
    }

    @Test
    void staleRevisionsReceiptsAndChangedManuscriptsRequireFreshAudit() throws IOException {
        replay.put("session", "other");
        assertFalse(verifyArtifacts().passed());
        replay.put("session", SESSION).put("revision", "earlier");
        assertFalse(verifyArtifacts().passed());
        replay.put("revision", REVISION).put("inventorySha256", "old");
        assertFalse(verifyArtifacts().passed());
        write("manuscript/appendix.tex", "New claim C");
        assertFalse(verifyArtifacts().inventoryVerified());
    }

    @Test
    void omittedSupplementPreventsEvenAnOtherwiseMatchingInventory() throws IOException {
        write("manuscript/supplement/extra.tex", "Corollary C.");
        var result = verifyArtifacts();
        assertFalse(result.inventoryVerified());
        assertTrue(result.receipts().isEmpty());
        assertTrue(result.gaps().stream().anyMatch(s -> s.contains("extra.tex")));
    }

    @Test
    void successfulBuildIsNotAComparisonOrReplay() throws IOException {
        comparator.putArray("command").add("lake").add("build");
        assertTrue(verifyArtifacts().comparator().isEmpty());
        lean.putArray("command").add("lean").add("--version");
        assertTrue(verifyArtifacts().lean().isEmpty());
    }

    @Test
    void unauthorizedAxiomsMissingDependenciesOrPlaceholdersInvalidateOnlyAffectedProof() throws IOException {
        ObjectNode proof = target(lean, 0);
        for (String axiom : List.of("sorryAx", "Lean.ofReduceBool", "AdHocAxiom")) {
            proof.putArray("axioms").add(axiom);
            assertEquals(Set.of("B"), verifyArtifacts().both());
        }
        proof.putArray("axioms");
        proof.put("hasPlaceholders", true);
        assertFalse(verifyArtifacts().passed());
        proof.put("hasPlaceholders", false).putArray("missingDefinitions").add("aux");
        assertFalse(verifyArtifacts().passed());
        proof.putArray("missingDefinitions");
        for (String flag : List.of("accepted", "replayedFromSource", "dependenciesAudited", "statementMatches")) {
            proof.put(flag, false);
            assertFalse(verifyArtifacts().passed(), flag);
            proof.put(flag, true);
        }
        assertTrue(verifyArtifacts().passed());
    }

    @Test
    void duplicateUnknownAndWeakenedTargetsFailClosed() throws IOException {
        ArrayNode list = (ArrayNode) comparator.get("targets");
        list.add(list.get(0).deepCopy());
        assertEquals(Set.of("B"), verifyArtifacts().both());
        target(comparator, 2).put("id", "C");
        assertFalse(verifyArtifacts().passed());
        list.remove(2);
        target(comparator, 0).put("statementSha256", "weaker");
        assertEquals(Set.of("B"), verifyArtifacts().both());
    }

    @Test
    void noRemoteNativeUnsandboxedTimedOutOrUnexecutedComparisonCanReplaceLean() throws IOException {
        for (String flag : List.of("local", "isolated", "cleanBuild")) {
            comparator.put(flag, false);
            assertEquals(Set.of(), verifyArtifacts().comparator());
            comparator.put(flag, true);
        }
        comparator.put("platform", "Windows");
        assertFalse(verifyArtifacts().passed());
        comparator.put("platform", "Linux").put("timedOut", true);
        assertFalse(verifyArtifacts().passed());
        comparator.put("timedOut", false).put("exitCode", 2);
        assertFalse(verifyArtifacts().passed());
        comparator.put("exitCode", 0);
        ((ArrayNode) comparator.get("command")).add("--inadvisably-no-sandbox");
        assertFalse(verifyArtifacts().passed());
        runs.remove(1);
        var result = verifyArtifacts();
        assertEquals(Set.of("A", "B"), result.lean());
        assertEquals(Set.of(), result.comparator());
        assertFalse(result.passed());
    }

    @Test
    void lockManifestSolutionAndComparatorConfigAreBoundToActualPaperFiles() throws IOException {
        lean.put("toolVersion", "4.9.0");
        assertFalse(verifyArtifacts().passed());
        lean.put("toolVersion", "4.10.0");
        write("lean/lean-toolchain", "4.9.0\n");
        assertTrue(verifyArtifacts().both().isEmpty());
        write("lean/lean-toolchain", LOCK + "\n");
        write("lean/lake-manifest.json", "{\"packages\":[{}]}");
        assertTrue(verifyArtifacts().both().isEmpty());
        assertTrue(verifyArtifacts().gaps().stream().anyMatch(s -> s.contains("manifest")));
        write("lean/lake-manifest.json", "{\"packages\":[]}");
        String config = write("lean/comparator.json", """
                {"challenge_module":"Challenge","solution_module":"Solution","theorem_names":["Result.a","Result.b"],
                 "permitted_axioms":["sorryAx"]}
                """);
        ((ObjectNode) comparator.get("inputs")).put("configSha256", config);
        assertTrue(verifyArtifacts().comparator().isEmpty());
        write("lean/Solution.lean", "theorem Result.a : True := by sorry");
        assertTrue(verifyArtifacts().lean().isEmpty());
    }

    private void replaceRegistration(ObjectNode record) throws IOException {
        inventory.put("claimsSha256", write("research/claims.json", record.toString()));
        replay.put("inventorySha256", sha256(JSON.writeValueAsBytes(inventory)));
    }

    @Test void registeredSourceCannotContradictIndependentlyCountedVersion() throws IOException {
        var record = (ObjectNode) JSON.readTree(Files.readString(root.resolve("research/claims.json")));
        replaceRegistration(record.put("sourceSha256", "0".repeat(64)));
        assertFalse(verifyArtifacts().inventoryVerified());
        replaceRegistration(record.put("sourceSha256", inventory.path("manuscriptSha256").path("main.tex").textValue()));
        assertTrue(verifyArtifacts().passed());
        replaceRegistration(record.put("revision", "older"));
        assertFalse(verifyArtifacts().inventoryVerified());
    }

    @Test void declaredTargetStatementMustAgreeWithInventory() throws IOException {
        var record = (ObjectNode) JSON.readTree(Files.readString(root.resolve("research/claims.json")));
        var claim = (ObjectNode) record.path("claims").get(0);
        claim.put("statementSha256", inventory.path("claims").get(1).path("statementSha256").textValue());
        replaceRegistration(record);
        assertFalse(verifyArtifacts().inventoryVerified());
    }

    @Test void mixedCaseSupplementCannotBeOmittedOnWindows() throws IOException {
        var digest = write("manuscript/supplement/extra.TeX", "Extended proof.");
        assertFalse(verifyArtifacts().inventoryVerified());
        ((ObjectNode) inventory.get("manuscriptSha256")).put("supplement/extra.TeX", digest);
        replay.put("inventorySha256", sha256(JSON.writeValueAsBytes(inventory)));
        assertTrue(verifyArtifacts().passed());
    }

    @Test void proofAxiomDependenciesMustAgreeAsSetsAcrossBothChecks() throws IOException {
        target(comparator, 1).putArray("axioms").add("Quot.sound");
        var result = verifyArtifacts();
        assertEquals(Set.of("A"), result.both());
        assertFalse(result.passed());
        assertEquals(1, result.receipts().size());
        target(lean, 1).putArray("axioms").add("propext").add("Quot.sound");
        target(comparator, 1).putArray("axioms").add("Quot.sound").add("propext");
        assertTrue(verifyArtifacts().passed());
    }

    @Test void rehashingAMalformedManifestDoesNotMakeDependenciesKnown() throws IOException {
        for (String packages : List.of("[null]", "[{}]", "[{\"name\":\"P\"},{\"name\":\"P\"}]")) {
            String hash = write("lean/lake-manifest.json", "{\"packages\":" + packages + "}");
            ((ObjectNode) lean.get("inputs")).put("manifestSha256", hash);
            ((ObjectNode) comparator.get("inputs")).put("manifestSha256", hash);
            assertFalse(verifyArtifacts().passed(), packages);
        }
    }

    @Test void explicitStaleToolchainAndUnrelatedCommandCannotEarnProofCredit() throws IOException {
        comparator.putArray("command").add("lake").add("+leanprover/lean4:v4.9.0").add("comparator");
        assertTrue(verifyArtifacts().comparator().isEmpty());
        comparator.putArray("command").add("lake").add("+" + LOCK).add("comparator");
        assertTrue(verifyArtifacts().passed());
        lean.putArray("command").add("lake").add("env").add("echo").add("lean");
        assertTrue(verifyArtifacts().lean().isEmpty());
        lean.putArray("command").add("lake").add("env").add("lean").add("+4.9.0").add("Solution.lean");
        assertTrue(verifyArtifacts().lean().isEmpty());
        lean.putArray("command").add("lake").add("env").add("lean").add("Solution.lean");
        assertTrue(verifyArtifacts().passed());
        ((ObjectNode) lean.get("inputs")).put("configSha256", comparator.path("inputs").path("configSha256").textValue());
        assertTrue(verifyArtifacts().lean().isEmpty());
    }

    @Test void shardsFromDifferentComparatorReleasesCannotBePooled() throws IOException {
        var second = comparator.deepCopy();
        ((ArrayNode) comparator.get("targets")).remove(1);
        ((ArrayNode) second.get("targets")).remove(0);
        runs.add(second);
        assertTrue(verifyArtifacts().passed());
        second.put("toolVersion", "other-release");
        assertFalse(verifyArtifacts().passed());
        second.put("toolVersion", "test-1").put("lakeVersion", "4.0");
        assertFalse(verifyArtifacts().passed());
    }

    @Test
    void separateReplayedProofVersionsCannotBeCombined() throws IOException {
        String alternative = write("lean/Alternative.lean", "Different proof version");
        ((ObjectNode) lean.get("inputs")).put("solutionModule", "Alternative").put("solutionSha256", alternative);
        var result = verifyArtifacts();
        assertEquals(result.known(), result.lean());
        assertEquals(result.known(), result.comparator());
        assertEquals(Set.of(), result.both());
        assertFalse(result.passed());
    }
}
