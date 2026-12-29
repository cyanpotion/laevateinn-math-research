package com.xenoamess.cyan_potion.laevateinn.formalization;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class NativeLeanProcessStepTest {
    private static final Duration LIMIT = Duration.ofSeconds(20);
    private static final String WARNING = "PRIVATE diagnostic α\n";
    private static final String LARGE = "Solution.lean:2:1: error: Type mismatch\n  n / 2\nhas type\n  Nat\n"
            + "but is expected to have type\n  Bool\n";
    private static final String LAST = "Audit.lean:11999:4: error: unsolved goals\n⊢ @List.range_succ n = ys";
    @TempDir Path work;
    private final List<NativeLeanProcess.Step> steps = new ArrayList<>();

    // Only synthetic bytes in a fresh directory. No Lean installation is needed.
    public static final class Child {
        public static void main(String... args) throws Exception {
            switch (args[0]) {
                case "challenge" -> {
                    Files.writeString(Path.of("Challenge.olean"), "PRIVATE question".repeat(9000));
                    System.err.write(WARNING.getBytes(UTF_8));
                }
                case "solution" -> Files.write(Path.of("Solution.olean"), new byte[]{0, (byte) 0xff, 2});
                case "export" -> System.out.write("PRIVATE export".getBytes(UTF_8));
                case "diagnostic" -> {
                    String error = Path.of("Audit.lean").toAbsolutePath() + ":2:4: error: Tactic failed\n"
                            + "  2 + 2\n  /opt/local/private.lean\n  token=synthetic\n⊢ 2 + 2 = 5\n"
                            + "'Trial.sum' depends on axioms: [sorryAx]\n";
                    System.out.write(error.getBytes(UTF_8));
                    System.err.write("Solution.lean:3:1: error: Type mismatch\n".getBytes(UTF_8));
                    System.exit(1);
                }
                case "longFailure" -> {
                    System.out.write((LARGE.repeat(6000) + LAST + "\n").getBytes(UTF_8));
                    System.err.write((LARGE.repeat(6000) + "Solution.lean:12000:0: error: final\n").getBytes(UTF_8));
                    System.exit(1);
                }
                case "longSuccess" -> {
                    Files.writeString(Path.of("Solution.olean"), "checked");
                    System.out.write("Solution.lean:2:4: warning: unused variable n\n".repeat(12_000).getBytes(UTF_8));
                }
                case "placeholder" -> {
                    Files.writeString(Path.of("Challenge.olean"), "question");
                    Files.writeString(Path.of("Solution.olean"), "answer");
                    System.out.println("Challenge.lean:1:8: warning: declaration uses `sorry`");
                }
                case "admission" -> System.err.println("Audit.lean:4:0: warning: declaration uses 'admit'");
                case "axiom" -> System.out.println("'Trial.sum' depends on axioms: [sorryAx]");
                case "many" -> {
                    var report = new StringBuilder();
                    for (int i = 0; i < 20_001; i++)
                        report.append("'Example.term").append(i).append("' does not depend on any axioms\n");
                    System.out.write(report.toString().getBytes(UTF_8));
                }
                case "fail" -> {
                    System.err.write(WARNING.getBytes(UTF_8));
                    System.exit(19);
                }
                case "wait" -> {
                    System.out.write((LAST + "\n").getBytes(UTF_8));
                    System.out.flush();
                    System.err.write(WARNING.getBytes(UTF_8));
                    System.err.flush();
                    Files.writeString(Path.of("waiting"), Long.toString(ProcessHandle.current().pid()));
                    Thread.sleep(30_000);
                }
                case "missing" -> { }
                default -> throw new AssertionError();
            }
        }
    }

    private ProofSandbox.Observation exercise(String name, String mode, Duration limit) throws Exception {
        return exercise(name, mode, limit, List.of());
    }

    private ProofSandbox.Observation exercise(String name, String mode, Duration limit, List<String> targets)
            throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin", File.separatorChar == '\\' ? "java.exe" : "java");
        Path classes = Path.of(Child.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var command = List.of(java.toString(), "-XX:ActiveProcessorCount=2", "-Djava.io.tmpdir=" + work,
                "-Duser.home=" + work, "-cp", classes.toString(), Child.class.getName(), mode);
        var action = new NativeLeanCommands.Invocation(name, command, mode.equals("export") ? "Solution.ndjson" : "");
        return NativeLeanProcess.runStep(action, work, NativeLeanProcess.environment(work.resolve("tools"), work),
                limit, steps, targets);
    }

    @Test void eachCommandRecordsOnlyItsOwnArtifactAndErrorDigest() throws Exception {
        assertEquals("", exercise("challenge", "challenge", LIMIT).output());
        assertTrue(exercise("solution", "solution", LIMIT).ok());
        var export = exercise("exportSolution", "export", LIMIT);
        assertEquals("sha256:" + sha256("PRIVATE export".getBytes(UTF_8)), export.output());
        assertEquals(List.of("challenge", "solution", "exportSolution"),
                steps.stream().map(NativeLeanProcess.Step::name).toList());
        assertEquals(sha256(Files.readAllBytes(work.resolve("Challenge.olean"))), steps.get(0).oleanSha256());
        assertEquals(sha256(Files.readAllBytes(work.resolve("Solution.olean"))), steps.get(1).oleanSha256());
        assertEquals("", steps.get(2).oleanSha256());
        assertEquals(sha256(WARNING.getBytes(UTF_8)), steps.get(0).stderrSha256());
        assertEquals("", steps.get(1).stderrSha256());
        assertEquals("", steps.get(2).stderrSha256());
        for (var step : steps) {
            assertTrue(step.elapsedMillis() > 0);
            assertTrue(step.diagnostics().isEmpty());
            assertEquals(0, step.exitCode());
            assertFalse(step.timedOut());
            assertFalse(step.toString().contains("PRIVATE") || step.toString().contains(work.toString()));
        }
    }

    @Test void failuresKeepCompilerLocationsFromBothPipesWithoutAuditRowsOrLocalData() throws Exception {
        assertThrows(IOException.class, () -> exercise("audit", "diagnostic", LIMIT));
        var step = steps.getFirst();
        assertEquals(1, step.exitCode());
        assertEquals("Audit.lean:2:4: error: Tactic failed\n  2 + 2\n⊢ 2 + 2 = 5\n"
                + "Solution.lean:3:1: error: Type mismatch", step.diagnostics());
        assertFalse(step.toString().contains("Tactic failed"));
        assertEquals(step, Formalization.JSON.readValue(Formalization.JSON.writeValueAsBytes(step), NativeLeanProcess.Step.class));
        assertEquals("", new NativeLeanProcess.Step("audit", 1, 1, false, "", "").diagnostics());
    }

    @Test void longCompilerErrorsSurviveBothPipesAndTheArchivedReceipt() throws Exception {
        assertThrows(IOException.class, () -> exercise("solution", "longFailure", LIMIT));
        var step = steps.getFirst();
        String err = LARGE.repeat(6000) + "Solution.lean:12000:0: error: final\n";
        String expected = LARGE.repeat(6000) + LAST + "\n" + err.stripTrailing();
        assertTrue(err.length() > 512 * 1024);
        assertEquals(1, step.exitCode());
        assertEquals(sha256(err.getBytes(UTF_8)), step.stderrSha256());
        assertEquals(expected.length(), step.diagnostics().length());
        assertEquals(expected, AutomaticLeanTrial.shareableDiagnostics(step));
        assertEquals(step, Formalization.JSON.readValue(Formalization.JSON.writeValueAsBytes(step), NativeLeanProcess.Step.class));
    }

    @Test void placeholdersAreRefusedEvenAtExitZeroExceptInTheChallenge() throws Exception {
        assertTrue(exercise("challenge", "placeholder", LIMIT).ok());
        assertThrows(IOException.class, () -> exercise("solution", "placeholder", LIMIT));
        assertTrue(steps.getLast().diagnostics().contains("sorry"));
        assertThrows(IOException.class, () -> exercise("audit", "admission", LIMIT));
        assertTrue(steps.getLast().diagnostics().contains("admit"));
        assertThrows(IOException.class, () -> exercise("challenge", "admission", LIMIT));
        assertThrows(IOException.class, () -> exercise("audit", "axiom", LIMIT));
        assertEquals("", steps.getLast().diagnostics());
        assertTrue(steps.stream().allMatch(step -> step.exitCode() == 0));
        assertTrue(steps.subList(1, steps.size()).stream().allMatch(step -> step.oleanSha256().isEmpty()));
    }

    @Test void machinePathsAndCredentialsAreNotPartOfADiagnostic() {
        String text = "Z:\\sensitive\\project\\Solution.lean:10:3: error: file C:\\scratch\\one.lean\n"
                + "  api_key=synthetic\n  bearer fake\n  /opt/other\n  user@example.test\n"
                + "  access_token: hidden\n  login: somebody\n"
                + "./Audit.lean:9:1: error(lean.unknownIdentifier): Unknown identifier\n";
        assertEquals("Solution.lean:10:3: error:\nAudit.lean:9:1: error(lean.unknownIdentifier): Unknown identifier",
                NativeLeanProcess.filterDiagnostics(text));
    }

    @Test void largeObservationsMustStillHaveTheirMatchingTargetsAndArtifacts() throws Exception {
        var clean = exercise("solution", "longSuccess", LIMIT);
        assertTrue(clean.ok() && clean.output().length() > 512 * 1024);
        assertEquals(12_000, clean.output().lines().count());
        Files.delete(work.resolve("Solution.olean"));
        var names = IntStream.range(0, 20_001).mapToObj(i -> "Example.term" + i).toList();
        assertThrows(IOException.class, () -> exercise("audit", "many", LIMIT));
        assertThrows(IOException.class, () -> exercise("solution", "many", LIMIT, names));
        var audit = exercise("audit", "many", LIMIT, names);
        assertTrue(audit.output().length() > 512 * 1024);
        assertEquals(names.size(), audit.output().lines().count());
        assertTrue(audit.output().endsWith("'Example.term20000' does not depend on any axioms\n"));
        assertTrue(steps.getLast().diagnostics().isEmpty());
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    void aRealTypeMismatchKeepsItsLocationAndTheActualDivisionTerm() throws Exception {
        Path tools = Path.of(System.getProperty("laevateinn.test.nativeLean"));
        String compiler = tools.resolve("bin").resolve(File.separatorChar == '\\' ? "lean.exe" : "lean").toString();
        Files.writeString(work.resolve("Solution.lean"), """
                import Init
                theorem trial (n : Nat) : False := by exact (n / 2 : Nat)
                theorem next (n : Nat) : n = 1 := by rw [Nat.add_comm]
                """);
        var build = new NativeLeanCommands.Invocation("solution", List.of(compiler, "Solution.lean"), "");
        assertThrows(IOException.class, () -> NativeLeanProcess.runStep(build, work,
                NativeLeanProcess.environment(tools, work), LIMIT, steps));
        var step = steps.getFirst();
        assertEquals(1, step.exitCode());
        String message = AutomaticLeanTrial.shareableDiagnostics(step);
        assertTrue(message.startsWith("Solution.lean:2:") && message.contains("n / 2")
                && message.contains("Nat") && message.contains("False"), message);
        assertTrue(message.contains("in the target expression") && message.contains("n : Nat")
                && message.contains("⊢ n = 1"), message);
        assertFalse(message.contains(work.toString()));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    void exitZeroAndAnImportedProofWithoutWarningsDoNotHideTransitiveSorry() throws Exception {
        var tools = Path.of(System.getProperty("laevateinn.test.nativeLean"));
        var lean = tools.resolve("bin").resolve(File.separatorChar == '\\' ? "lean.exe" : "lean").toString();
        var environment = NativeLeanProcess.environment(tools, work);
        Files.writeString(work.resolve("Solution.lean"), """
                import Init
                theorem directHole : 0 = 0 := by sorry
                theorem bridge : True := by sorry
                theorem indirectHole : True := by exact bridge
                theorem checked : 0 = 0 := by rfl
                """);
        var build = new NativeLeanCommands.Invocation("solution",
                List.of(lean, "-o", "Solution.olean", "Solution.lean"), "");
        assertThrows(IOException.class, () -> NativeLeanProcess.runStep(build, work, environment, LIMIT, steps, List.of()));
        assertEquals(0, steps.getFirst().exitCode());
        assertTrue(steps.getFirst().diagnostics().contains("sorry"));
        assertTrue(steps.getFirst().oleanSha256().isEmpty());
        // Deliberately keep this rejected test artifact to exercise the fallback independently.
        // The second process sees neither the original console nor its warning lines.
        for (String name : List.of("directHole", "indirectHole", "checked")) {
            Files.writeString(work.resolve("Audit.lean"), "import Solution\n#print axioms " + name + "\n");
            var audit = new ProcessBuilder(lean, "Audit.lean").directory(work.toFile());
            audit.environment().clear();
            audit.environment().putAll(environment);
            var result = NativeLeanProcess.collect(audit.start(), null, LIMIT);
            assertTrue(result.ok());
            assertFalse(result.output().contains("warning"));
            var inventory = new Formalization.Inventory("v1", "local", "", java.util.Map.of(), true, List.of(),
                    List.of(new Formalization.Claim("C1", name, "", true)));
            if (name.equals("checked")) {
                assertTrue(LocalProofVerifier.audited(inventory, result).getFirst().axioms().isEmpty());
            } else {
                assertTrue(result.output().contains("sorryAx"));
                assertThrows(IOException.class, () -> LocalProofVerifier.audited(inventory, result));
            }
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    void realAxiomReportsAboveTheOrdinaryPipeLimitReachTheVerifier() throws Exception {
        Path tools = Path.of(System.getProperty("laevateinn.test.nativeLean"));
        String compiler = tools.resolve("bin").resolve(File.separatorChar == '\\' ? "lean.exe" : "lean").toString();
        var names = IntStream.rangeClosed(1, 10_001).mapToObj(i -> "Example.identityForAudit" + i).toList();
        var input = new StringBuilder();
        for (String name : names) input.append("theorem ").append(name).append(" (n : Nat) : n = n := by rfl\n");
        for (String name : names) input.append("#print axioms ").append(name).append('\n');
        Files.writeString(work.resolve("Audit.lean"), input);
        var action = new NativeLeanCommands.Invocation("audit", List.of(compiler, "Audit.lean"), "");
        var audit = NativeLeanProcess.runStep(action, work, NativeLeanProcess.environment(tools, work),
                ProofSandbox.NO_DEADLINE, steps, names);
        assertTrue(audit.output().length() > 512 * 1024);
        var claims = names.stream().map(n -> new Formalization.Claim(n, n, "", true)).toList();
        var inventory = new Formalization.Inventory("v1", "local", "", java.util.Map.of(), true, List.of(), claims);
        assertEquals(names.size(), LocalProofVerifier.audited(inventory, audit).size());
    }

    @Test void unboundedReplayReapsAnInterruptedToolAndKeepsTheAttemptWithoutCallingItATimeout() throws Exception {
        var task = new FutureTask<>(() -> exercise("audit", "wait", ProofSandbox.NO_DEADLINE));
        var worker = Thread.startVirtualThread(task);
        try {
            var marker = work.resolve("waiting");
            long start = System.nanoTime();
            while (!Files.exists(marker) || Files.size(marker) == 0) {
                if (task.isDone() || System.nanoTime() - start > TimeUnit.SECONDS.toNanos(10)) fail("tool did not start");
                Thread.sleep(10);
            }
            var child = ProcessHandle.of(Long.parseLong(Files.readString(marker))).orElseThrow();
            worker.interrupt();
            var failure = assertThrows(ExecutionException.class, () -> task.get(5, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, failure.getCause());
            child.onExit().get(5, TimeUnit.SECONDS);
            assertFalse(child.isAlive());
            assertEquals(1, steps.size());
            var step = steps.getFirst();
            assertEquals("audit", step.name());
            assertFalse(step.timedOut());
            assertNull(step.exitCode());
            assertTrue(step.elapsedMillis() > 0);
        } finally {
            worker.interrupt();
        }
    }

    @Test void failureRecordsTheActualExitWithoutInventingAnArtifactOrAForcedExitCode() throws Exception {
        assertThrows(IOException.class, () -> exercise("audit", "fail", LIMIT));
        assertThrows(IOException.class, () -> exercise("challenge", "missing", LIMIT));
        assertThrows(IOException.class, () -> exercise("replay", "wait", Duration.ofSeconds(3)));
        assertEquals(3, steps.size());
        assertEquals(19, steps.get(0).exitCode());
        assertTrue(steps.get(0).diagnostics().contains("命令异常退出"));
        assertFalse(steps.get(0).diagnostics().contains("PRIVATE"));
        assertEquals(sha256(WARNING.getBytes(UTF_8)), steps.get(0).stderrSha256());
        assertFalse(steps.get(0).timedOut());
        assertEquals(0, steps.get(1).exitCode());
        assertFalse(steps.get(1).timedOut());
        assertNull(steps.get(2).exitCode());
        assertTrue(steps.get(2).timedOut());
        assertTrue(steps.get(2).elapsedMillis() >= 3000);
        assertEquals(sha256(WARNING.getBytes(UTF_8)), steps.get(2).stderrSha256());
        assertEquals(LAST, steps.get(2).diagnostics());
        assertTrue(steps.stream().allMatch(step -> step.oleanSha256().isEmpty()));
        assertFalse(steps.toString().contains("PRIVATE"));
    }

    @Test void aFailedLaunchStillIdentifiesTheAttemptWithoutPublishingThePath() {
        var missing = new NativeLeanCommands.Invocation("leanVersion", List.of(work.resolve("PRIVATE").toString()), "");
        assertThrows(IOException.class, () -> NativeLeanProcess.runStep(missing, work,
                NativeLeanProcess.environment(work.resolve("tools"), work), LIMIT, steps));
        assertEquals(1, steps.size());
        var step = steps.getFirst();
        assertEquals("leanVersion", step.name());
        assertTrue(step.diagnostics().contains("未能启动本机命令"));
        assertFalse(step.diagnostics().contains(work.toString()));
        assertNull(step.exitCode());
        assertFalse(step.timedOut());
        assertFalse(step.toString().contains("PRIVATE") || step.toString().contains(work.toString()));
    }
}
