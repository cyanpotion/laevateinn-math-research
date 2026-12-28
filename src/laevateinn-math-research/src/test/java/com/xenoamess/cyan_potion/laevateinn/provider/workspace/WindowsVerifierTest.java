package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.provider.workspace.WindowsVerifier.fingerprints;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class WindowsVerifierTest {
    private static final List<String> COMPILE = List.of("lean.exe", "-o", "Solution.olean", "Solution.lean");
    private static final List<String> COMPARE = List.of("lake.exe", "comparator", "--json",
            "--challenge-from-export", "Challenge.ndjson", "--solution-from-export", "Solution.ndjson",
            "--inadvisably-no-sandbox");
    private static final List<String> VERSION = List.of("lean.exe", "--version");

    @Test void stageOnlyTheFilesForThisStepAndDetachTheBytes() throws Exception {
        byte[] data = {1};
        var inputs = Map.of("Solution.lean", data);
        var hashes = fingerprints(COMPILE, inputs, "Solution.olean");
        var result = new WindowsVerifier.Result(0, "private output", false, false, data, "private stderr");
        data[0] = 2;
        result.artifact()[0] = 3;
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(new byte[]{1}), hashes.get("Solution.lean"));
        assertArrayEquals(new byte[]{1}, result.artifact());
        assertEquals("private stderr", result.stderr());
        assertFalse(result.toString().contains("private"));

        assertTrue(fingerprints(VERSION, Map.of(), "").isEmpty());
        assertThrows(IOException.class, () -> fingerprints(VERSION, inputs, ""));
        assertThrows(IOException.class, () -> fingerprints(COMPILE, Map.of(), "Solution.olean"));
        assertThrows(IOException.class, () -> fingerprints(COMPILE, inputs, "Challenge.olean"));
        assertThrows(IOException.class, () -> fingerprints(COMPILE, inputs, "../Solution.olean"));
        assertThrows(IOException.class, () -> fingerprints(COMPILE, Map.of("Solution.lean", new byte[0]), ""));
        for (String other : List.of("solution.lean", "../Solution.lean", "tools/bin/lean.exe", "Solution.olean",
                "Solution.lean:stream", "Challenge.lean", "Audit.lean", "comparator.json")) {
            assertThrows(IOException.class, () -> fingerprints(COMPILE, Map.of(other, data), ""));
            assertThrows(IOException.class, () -> fingerprints(COMPILE, Map.of(other, data, "Solution.lean", data), ""));
        }
        var export = List.of("leanexport.exe", "Solution", "--", "Example.identity");
        var module = Map.of("Solution.olean", data);
        assertEquals(module.keySet(), fingerprints(export, module, "").keySet());
        assertThrows(IOException.class, () -> fingerprints(export, module, "Solution.olean"));
        assertThrows(IOException.class, () -> fingerprints(export, inputs, ""));
        var replay = List.of("leanchecker.exe", "--silent", "--from-export", "Solution.ndjson");
        var files = Map.of("Solution.ndjson", data, "Challenge.ndjson", data, "comparator.json", data);
        assertEquals(files.keySet(), fingerprints(COMPARE, files, "").keySet());
        assertThrows(IOException.class, () -> fingerprints(replay, files, ""));
        assertThrows(IOException.class, () -> fingerprints(COMPARE, Map.of("Solution.ndjson", data), ""));
    }

    @Test void largeUserInputsUseTheirActualLengthsWithoutAClaimOrSourceQuota() throws Exception {
        byte[] source = new byte[(8 << 20) + 1];
        source[source.length - 1] = 1;
        byte[] expected = MessageDigest.getInstance("SHA-256").digest(source);
        assertArrayEquals(expected, fingerprints(COMPILE, Map.of("Solution.lean", source), "").get("Solution.lean"));
        var audit = List.of("lean.exe", "Audit.lean");
        assertArrayEquals(expected, fingerprints(audit, Map.of("Audit.lean", source), "").get("Audit.lean"));
        var compare = Map.of("Solution.ndjson", new byte[]{1}, "Challenge.ndjson", new byte[]{1},
                "comparator.json", source);
        assertArrayEquals(expected, fingerprints(COMPARE, compare, "").get("comparator.json"));
    }

    @Test void interruptedRequestDoesNotStartAProcess(@TempDir Path root) {
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class,
                    () -> WindowsVerifier.run(root, VERSION, Map.of(), "", 1000, 1024));
        } finally {
            Thread.interrupted();
        }
    }

    @Test @EnabledOnOs(OS.WINDOWS) @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void failedSetupExposesNoPathAndReclaimsItsWorkspace(@TempDir Path root) throws Exception {
        String previous = System.setProperty("java.io.tmpdir", root.toString());
        try {
            var error = assertThrows(IOException.class,
                    () -> WindowsVerifier.run(root.resolve("private-toolchain"), VERSION, Map.of(), "", 1000, 1024));
            assertNull(error.getCause());
            assertFalse(error.getMessage().contains("private-toolchain"));
            try (var files = Files.list(root)) { assertEquals(0, files.count()); }
        } finally {
            System.setProperty("java.io.tmpdir", previous);
        }
    }

    @Test @EnabledOnOs(OS.WINDOWS) @ResourceLock(Resources.SYSTEM_PROPERTIES)
    @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    void missingExportKeepsTheDiagnosticSeparateFromThePartialJson(@TempDir Path root) throws Exception {
        String previous = System.setProperty("java.io.tmpdir", root.toString());
        try {
            var tools = Path.of(System.getProperty("laevateinn.test.nativeLean"));
            var source = "theorem Trial.identity (n : Nat) : n = n := by rfl\n".getBytes(UTF_8);
            var compiled = WindowsVerifier.run(tools, COMPILE, Map.of("Solution.lean", source),
                    "Solution.olean", 30000, 4096);
            assertEquals(0, compiled.exitCode());
            assertFalse(compiled.timedOut() || compiled.truncated());
            assertTrue(compiled.artifact().length > 0);
            try (var files = Files.list(root)) { assertEquals(0, files.count()); }

            // leanexport 4.37.1 can produce a zero status and metadata even for a missing declaration.
            var command = List.of("leanexport.exe", "Solution", "--", "Trial.missing");
            var exported = WindowsVerifier.run(tools, command, Map.of("Solution.olean", compiled.artifact()),
                    "", 30000, 1 << 20);
            assertEquals(0, exported.exitCode());
            assertFalse(exported.timedOut() || exported.truncated());
            assertFalse(exported.output().isBlank());
            assertFalse(exported.output().contains("PANIC"));
            assertTrue(exported.stderr().contains("PANIC"));
            assertEquals(0, exported.artifact().length);
            try (var files = Files.list(root)) { assertEquals(0, files.count()); }
        } finally {
            System.setProperty("java.io.tmpdir", previous);
        }
    }

    @Test @EnabledOnOs(OS.WINDOWS) @ResourceLock(Resources.SYSTEM_PROPERTIES)
    @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    void realCompilationErrorReturnsNoArtifactAndReclaimsTheWorkspace(@TempDir Path root) throws Exception {
        String previous = System.setProperty("java.io.tmpdir", root.toString());
        try {
            var source = "theorem Trial.bad : (2 : Nat) = 3 := by rfl\n".getBytes(UTF_8);
            var result = WindowsVerifier.run(Path.of(System.getProperty("laevateinn.test.nativeLean")),
                    COMPILE, Map.of("Solution.lean", source), "Solution.olean", 30000, 4096);
            assertEquals(1, result.exitCode());
            assertFalse(result.timedOut());
            assertFalse(result.truncated());
            assertTrue(result.output().contains("rfl"));
            assertEquals(0, result.artifact().length);
            try (var files = Files.list(root)) { assertEquals(0, files.count()); }
        } finally {
            System.setProperty("java.io.tmpdir", previous);
        }
    }
}
