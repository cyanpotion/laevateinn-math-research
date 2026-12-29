package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.WindowsVerifier;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Real isolated replay of a reviewed source that the restricted native renderer cannot reproduce. */
@EnabledOnOs(OS.WINDOWS)
@EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
@EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
@Timeout(value = 8, unit = TimeUnit.MINUTES)
class WindowsSourceReplayTest {
    private static final String HEADER = """
            theorem Trial.trim
                (n : Nat) :
                (0 + n) + 0 = n""";
    private static final String PROOF = """
              have h : 0 + n = n := Nat.zero_add n
              calc
                (0 + n) + 0 = 0 + n := Nat.add_zero _
                _ = n := h
            """;
    private static final List<String> COMMANDS = List.of("leanVersion", "lakeVersion", "solution",
            "challenge", "audit", "exportChallenge", "exportSolution", "replay", "compare");
    @TempDir Path root;

    Formalization.Inventory reviewed(boolean correct) throws IOException {
        return reviewed(correct ? PROOF : PROOF.replace("Nat.zero_add n", "True.intro"), "");
    }

    private Formalization.Inventory reviewed(String proof, String preamble) throws IOException {
        LeanToolchains.lock(root, System.getProperty("laevateinn.test.nativeVersion", "4.37.1"));
        var challenge = (preamble + HEADER + " := by sorry\n").getBytes(UTF_8);
        var solution = (preamble + HEADER + " := by\n" + proof).getBytes(UTF_8);
        Files.write(root.resolve("lean/Challenge.lean"), challenge);
        Files.write(root.resolve("lean/Solution.lean"), solution);
        Files.writeString(root.resolve("lean/lake-manifest.json"), """
                {"version":"1.2.0","name":"LocalReplay","lakeDir":".lake","packagesDir":".lake/packages","packages":[],"fixedToolchain":false}
                """);
        Files.writeString(root.resolve("lean/comparator.json"), """
                {"challenge_module":"Challenge","solution_module":"Solution","theorem_names":["Trial.trim"],
                 "definition_names":[],"permitted_axioms":["Classical.choice","Quot.sound","propext"]}
                """);
        var text = "Adding zero on both sides of a natural number leaves it unchanged.".getBytes(UTF_8);
        var claims = JSON.writeValueAsBytes(Map.of("claims", List.of(Map.of("id", "A", "target", "Trial.trim"))));
        Files.write(Files.createDirectories(root.resolve("manuscript")).resolve("main.tex"), text);
        Files.write(Files.createDirectories(root.resolve("research")).resolve("claims.json"), claims);
        String digest = sha256(HEADER.getBytes(UTF_8));
        assertEquals(Map.of("Trial.trim", digest), LocalProofVerifier.reviewHeaders(challenge, solution));
        var inventory = new Formalization.Inventory("edition", "session", sha256(claims),
                Map.of("main.tex", sha256(text)), true, List.of(),
                List.of(new Formalization.Claim("A", "Trial.trim", digest, true)));
        var initial = Formalization.verify(root, "edition", "session", JSON.writeValueAsBytes(inventory), null);
        assertTrue(initial.inventoryVerified(), initial::report);
        assertFalse(initial.passed());
        var source = ProofSource.freeze(new ProofInputs(root), inventory);
        assertEquals(sha256(solution), source.inputs().solutionSha256());
        assertThrows(IOException.class, () -> NativeProofInputs.freeze(source));
        return inventory;
    }

