package com.xenoamess.cyan_potion.laevateinn.formalization;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class NativeLeanProcessStepTest {
    private static final Duration LIMIT = Duration.ofSeconds(20);
    private static final String WARNING = "PRIVATE diagnostic α\n";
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
                case "fail" -> {
                    System.err.write(WARNING.getBytes(UTF_8));
                    System.exit(19);
                }
                case "wait" -> {
                    System.err.write(WARNING.getBytes(UTF_8));
                    System.err.flush();
                    Thread.sleep(30_000);
                }
                case "missing" -> { }
                default -> throw new AssertionError();
            }
        }
    }

    private ProofSandbox.Observation exercise(String name, String mode, Duration limit) throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin", File.separatorChar == '\\' ? "java.exe" : "java");
        Path classes = Path.of(Child.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var command = List.of(java.toString(), "-XX:ActiveProcessorCount=2", "-Djava.io.tmpdir=" + work,
                "-Duser.home=" + work, "-cp", classes.toString(), Child.class.getName(), mode);
        var action = new NativeLeanCommands.Invocation(name, command, mode.equals("export") ? "Solution.ndjson" : "");
        return NativeLeanProcess.runStep(action, work, NativeLeanProcess.environment(work.resolve("tools"), work),
                limit, steps);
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
            assertEquals(0, step.exitCode());
            assertFalse(step.timedOut());
            assertFalse(step.toString().contains("PRIVATE") || step.toString().contains(work.toString()));
        }
    }

    @Test void failureRecordsTheActualExitWithoutInventingAnArtifactOrAForcedExitCode() throws Exception {
        assertThrows(IOException.class, () -> exercise("audit", "fail", LIMIT));
        assertThrows(IOException.class, () -> exercise("challenge", "missing", LIMIT));
        assertThrows(IOException.class, () -> exercise("replay", "wait", Duration.ofSeconds(3)));
        assertEquals(3, steps.size());
        assertEquals(19, steps.get(0).exitCode());
        assertEquals(sha256(WARNING.getBytes(UTF_8)), steps.get(0).stderrSha256());
        assertFalse(steps.get(0).timedOut());
        assertEquals(0, steps.get(1).exitCode());
        assertFalse(steps.get(1).timedOut());
        assertNull(steps.get(2).exitCode());
        assertTrue(steps.get(2).timedOut());
        assertTrue(steps.get(2).elapsedMillis() >= 3000);
        assertEquals(sha256(WARNING.getBytes(UTF_8)), steps.get(2).stderrSha256());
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
        assertNull(step.exitCode());
        assertFalse(step.timedOut());
        assertFalse(step.toString().contains("PRIVATE") || step.toString().contains(work.toString()));
    }
}
