package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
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
        String manifest = write("lean/lake-manifest.json", "{\"version\":\"1.2.0\",\"packages\":[]}");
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
        String conclusion = "本版全文所有数学结论均已完成形式化证明。";
        var report = new StepReport(REVISION, conclusion,
                StepReport.Meaning.COMPLETE, conclusion, result.gaps(), result.receipts());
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
    void isolationIsRecordedButNeverDeterminesMathematicalCoverage() throws IOException {
        assertEquals(Formalization.Isolation.YES, verifyArtifacts().isolation());
        comparator.put("isolated", false).put("platform", "Windows");
        ((ArrayNode) comparator.get("command")).add("--inadvisably-no-sandbox");
        assertEquals(Formalization.Isolation.MIXED, verifyArtifacts().isolation());
        lean.put("isolated", false);
        var nativeResult = verifyArtifacts();
        assertTrue(nativeResult.passed(), nativeResult::report);
        assertTrue(nativeResult.summary().contains("未隔离"));
        assertTrue(nativeResult.summary().contains("官方核验未执行"));
        assertEquals(2, nativeResult.receipts().size());
        target(comparator, 0).put("statementMatches", false);
        assertFalse(verifyArtifacts().passed());
    }

    @Test
    void noRemoteTimedOutOrUnexecutedComparisonCanReplaceLean() throws IOException {
        for (String flag : List.of("local", "cleanBuild")) {
            comparator.put(flag, false);
            assertEquals(Set.of(), verifyArtifacts().comparator());
            comparator.put(flag, true);
        }
        comparator.put("platform", "");
        assertFalse(verifyArtifacts().passed());
        comparator.put("platform", "Windows").put("timedOut", true);
        assertFalse(verifyArtifacts().passed());
        comparator.put("timedOut", false).put("exitCode", 2);
        assertFalse(verifyArtifacts().passed());
        comparator.put("exitCode", 0);
        ((ArrayNode) comparator.get("command")).add("--help");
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
        write("lean/lake-manifest.json", "{\"version\":\"1.2.0\",\"packages\":[{}]}");
        assertTrue(verifyArtifacts().both().isEmpty());
        assertTrue(verifyArtifacts().gaps().stream().anyMatch(s -> s.contains("manifest")));
        write("lean/lake-manifest.json", "{\"version\":\"1.2.0\",\"packages\":[]}");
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

    @Test void shelfRegistrationMustIdentifyTheFrozenPaperAndEditionEvenForIdenticalSources() throws IOException {
        String body = Files.readString(root.resolve("manuscript/main.tex"));
        var shelf = new PaperStore(root.resolve("shelf"));
        shelf.create("example", "Two synthetic results");
        shelf.saveDraft("example", body, null);
        root = shelf.saveDraft("example", body, null).directory();
        simulatedArtifacts();
        var registered = (ObjectNode) JSON.readTree(Files.readString(root.resolve("research/claims.json")));
        registered.put("sourceSha256", inventory.at("/manuscriptSha256/main.tex").textValue());
        replaceRegistration(registered.put("paperId", "another").put("edition", 2));
        assertFalse(verifyArtifacts().inventoryVerified());
        replaceRegistration(registered.put("paperId", "example").put("edition", 1));
        assertTrue(verifyArtifacts().report().contains("登记稿次"));
        replaceRegistration(registered.put("edition", 2));
        assertTrue(verifyArtifacts().passed());
        write("editions/v002/main.tex", "Changed in the archive");
        assertTrue(verifyArtifacts().receipts().isEmpty());
    }

    @Test void reportsMissingMappingsByManuscriptIdWithoutQuotingUnknownDeclarations() throws IOException {
        var registered = (ObjectNode) JSON.readTree(Files.readString(root.resolve("research/claims.json")));
        var row = ((ArrayNode) registered.get("claims")).remove(1);
        replaceRegistration(registered);
        assertTrue(verifyArtifacts().report().contains("请补齐 1 项结论编号（B）"));
        ((ArrayNode) registered.get("claims")).add(row);
        replaceRegistration(registered);
        var config = (ObjectNode) JSON.readTree(Files.readString(root.resolve("lean/comparator.json")));
        config.putArray("theorem_names").add("Result.b").add("Unrelated.private");
        ((ObjectNode) comparator.get("inputs")).put("configSha256", write("lean/comparator.json", config.toString()));
        var result = verifyArtifacts();
        assertTrue(result.report().contains("请补齐 1 项结论编号（A）对应的声明"));
        assertTrue(result.report().contains("请核对 1 个清单外声明"));
        assertFalse(result.report().contains("Unrelated.private"));
        assertTrue(result.comparator().isEmpty());
        assertEquals(Set.of("A", "B"), result.lean());
    }

    @Test void declaredTargetStatementMustAgreeWithInventory() throws IOException {
        var record = (ObjectNode) JSON.readTree(Files.readString(root.resolve("research/claims.json")));
        var claim = (ObjectNode) record.path("claims").get(0);
        claim.put("statementSha256", inventory.path("claims").get(1).path("statementSha256").textValue());
        replaceRegistration(record);
        assertFalse(verifyArtifacts().inventoryVerified());
    }

    @Test void linkedInputsCannotEarnReceiptsEvenWhenTheirBytesStillMatch() throws IOException {
        var shared = Files.createDirectory(root.resolve("other-paper")).resolve("private-copy");
        for (String name : List.of("manuscript/main.tex", "research/claims.json", "lean/lean-toolchain",
                "lean/lake-manifest.json", "lean/Solution.lean", "lean/comparator.json")) {
            Files.createLink(shared, root.resolve(name));
            var result = verifyArtifacts();
            assertFalse(result.passed(), name);
            assertFalse(result.report().contains(shared.toString()), name);
            assertTrue(result.receipts().stream().noneMatch(r -> r.check() == StepReport.Check.LOCAL_PROOFS));
            if (name.startsWith("lean/")) assertTrue(result.inventoryVerified());
            else assertTrue(result.receipts().isEmpty());
            Files.delete(shared);
        }
        assertTrue(verifyArtifacts().passed());
    }

    @Test void caseOnlyRenamesInvalidateOldInputsOnWindowsAndLinux() throws IOException {
        for (String name : List.of("research/claims.json", "lean/lean-toolchain", "lean/lake-manifest.json",
                "lean/Challenge.lean", "lean/Solution.lean", "lean/comparator.json")) {
            Path original = root.resolve(name);
            Path renamed = original.resolveSibling(original.getFileName().toString().toUpperCase(java.util.Locale.ROOT));
            byte[] content = Files.readAllBytes(original);
            Files.delete(original);
            Files.write(renamed, content);
            var result = verifyArtifacts();
            assertFalse(result.passed(), name);
            assertEquals(name.startsWith("lean/"), result.inventoryVerified(), name);
            assertTrue(result.both().isEmpty(), name);
            Files.delete(renamed);
            Files.write(original, content);
        }
        assertTrue(verifyArtifacts().passed());
    }

    @Test void renameWithUnchangedContentRequiresANewLeanInvocation() throws IOException {
        String source = Files.readString(root.resolve("lean/Solution.lean"));
        write("lean/Proof/New.lean", source);
        ((ObjectNode) lean.get("inputs")).put("solutionModule", "Proof.New");
        ((ObjectNode) comparator.get("inputs")).put("solutionModule", "Proof.New");
        String config = Files.readString(root.resolve("lean/comparator.json")).replace("Solution", "Proof.New");
        ((ObjectNode) comparator.get("inputs")).put("configSha256", write("lean/comparator.json", config));
        assertTrue(verifyArtifacts().lean().isEmpty());
        lean.putArray("command").add("lake").add("env").add("lean").add("Old/New.lean");
        assertTrue(verifyArtifacts().lean().isEmpty());
        lean.putArray("command").add("lean").add("Proof/New.LEAN");
        assertTrue(verifyArtifacts().lean().isEmpty());
        lean.putArray("command").add("lake").add("env").add("lean").add(".\\Proof\\New.lean");
        assertTrue(verifyArtifacts().passed());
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
            String hash = write("lean/lake-manifest.json", "{\"version\":\"1.2.0\",\"packages\":" + packages + "}");
            ((ObjectNode) lean.get("inputs")).put("manifestSha256", hash);
            ((ObjectNode) comparator.get("inputs")).put("manifestSha256", hash);
            assertFalse(verifyArtifacts().passed(), packages);
        }
    }

    @Test void anUnversionedOrIncompatibleLakeFileCannotBeRecertifiedByUpdatingBothHashes() throws IOException {
        for (String fields : List.of("{}", "{\"version\":null}", "{\"version\":true}", "{\"version\":4}",
                "{\"schemaVersion\":-5}", "{\"version\":5.5}", "{\"version\":\"5\"}",
                "{\"version\":\"0.4.99\"}", "{\"version\":\"1.2\"}", "{\"version\":\"1.2.3-\"}",
                "{\"version\":\"1.2.3 extra\"}", "{\"version\":\"2.0.0\"}", "{\"version\":\"v4.36.0\"}",
                "{\"version\":\"invalid\",\"schemaVersion\":6}")) {
            var result = withManifest(fields);
            assertTrue(result.inventoryVerified());
            assertTrue(result.lean().isEmpty() && result.comparator().isEmpty(), fields);
            assertFalse(result.passed());
            assertTrue(result.report().contains("格式版本"));
            assertEquals(1, result.receipts().size());
        }
        for (String fields : List.of("{\"version\":5}", "{\"schemaVersion\":6}", "{\"version\":\"0.5.0\"}",
                "{\"version\":\"0.10.2\"}", "{\"version\":\"1.3.0\"}", "{\"version\":\"1.2.0-preview\"}")) {
            var result = withManifest(fields);
            assertTrue(result.passed(), result::report);
        }
    }

    private Result withManifest(String fields) throws IOException {
        var manifest = (ObjectNode) JSON.readTree(fields);
        manifest.putArray("packages");
        String hash = write("lean/lake-manifest.json", manifest.toString());
        ((ObjectNode) lean.get("inputs")).put("manifestSha256", hash);
        ((ObjectNode) comparator.get("inputs")).put("manifestSha256", hash);
        return verifyArtifacts();
    }

    @Test void branchRequestNeedsAResolvedLakeGitRevisionForBothReceipts() throws IOException {
        var manifest = JSON.createObjectNode().put("version", "1.2.0");
        var pkg = manifest.putArray("packages").addObject().put("name", "Synthetic").put("type", "git")
                .put("inputRev", "main");
        for (String rev : List.of("", "main", "fc34a1", "a".repeat(40), "b".repeat(64))) {
            if (!rev.isEmpty()) pkg.put("rev", rev);
            String hash = write("lean/lake-manifest.json", manifest.toString());
            ((ObjectNode) lean.get("inputs")).put("manifestSha256", hash);
            ((ObjectNode) comparator.get("inputs")).put("manifestSha256", hash);
            var result = verifyArtifacts();
            if (rev.length() >= 40) {
                assertTrue(result.passed(), result.report());
            } else {
                assertTrue(result.report().contains("Git 依赖未锁定"));
                assertTrue(result.lean().isEmpty() && result.comparator().isEmpty());
                assertTrue(result.inventoryVerified());
            }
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

    @Test void requestsOnlyMissingChecksForEachNumberedConclusion() throws IOException {
        ((ArrayNode) lean.get("targets")).remove(1);
        ((ArrayNode) comparator.get("targets")).remove(0);
        var result = verifyArtifacts();
        assertEquals(2, result.gaps().size());
        String report = result.report();
        assertTrue(report.startsWith(result.summary() + "\n1. A · 缺少有效本机 Comparator 比较"));
        assertTrue(report.contains("在本机比较并保存逐项结果"));
        assertTrue(report.contains("\n2. B · 缺少有效 Lean 源码重放"));
        assertTrue(report.contains("锁定版本"));
        assertFalse(report.contains("Synthetic"));
    }

    @Test void aSingleTargetListsEveryRepairWithoutRepeatingMissingResult() throws IOException {
        var a = target(lean, 0);
        a.put("accepted", false).put("replayedFromSource", false)
                .put("dependenciesAudited", false).put("hasPlaceholders", true);
        a.putArray("missingDefinitions").add("not-for-display");
        a.putArray("axioms").add("not-for-display");
        var result = verifyArtifacts();
        assertEquals(Set.of("B"), result.both());
        assertEquals(1, result.gaps().size());
        String report = result.report();
        for (String repair : List.of("A · Lean", "内核未接受", "从冻结的 Solution", "依赖审计",
                "证明含占位", "缺失 1 个定义", "未许可公理", "重放此目标")) {
            assertTrue(report.contains(repair), repair);
        }
        assertFalse(report.contains("not-for-display"));
        assertFalse(report.contains("B ·"));
        assertFalse(result.passed());
    }

    @Test void remediationDistinguishesMissingInventoryRunTimeoutAndSuccessfulCoverage() throws IOException {
        assertTrue(verify(root, REVISION, SESSION, null, null).report().contains("独立清点本版正文"));
        var inventoryOnly = verify(root, REVISION, SESSION, JSON.writeValueAsBytes(inventory), null);
        assertTrue(inventoryOnly.report().contains("保存命令、版本、输出和逐项结果"));
        var good = verifyArtifacts();
        assertEquals(good.summary(), good.report());
        comparator.put("timedOut", true).put("exitCode", -1);
        assertTrue(verifyArtifacts().report().contains("本机 Comparator · 运行超时"));
        comparator.put("timedOut", false);
        assertTrue(verifyArtifacts().report().contains("退出码 -1"));
    }

    @Test
    void separateReplayedProofVersionsCannotBeCombined() throws IOException {
        lean.putArray("command").add("lean").add("Alternative.lean");
        String alternative = write("lean/Alternative.lean", "Different proof version");
        ((ObjectNode) lean.get("inputs")).put("solutionModule", "Alternative").put("solutionSha256", alternative);
        var result = verifyArtifacts();
        assertEquals(result.known(), result.lean());
        assertEquals(result.known(), result.comparator());
        assertEquals(Set.of(), result.both());
        assertFalse(result.passed());
    }
}