    private LocalProofVerifier.Outcome verify(boolean correct) throws Exception {
        var inventory = reviewed(correct);
        String previous = System.setProperty(NativeProofReplay.ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try {
            return LocalProofVerifier.verify(root, inventory);
        } finally {
            if (previous == null) System.clearProperty(NativeProofReplay.ROOT);
            else System.setProperty(NativeProofReplay.ROOT, previous);
        }
    }

    private static void checkAudit(LocalProofVerifier.Outcome outcome, int count) throws IOException {
        var log = JSON.readTree(outcome.replayBytes()).path("nativeAudit");
        assertEquals(1, log.path("reviewedDeclarations").intValue(), outcome.result()::report);
        assertFalse(log.toString().contains("Trial.trim"));
        assertEquals(4, log.path("toolSha256").size());
        var steps = log.path("commands");
        assertEquals(count, steps.size(), outcome.result()::report);
        for (int index = 0; index < count; index++) {
            JsonNode step = steps.get(index);
            assertEquals(COMMANDS.get(index), step.required("name").textValue());
            assertFalse(step.required("timedOut").booleanValue());
            assertTrue(step.required("exitCode").isIntegralNumber());
            if (count == 3 && index == 2) assertNotEquals(0, step.get("exitCode").intValue());
            else assertEquals(0, step.get("exitCode").intValue());
        }
        assertEquals(count == COMMANDS.size(), log.required("failure").textValue().isEmpty());
    }

    @Test void wrappedStatementAndLocalCalculationEarnBothIsolatedChecks() throws Exception {
        var outcome = verify(true);
        var result = outcome.result();
        assertTrue(result.passed(), result::report);
        assertEquals(Formalization.Isolation.YES, result.isolation());
        assertEquals(Set.of("A"), result.both());
        assertEquals(List.of(StepReport.Check.INVENTORY, StepReport.Check.LOCAL_PROOFS),
                result.receipts().stream().map(StepReport.Receipt::check).toList());
        var replay = JSON.readValue(outcome.replayBytes(), Formalization.Replay.class);
        assertEquals(List.of(Formalization.Tool.LEAN, Formalization.Tool.COMPARATOR),
                replay.runs().stream().map(Formalization.Run::tool).toList());
        assertTrue(replay.runs().stream().allMatch(Formalization.Run::isolated));
        checkAudit(outcome, 9);
        assertTrue(ProofExecution.evidence(outcome.inventoryBytes(), outcome.replayBytes()).contains("Trial.trim"));
        var saved = Formalization.verify(root, "edition", "session", outcome.inventoryBytes(), outcome.replayBytes());
        assertTrue(saved.passed(), saved::report);
        assertEquals(result.receipts(), saved.receipts());
        assertEquals(Formalization.Isolation.YES, saved.isolation());

        var altered = JSON.readTree(outcome.replayBytes());
        ((ObjectNode) altered.at("/nativeAudit/commands/2")).put("stderrSha256", sha256("warning".getBytes(UTF_8)));
        assertThrows(IOException.class, () -> ProofExecution.evidence(outcome.inventoryBytes(), JSON.writeValueAsBytes(altered)));
    }

    @Test void moduleCompilationCarriesBothExtraRegionsFromTrialThroughAuditAndBothExports() throws Exception {
        Path tools = Path.of(System.getProperty("laevateinn.test.nativeLean"));
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isRegularFile(
                tools.resolve("lib/lean/Init/Data/Iterators/Lemmas/Basic.ir.sig")), "Needs the full Init IR signatures");
        var inventory = reviewed(PROOF, "module\npublic import Init\npublic section\n");
        var source = Files.readString(root.resolve("lean/Solution.lean"));
        var profile = root.resolve("test-profile");
        String previous = System.setProperty(NativeProofReplay.ROOT, tools.toString());
        try {
            var built = AutomaticLeanTrial.prepare(profile, root, source);
            assertTrue(built.result().clean(), built.result()::feedback);
            assertNotNull(built.start);
            var outcome = LocalProofVerifier.verifyForProfile(profile, root, inventory, built);
            checkAudit(outcome, 9);
            assertTrue(outcome.result().passed(), outcome.result()::report);
            assertTrue(Formalization.verify(root, "edition", "session", outcome.inventoryBytes(), outcome.replayBytes()).passed());
            assertFalse(LocalProofVerifier.verifyForProfile(profile, root, inventory, built).result().passed());
        } finally {
            if (previous == null) System.clearProperty(NativeProofReplay.ROOT);
            else System.setProperty(NativeProofReplay.ROOT, previous);
        }
    }

