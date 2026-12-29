package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class NativeLeanProcessTest {
    @TempDir Path home;
    private static final Duration LIMIT = Duration.ofSeconds(20);

    // Child processes run only this test class with an explicit JDK path and an empty profile.
    public static final class Child {
        public static void main(String... args) throws Exception {
            switch (args[0]) {
                case "output" -> {
                    System.err.write("separate stderr".getBytes(UTF_8));
                    System.out.write("result α\n".getBytes(UTF_8));
                }
                case "invalid" -> System.out.write(new byte[]{(byte) 0xff});
                case "largeExport" -> {
                    byte[] block = "{\"n\":1}\n".repeat(8192).getBytes(UTF_8);
                    for (int i = 0; i < 2048; i++) System.out.write(block);
                    System.out.write("{\"n\":2}\n".getBytes(UTF_8));
                }
                case "empty" -> { }
                case "trialExit" -> System.exit(1);
                case "fail" -> {
                    System.err.println("PRIVATE");
                    System.exit(2);
                }
                case "excess" -> System.out.write(new byte[512 * 1024 + 1]);
                case "warnings" -> System.err.write(new byte[512 * 1024 + 1]);
                case "wait" -> Thread.sleep(30_000);
                default -> throw new AssertionError();
            }
        }
    }

    private Process child(String mode) throws Exception {
        String executable = File.separatorChar == '\\' ? "java.exe" : "java";
        Path java = Path.of(System.getProperty("java.home"), "bin", executable);
        var classes = Path.of(Child.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path scratch = Files.createTempDirectory(home, "child-");
        var builder = new ProcessBuilder(java.toString(), "-Djava.io.tmpdir=" + scratch,
                "-Duser.home=" + scratch, "-cp", classes.toString(), Child.class.getName(), mode);
        builder.directory(scratch.toFile());
        var env = builder.environment();
        env.clear();
        if (File.separatorChar == '\\') env.put("SystemRoot", System.getenv("SystemRoot"));
        for (String name : List.of("TMP", "TEMP", "TMPDIR", "HOME", "USERPROFILE")) env.put(name, scratch.toString());
        return builder.start();
    }

    @Test void separatePipesAndFreshExportsHaveExactByteDigests() throws Exception {
        var observation = NativeLeanProcess.collect(child("output"), null, LIMIT);
        assertTrue(observation.ok());
        assertEquals("result α\n", observation.output());
        Path output = home.resolve("Challenge.ndjson");
        var export = NativeLeanProcess.collect(child("output"), output, LIMIT);
        assertTrue(export.ok());
        assertEquals("result α\n", Files.readString(output));
        assertEquals("sha256:" + sha256(Files.readAllBytes(output)), export.output());
        assertThrows(IOException.class, () -> NativeLeanProcess.collect(child("invalid"), output, LIMIT));
        assertEquals("result α\n", Files.readString(output));
        assertThrows(IOException.class, () -> NativeLeanProcess.collect(child("empty"), home.resolve("Solution.ndjson"), LIMIT));
    }

    @Test void streamedExportHashesTheLastRecordBeyondTheOldLimit() throws Exception {
        Path output = home.resolve("Solution.ndjson");
        var actual = NativeLeanProcess.collect(child("largeExport"), output, LIMIT);
        assertTrue(actual.ok());
        assertEquals((128L << 20) + 8, Files.size(output));
        var expected = MessageDigest.getInstance("SHA-256");
        byte[] block = "{\"n\":1}\n".repeat(8192).getBytes(UTF_8);
        for (int i = 0; i < 2048; i++) expected.update(block);
        String digest = HexFormat.of().formatHex(expected.digest("{\"n\":2}\n".getBytes(UTF_8)));
        assertEquals("sha256:" + digest, actual.output());
        try (var input = Files.newInputStream(output)) {
            for (int n; (n = input.read(block)) != -1;) expected.update(block, 0, n);
        }
        assertEquals(digest, HexFormat.of().formatHex(expected.digest()));
    }

    @Test void failuresAndIncompleteOrExcessiveOutputDoNotReturnObservations() throws Exception {
        for (String mode : List.of("trialExit", "fail", "invalid", "excess", "warnings")) {
            var process = child(mode);
            var failure = assertThrows(IOException.class, () -> NativeLeanProcess.collect(process, null, LIMIT), mode);
            assertFalse(failure.toString().contains("PRIVATE"));
            assertFalse(process.isAlive());
        }
    }

    @Test void timedOutAndCancelledProcessesAreReaped() throws Exception {
        Process timed = child("wait");
        assertThrows(IOException.class, () -> NativeLeanProcess.collect(timed, null, Duration.ofMillis(90)));
        assertTrue(timed.waitFor(2, TimeUnit.SECONDS));
        Process cancelled = child("wait");
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, () -> NativeLeanProcess.collect(cancelled, null, LIMIT));
        } finally {
            Thread.interrupted();
        }
        assertTrue(cancelled.waitFor(2, TimeUnit.SECONDS));
    }

    @Test void homeAndSearchPathsAreExplicitAndNeverContainThePaperOrRelativeEntries() throws Exception {
        Path work = Files.createTempDirectory(home, "work-");
        Path tools = home.resolve("tools with spaces");
        var env = NativeLeanProcess.environment(tools, work);
        assertEquals(work + File.pathSeparator + tools.resolve("lib/lean"), env.get("LEAN_PATH"));
        for (String name : List.of("HOME", "USERPROFILE", "TEMP", "TMP", "TMPDIR")) {
            assertEquals(work.toString(), env.get(name));
        }
        assertFalse(env.containsKey("GIT_DIR"));
        assertFalse(env.containsKey("ELAN_HOME"));
        assertFalse(env.containsKey("JAVA_TOOL_OPTIONS"));
        var paths = env.get("PATH").split(Pattern.quote(File.pathSeparator), -1);
        assertEquals(tools.resolve("bin").toString(), paths[0]);
        for (int i = 1; i < paths.length; i++) {
            Path dir = Path.of(paths[i]);
            assertTrue(dir.isAbsolute());
            assertFalse(dir.startsWith(home));
        }
    }

    @Test @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void missingToolsLeaveNoWorkspaceAndNoPathOrTheoremInDiagnostics() throws Exception {
        Path temp = Files.createDirectory(home.resolve("PRIVATE scratch"));
        Path root = Files.createDirectory(home.resolve("PRIVATE paper"));
        NativeProofInputs inputs = arithmetic(root);
        String previous = System.setProperty("java.io.tmpdir", temp.toString());
        try {
            var error = assertThrows(LocalProofVerifier.Diagnostic.class,
                    () -> NativeLeanProcess.run(home.resolve("PRIVATE missing"), inputs));
            assertTrue(error.getMessage().contains("leanVersion"));
            assertFalse(error.getMessage().contains("PRIVATE"));
            assertFalse(error.getMessage().contains("trial"));
            assertNull(error.getCause());
            assertEquals(0, error.getSuppressed().length);
            try (var entries = Files.list(temp)) {
                assertEquals(0, entries.count());
            }
            assertFalse(Files.exists(root.resolve("Challenge.lean")));
            assertFalse(Files.exists(root.resolve("lean/Solution.olean")));
        } finally {
            System.setProperty("java.io.tmpdir", previous);
        }
    }

    private static NativeProofInputs arithmetic(Path root) throws IOException {
        String statement = ": (2 + 2 : Nat) = 4";
        var rows = Formalization.JSON.createArrayNode();
        rows.addObject().put("target", "trial").put("statement", statement).put("proof", "rfl");
        var draft = ProofDraft.assemble(List.of("trial"), rows);
        LeanToolchains.lock(root, "4.35.0");
        for (var file : draft.files().entrySet()) Files.write(root.resolve(file.getKey()), file.getValue());
        var claim = new Formalization.Claim("trial", "trial", sha256(("theorem trial " + statement).getBytes(UTF_8)), true);
        var inventory = new Formalization.Inventory("r1", "test", "", Map.of(), true, List.of(), List.of(claim));
        return NativeProofInputs.freeze(ProofSource.freeze(new ProofInputs(root), inventory));
    }
}