    @Test void preparedCompilationOnlyContinuesOnceForTheSameFrozenSolution() throws Exception {
        var inventory = reviewed(true);
        var source = Files.readString(root.resolve("lean/Solution.lean"));
        var profile = root.resolve("test-profile");
        String previous = System.setProperty(NativeProofReplay.ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var built = AutomaticLeanTrial.prepare(profile, root, source);
            assertTrue(built.result().clean(), built.result()::feedback);
            assertNotNull(built.start);
            var outcome = LocalProofVerifier.verifyForProfile(profile, root, inventory, built);
            checkAudit(outcome, 9);
            assertTrue(outcome.result().passed(), outcome.result()::report);
            assertTrue(ProofExecution.evidence(outcome.inventoryBytes(), outcome.replayBytes()).contains("Trial.trim"));
            // A second use must fail before another command runs.
            var stale = LocalProofVerifier.verifyForProfile(profile, root, inventory, built);
            assertFalse(stale.result().passed());
            assertEquals(0, JSON.readTree(stale.replayBytes()).at("/nativeAudit/commands").size());
            var different = AutomaticLeanTrial.prepare(profile, root, source + "\n-- different\n");
            assertTrue(different.result().clean(), different.result()::feedback);
            var changed = LocalProofVerifier.verifyForProfile(profile, root, inventory, different);
            assertFalse(changed.result().passed());
            assertEquals(0, JSON.readTree(changed.replayBytes()).at("/nativeAudit/commands").size());
        } finally {
            if (previous == null) System.clearProperty(NativeProofReplay.ROOT);
            else System.setProperty(NativeProofReplay.ROOT, previous);
        }
    }

    @Test void failedBuildOrExitZeroPlaceholderCannotStartAReplay() throws Exception {
        var inventory = reviewed(false);
        var source = Files.readString(root.resolve("lean/Solution.lean"));
        var profile = root.resolve("test-profile");
        String previous = System.setProperty(NativeProofReplay.ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var wrong = AutomaticLeanTrial.prepare(profile, root, source);
            var placeholder = AutomaticLeanTrial.prepare(profile, root, HEADER + " := by sorry\n");
            for (var failed : List.of(wrong, placeholder)) {
                assertTrue(failed.result().ran(), failed.result()::feedback);
                assertFalse(failed.result().clean());
                assertNull(failed.start);
                assertTrue(failed.result().feedback().contains("truncated=false"));
                assertThrows(IOException.class, () -> LocalProofVerifier.verifyForProfile(profile, root, inventory, failed));
                assertFalse(failed.result().feedback().contains(root.toString()));
            }
            assertTrue(wrong.result().feedback().contains("exit=1"), wrong.result()::feedback);
            assertTrue(wrong.result().feedback().contains("error"), wrong.result()::feedback);
            assertTrue(placeholder.result().feedback().contains("exit=0"), placeholder.result()::feedback);
            assertTrue(placeholder.result().feedback().contains("sorry"), placeholder.result()::feedback);
            assertEquals(source, Files.readString(root.resolve("lean/Solution.lean")));
        } finally {
            if (previous == null) System.clearProperty(NativeProofReplay.ROOT);
            else System.setProperty(NativeProofReplay.ROOT, previous);
        }
    }

    @Test void generatedAxiomInALocalLemmaFailsFormalVerificationAfterACleanTrial() throws Exception {
        // Lean 4.37.1 generates a private axiom for the native decision. The final equality uses it via bridge.
        var inventory = reviewed("""
                  have bridge : (0 : Nat) = 0 := by decide +native
                  exact (congrArg (fun a => (a + n) + 0) bridge).trans ((Nat.add_zero _).trans (Nat.zero_add n))
                """, "");
        var source = Files.readString(root.resolve("lean/Solution.lean"));
        assertFalse(source.contains("sorry") || source.contains("axiom"));
        var profile = root.resolve("test-profile");
        String previous = System.setProperty(NativeProofReplay.ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try {
            var built = AutomaticLeanTrial.prepare(profile, root, source);
            assertTrue(built.result().clean(), built.result()::feedback);
            assertNotNull(built.start);
            var outcome = LocalProofVerifier.verifyForProfile(profile, root, inventory, built);
            var result = outcome.result();
            assertTrue(result.inventoryVerified(), result::report);
            assertFalse(result.passed(), result::report);
            assertEquals(List.of(StepReport.Check.INVENTORY),
                    result.receipts().stream().map(StepReport.Receipt::check).toList());
            var log = JSON.readTree(outcome.replayBytes()).path("nativeAudit");
            assertTrue(log.path("failure").asText().contains("公理审计"), result::report);
            assertEquals("solution", log.at("/commands/2/name").textValue());
            assertEquals("audit", log.at("/commands/4/name").textValue());
            for (int i : List.of(2, 4)) {
                assertEquals(0, log.at("/commands/" + i + "/exitCode").asInt(-1));
                assertFalse(log.at("/commands/" + i + "/timedOut").asBoolean(true));
            }
            assertThrows(IOException.class, () -> ProofExecution.evidence(outcome.inventoryBytes(), outcome.replayBytes()));
        } finally {
            if (previous == null) System.clearProperty(NativeProofReplay.ROOT);
            else System.setProperty(NativeProofReplay.ROOT, previous);
        }
    }

    @Test void aLateCompilerErrorSurvivesMoreThanHalfAMegabyteOfOrdinaryOutput() throws Exception {
        LeanToolchains.lock(root, "4.37.1");
        String answer = "#check \"" + "x".repeat(540_000) + "\"\n"
                + "theorem Trial.wrong : False := by exact True.intro\n";
        String tools = System.getProperty("laevateinn.test.nativeLean");
        var limited = WindowsVerifier.run(Path.of(tools), NativeLeanCommands.isolatedStart().getLast().argv(),
                Map.of("Solution.lean", answer.getBytes(UTF_8)), "Solution.olean", 120_000, 512 << 10);
        assertTrue(limited.truncated());
        String previous = System.setProperty(NativeProofReplay.ROOT, tools);
        try {
            var trial = AutomaticLeanTrial.prepare(root.resolve("profile"), root, answer);
            assertTrue(trial.result().ran());
            assertFalse(trial.result().clean());
            assertNull(trial.start);
            String message = trial.result().feedback();
            assertTrue(message.contains("truncated=false") && message.contains("Solution.lean:2:"), message);
            assertFalse(message.contains("x".repeat(100)));
        } finally {
            if (previous == null) System.clearProperty(NativeProofReplay.ROOT);
            else System.setProperty(NativeProofReplay.ROOT, previous);
        }
    }

    @Test void unavailableWorkspaceNamesTheFailedOperationWithoutLeakingThePath(@TempDir Path other) throws Exception {
        var inventory = reviewed(true);
        String solution = Files.readString(root.resolve("lean/Solution.lean"));
        Path blocked = Files.createFile(other.resolve("private-workspace"));
        String previous = System.setProperty(NativeProofReplay.ROOT, System.getProperty("laevateinn.test.nativeLean"));
        String temp = System.setProperty("java.io.tmpdir", blocked.toString());
        try {
            var trial = AutomaticLeanTrial.prepare(root.resolve("profile"), root, solution);
            assertFalse(trial.result().ran() || trial.result().clean());
            assertNull(trial.start);
            assertTrue(trial.result().feedback().contains("隔离工作目录"), trial.result()::feedback);
            assertFalse(trial.result().feedback().contains("private-workspace"));
            var outcome = LocalProofVerifier.verify(root, inventory);
            assertFalse(outcome.result().passed());
            assertTrue(outcome.environmentUnavailable());
            var audit = JSON.readTree(outcome.replayBytes()).path("nativeAudit");
            assertEquals(1, audit.path("commands").size());
            assertTrue(audit.at("/commands/0/exitCode").isNull());
            String diagnostic = audit.at("/commands/0/diagnostics").asText();
            assertTrue(diagnostic.contains("隔离工作目录"));
            assertTrue(outcome.result().gaps().stream().anyMatch(gap -> gap.contains(diagnostic)));
            assertFalse(audit.toString().contains("private-workspace") || outcome.result().report().contains(blocked.toString()));
            assertThrows(IOException.class, () -> ProofExecution.evidence(outcome.inventoryBytes(), outcome.replayBytes()));
        } finally {
            System.setProperty("java.io.tmpdir", temp);
            if (previous == null) System.clearProperty(NativeProofReplay.ROOT);
            else System.setProperty(NativeProofReplay.ROOT, previous);
        }
    }

    @Test void wrongLocalEvidenceStopsAtSolutionWithoutAProofReceipt() throws Exception {
        var outcome = verify(false);
        var result = outcome.result();
        assertTrue(result.inventoryVerified(), result::report);
        assertFalse(result.passed());
        assertTrue(result.lean().isEmpty() && result.comparator().isEmpty() && result.both().isEmpty());
        assertEquals(List.of(StepReport.Check.INVENTORY),
                result.receipts().stream().map(StepReport.Receipt::check).toList());
        assertTrue(JSON.readValue(outcome.replayBytes(), Formalization.Replay.class).runs().isEmpty());
        assertTrue(result.gaps().stream().anyMatch(gap -> gap.contains("solution exit=1")
                && gap.contains("Solution.lean:") && gap.contains("error")), result::report);
        assertFalse(result.gaps().stream().anyMatch(gap -> gap.contains(root.toString())));
        checkAudit(outcome, 3);
    }
}
