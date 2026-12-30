package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.provider.workspace.LeanWorkspaceKit.Verifier;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.laevateinn.provider.workspace.WindowsVerifier.prepare;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class WindowsVerifierTest {
    private static final List<String> COMPILE = List.of("lean.exe", "-o", "Solution.olean", "Solution.lean");
    private static final List<String> AUDIT = List.of("lean.exe", "Audit.lean");
    private static final List<String> COMPARE = List.of("lake.exe", "comparator", "--json",
            "--challenge-from-export", "Challenge.ndjson", "--solution-from-export", "Solution.ndjson",
            "--inadvisably-no-sandbox");
    private static final List<String> VERSION = List.of("lean.exe", "--version");

    private static Map<String, byte[]> fingerprints(List<String> command, Map<String, byte[]> files, String artifact)
            throws IOException {
        return prepare(command, files, artifact).hashes();
    }

    @Test void onlyExactInputFreeVersionCommandsGetVersionKits() throws Exception {
        var lake = List.of("lake.exe", "--version");
        assertEquals(Verifier.LEAN_VERSION, prepare(VERSION, Map.of(), "").kit());
        assertEquals(Verifier.LAKE_VERSION, prepare(lake, Map.of(), "").kit());
        for (var command : List.of(VERSION, lake)) {
            assertThrows(IOException.class, () -> prepare(command, Map.of("Audit.lean", new byte[]{1}), ""));
            assertThrows(IOException.class, () -> prepare(command, Map.of(), "Solution.olean"));
            String program = command.getFirst();
            assertThrows(IOException.class, () -> prepare(List.of(program, "--version", "extra"), Map.of(), ""));
            assertThrows(IOException.class, () -> prepare(List.of(program, "--version "), Map.of(), ""));
            assertThrows(IOException.class, () -> prepare(List.of("bin/" + program, "--version"), Map.of(), ""));
        }
        assertThrows(IOException.class, () -> prepare(List.of("leanchecker.exe", "--version"), Map.of(), ""));
    }

    @Test void onlyTheExactKernelReplayReadsAnExportWithoutModules() throws Exception {
        var command = List.of("leanchecker.exe", "--silent", "--from-export", "Solution.ndjson");
        var files = Map.of("Solution.ndjson", new byte[]{1});
        assertEquals(Verifier.REPLAY, prepare(command, files, "").kit());
        assertThrows(IOException.class, () -> prepare(command, files, "Solution.olean"));
        assertThrows(IOException.class, () -> prepare(command, Map.of("Challenge.ndjson", new byte[]{1}), ""));
        for (var bad : List.of(command.subList(0, 2),
                List.of("leanchecker.exe", "--silent", "--from-export", "Challenge.ndjson"),
                List.of("leanchecker.exe", "--silent", "--from-export", "Solution.ndjson", "extra")))
            assertThrows(IOException.class, () -> prepare(bad, files, ""));
        for (String module : List.of("Challenge", "Solution")) {
            var compile = List.of("lean.exe", "-o", module + ".olean", module + ".lean");
            var source = Map.of(module + ".lean", new byte[]{1});
            assertEquals(Verifier.COMPILE, prepare(compile, source, module + ".olean").kit());
        }
    }

    @Test void comparatorOnlyReceivesExportsAndFixedInputsRebuiltFromConfiguration() throws Exception {
        var config = """
                {"challenge_module":"Challenge","solution_module":"Solution","theorem_names":["trial"],
                 "definition_names":[],"permitted_axioms":[]}
                """.getBytes(UTF_8);
        var command = WindowsLakeComparator.command();
        var files = Map.of("Challenge.ndjson", new byte[]{1}, "Solution.ndjson", new byte[]{2},
                "comparator.json", config);
        var prepared = prepare(command, files, "");
        assertFalse(prepared.exporter());
        assertEquals(Verifier.COMPARE, prepared.kit());
        assertEquals(Set.of("Driver.lean", "Theorems.txt", "Axioms.txt", "Solution.ndjson", "Challenge.ndjson"),
                prepared.files().keySet());
        assertEquals(prepared.files().keySet(), prepared.hashes().keySet());
        var generated = WindowsLakeComparator.files(config);
        generated.forEach((name, bytes) -> assertArrayEquals(bytes, prepared.files().get(name)));
        assertEquals(0, prepared.files().get("Axioms.txt").length);
        assertThrows(IOException.class, () -> prepare(command, files, "Solution.olean"));
        for (String name : List.of("Driver.lean", "Theorems.txt", "Axioms.txt", "Symbols.txt", "Solution.lean")) {
            var extra = new HashMap<>(files);
            extra.put(name, new byte[]{1});
            assertThrows(IOException.class, () -> prepare(command, extra, ""));
        }
        var invalid = new HashMap<>(files);
        invalid.put("comparator.json", "{}".getBytes(UTF_8));
        assertThrows(IOException.class, () -> prepare(command, invalid, ""));
    }

    @Test void exporterOnlyReceivesItsOwnModuleAndRegeneratedInputs() throws Exception {
        for (String module : List.of("Challenge", "Solution")) {
            var command = WindowsLeanExporter.command(module);
            var symbols = "Example.identity\n".getBytes(UTF_8);
            var files = Map.of(module + ".olean", new byte[]{1}, "Symbols.txt", symbols);
            var prepared = prepare(command, files, "");
            assertTrue(prepared.exporter());
            assertEquals(Verifier.EXPORT, prepared.kit());
            String driver = "Export" + module + ".lean";
            assertEquals(Set.of(module + ".olean", "Symbols.txt", driver), prepared.files().keySet());
            assertEquals(prepared.files().keySet(), prepared.hashes().keySet());
            assertArrayEquals(symbols, prepared.files().get("Symbols.txt"));
            assertThrows(IOException.class, () -> prepare(command, files, module + ".olean"));
            String other = module.equals("Solution") ? "Challenge" : "Solution";
            assertThrows(IOException.class, () -> prepare(WindowsLeanExporter.command(other), files, ""));
            var extra = new HashMap<>(files);
            extra.put(driver, new byte[]{1});
            assertThrows(IOException.class, () -> prepare(command, extra, ""));
            var invalid = new HashMap<>(files);
            invalid.put("Symbols.txt", "../Example\n".getBytes(UTF_8));
            assertThrows(IOException.class, () -> prepare(command, invalid, ""));
        }
    }

    @Test void longSymbolListsAreFilesForBothOfficialApis() throws Exception {
        var targets = IntStream.range(0, 4097).mapToObj(i -> "Trial.proof" + i).toList();
        byte[] symbols = WindowsLeanExporter.symbols(targets);
        assertTrue(symbols.length > 32767);
        var exporter = prepare(WindowsLeanExporter.command("Challenge"),
                Map.of("Challenge.olean", new byte[]{1}, "Symbols.txt", symbols), "");
        assertArrayEquals(symbols, exporter.files().get("Symbols.txt"));

        byte[] config = """
                {"challenge_module":"Challenge","solution_module":"Solution","theorem_names":["%s"],
                 "definition_names":[],"permitted_axioms":["propext"]}
                """.formatted(String.join("\",\"", targets)).getBytes(UTF_8);
        var comparator = prepare(WindowsLakeComparator.command(), Map.of("Challenge.ndjson", new byte[]{1},
                "Solution.ndjson", new byte[]{2}, "comparator.json", config), "");
        assertTrue(comparator.files().get("Theorems.txt").length > 32767);
        assertEquals("propext", new String(comparator.files().get("Axioms.txt"), UTF_8));
    }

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
        assertEquals(Verifier.FULL, prepare(export, module, "").kit());
        assertEquals(module.keySet(), fingerprints(export, module, "").keySet());
        assertThrows(IOException.class, () -> fingerprints(export, module, "Solution.olean"));
        assertThrows(IOException.class, () -> fingerprints(export, inputs, ""));
        var replay = List.of("leanchecker.exe", "--silent", "--from-export", "Solution.ndjson");
        var files = Map.of("Solution.ndjson", data, "Challenge.ndjson", data, "comparator.json", data);
        assertEquals(Verifier.FULL, prepare(COMPARE, files, "").kit());
        assertEquals(files.keySet(), fingerprints(COMPARE, files, "").keySet());
        assertThrows(IOException.class, () -> fingerprints(replay, files, ""));
        assertThrows(IOException.class, () -> fingerprints(COMPARE, Map.of("Solution.ndjson", data), ""));
    }

    private static Map<String, byte[]> auditFiles(byte[] module) {
        byte[] script = "import Solution\n#print axioms Trial.identity\n".getBytes(UTF_8);
        return Map.of("Audit.lean", script, "Solution.olean", module);
    }

    @Test void moduleRegionsAreAnExactPairWithAnIndependentFingerprintForEachInput() throws Exception {
        var data = new byte[]{1};
        byte[] server = {2}, hidden = {3};
        var result = new WindowsVerifier.Result(0, "", false, false, data, "", server, hidden);
        server[0] = hidden[0] = 0;
        result.serverArtifact()[0] = result.privateArtifact()[0] = 0;
        assertArrayEquals(new byte[]{2}, result.serverArtifact());
        assertArrayEquals(new byte[]{3}, result.privateArtifact());
        assertThrows(IllegalArgumentException.class,
                () -> new WindowsVerifier.Result(0, "", false, false, data, "", server, new byte[0]));
        for (var module : List.of("Solution", "Challenge")) {
            String name = module + ".olean";
            for (var command : List.of(WindowsLeanExporter.command(module), List.of("leanexport.exe", module, "--", "trial"), AUDIT)) {
                if (command.equals(AUDIT) && !module.equals("Solution")) continue;
                var files = new HashMap<String, byte[]>();
                files.put(name, data);
                if (command.equals(AUDIT)) files.putAll(auditFiles(data));
                else if (command.equals(WindowsLeanExporter.command(module))) files.put("Symbols.txt", "trial\n".getBytes(UTF_8));
                files.put(name + ".server", result.serverArtifact());
                files.put(name + ".private", result.privateArtifact());
                var hashes = fingerprints(command, files, "");
                for (var suffix : List.of("", ".server", ".private")) {
                    var part = name + suffix;
                    assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(files.get(part)), hashes.get(part));
                    var bad = new HashMap<>(files);
                    bad.remove(part);
                    assertThrows(IOException.class, () -> prepare(command, bad, ""));
                    bad.put(part, new byte[0]);
                    assertThrows(IOException.class, () -> prepare(command, bad, ""));
                }
                var mixed = new HashMap<>(files);
                String other = module.equals("Solution") ? "Challenge" : "Solution";
                mixed.put(other + ".olean.private", mixed.remove(name + ".private"));
                assertThrows(IOException.class, () -> prepare(command, mixed, ""));
                files.put(module + ".ir", data);
                assertThrows(IOException.class, () -> prepare(command, files, ""));
            }
        }
    }

    @Test void auditRequiresOnlyTheScriptAndCompiledSolution() throws Exception {
        byte[] module = {1};
        var files = auditFiles(module);
        var prepared = prepare(AUDIT, files, "");
        assertFalse(prepared.exporter());
        assertEquals(Verifier.COMPILE, prepared.kit());
        assertEquals(files.keySet(), prepared.files().keySet());
        assertEquals(files.keySet(), prepared.hashes().keySet());
        var digest = MessageDigest.getInstance("SHA-256");
        files.forEach((name, bytes) -> {
            assertArrayEquals(digest.digest(bytes), prepared.hashes().get(name));
            assertThrows(IOException.class, () -> prepare(AUDIT, Map.of(name, bytes), ""));
            var empty = new HashMap<>(files);
            empty.put(name, new byte[0]);
            assertThrows(IOException.class, () -> prepare(AUDIT, empty, ""));
        });
        assertThrows(IOException.class, () -> prepare(AUDIT, files, "Solution.olean"));
        assertThrows(IOException.class, () -> prepare(List.of("lean.exe", "Audit.lean", "--run"), files, ""));
        for (String other : List.of("Solution.lean", "Challenge.olean", "../Solution.olean", "solution.olean")) {
            var extra = new HashMap<>(files);
            extra.put(other, module);
            assertThrows(IOException.class, () -> prepare(AUDIT, extra, ""));
            extra.remove("Solution.olean");
            assertThrows(IOException.class, () -> prepare(AUDIT, extra, ""));
        }
    }

    @Test void largeUserInputsUseTheirActualLengthsWithoutAClaimOrSourceQuota() throws Exception {
        byte[] source = new byte[(8 << 20) + 1];
        source[source.length - 1] = 1;
        byte[] expected = MessageDigest.getInstance("SHA-256").digest(source);
        assertArrayEquals(expected, fingerprints(COMPILE, Map.of("Solution.lean", source), "").get("Solution.lean"));
        var audit = Map.of("Audit.lean", source, "Solution.olean", new byte[]{1});
        assertArrayEquals(expected, fingerprints(AUDIT, audit, "").get("Audit.lean"));
        var compare = Map.of("Solution.ndjson", new byte[]{1}, "Challenge.ndjson", new byte[]{1},
                "comparator.json", source);
        assertArrayEquals(expected, fingerprints(COMPARE, compare, "").get("comparator.json"));
    }

    @Test void invalidInputCarriesOnlyTheTrustedPhase(@TempDir Path root) {
        var failure = assertThrows(WindowsVerifier.Failure.class, () -> WindowsVerifier.run(root, COMPILE,
                Map.of("private-file", "private-text".getBytes(UTF_8)), "Solution.olean", 1000, 1024));
        assertEquals(WindowsVerifier.Phase.INPUT, failure.phase());
        assertFalse(failure.toString().contains("private"));
        assertNull(failure.getCause());
        assertEquals(0, failure.getSuppressed().length);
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
            var error = assertThrows(WindowsVerifier.Failure.class,
                    () -> WindowsVerifier.run(root.resolve("private-toolchain"), VERSION, Map.of(), "", 1000, 1024));
            assertEquals(WindowsVerifier.Phase.TOOLCHAIN, error.phase());
            assertNull(error.getCause());
            assertFalse(error.getMessage().contains("private-toolchain"));
            try (var files = Files.list(root)) { assertEquals(0, files.count()); }
        } finally {
            System.setProperty("java.io.tmpdir", previous);
        }
    }

    @Test @EnabledOnOs(OS.WINDOWS) @ResourceLock(Resources.SYSTEM_PROPERTIES)
    @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    void versionProbesMatchTheCompleteVerifierKit(@TempDir Path root) throws Exception {
        String previous = System.setProperty("java.io.tmpdir", root.toString());
        try {
            var tools = Path.of(System.getProperty("laevateinn.test.nativeLean"));
            var commands = List.of(VERSION, List.of("lake.exe", "--version"));
            var expected = new HashMap<List<String>, WindowsResearchProcess.Result>();
            try (var process = WindowsResearchProcess.create(root)) {
                LeanWorkspaceKit.installVerifier(process.workspace(), tools);
                for (var command : commands) expected.put(command, process.runVerifier(command, 30000, 4096));
            }
            for (var command : commands) {
                var full = expected.get(command);
                assertEquals(0, full.exitCode());
                assertTrue(full.output().contains("4.37.1"));
                var result = WindowsVerifier.run(tools, command, Map.of(), "", 30000, 4096);
                assertEquals(full.exitCode(), result.exitCode());
                assertEquals(full.output(), result.output());
                assertEquals(full.stderr(), result.stderr());
                assertFalse(result.timedOut() || result.truncated());
                assertEquals(0, result.artifact().length);
                try (var files = Files.list(root)) { assertEquals(0, files.count()); }
            }
        } finally {
            System.setProperty("java.io.tmpdir", previous);
        }
    }

    private static void assertCompleted(String stage, WindowsVerifier.Result result) {
        String status = stage + " exit=" + result.exitCode() + " timedOut=" + result.timedOut()
                + " truncated=" + result.truncated();
        assertFalse(result.timedOut(), status);
        assertFalse(result.truncated(), status);
        assertEquals(0, result.exitCode(), status);
    }

    @Test @EnabledOnOs(OS.WINDOWS) @ResourceLock(Resources.SYSTEM_PROPERTIES)
    @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    void missingExportKeepsTheDiagnosticSeparateFromThePartialJson(@TempDir Path root) throws Exception {
        String previous = System.setProperty("java.io.tmpdir", root.toString());
        try {
            var tools = Path.of(System.getProperty("laevateinn.test.nativeLean"));
            var source = "theorem Trial.identity (n : Nat) : n = n := by rfl\n".getBytes(UTF_8);
            var compiled = WindowsVerifier.run(tools, COMPILE, Map.of("Solution.lean", source),
                    "Solution.olean", WindowsVerifier.UNTIL_COMPLETION, 4096);
            assertCompleted("compile", compiled);
            assertTrue(compiled.artifact().length > 0);
            try (var files = Files.list(root)) { assertEquals(0, files.count()); }

            var audit = WindowsVerifier.run(tools, AUDIT, auditFiles(compiled.artifact()), "", 30000, 4096);
            assertCompleted("audit", audit);
            assertTrue(audit.output().contains("'Trial.identity' does not depend on any axioms"));
            assertTrue(audit.stderr().isEmpty());
            assertEquals(0, audit.artifact().length);
            try (var files = Files.list(root)) { assertEquals(0, files.count()); }

            // leanexport 4.37.1 can produce a zero status and metadata even for a missing declaration.
            var command = List.of("leanexport.exe", "Solution", "--", "Trial.missing");
            var exported = WindowsVerifier.run(tools, command, Map.of("Solution.olean", compiled.artifact()),
                    "", 30000, 1 << 20);
            assertCompleted("missing declaration", exported);
            assertFalse(exported.output().isBlank());
            assertFalse(exported.output().contains("PANIC"));
            assertTrue(exported.stderr().contains("PANIC"));
            assertEquals(0, exported.artifact().length);
            try (var files = Files.list(root)) { assertEquals(0, files.count()); }

            byte[] names = WindowsLeanExporter.symbols(List.of("Trial.identity"));
            var valid = WindowsVerifier.run(tools, WindowsLeanExporter.command("Solution"),
                    Map.of("Solution.olean", compiled.artifact(), "Symbols.txt", names),
                    "", 30000, 128 << 20);
            assertCompleted("valid declaration", valid);
            assertTrue(valid.stderr().isEmpty());
            assertTrue(valid.output().contains("identity"));
            assertEquals(0, valid.artifact().length);
            try (var files = Files.list(root)) { assertEquals(0, files.count()); }
        } finally {
            System.setProperty("java.io.tmpdir", previous);
        }
    }

    @Test @EnabledOnOs(OS.WINDOWS) @ResourceLock(Resources.SYSTEM_PROPERTIES)
    @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    void moduleCompilationPreservesTheFullKitsResultAndDiagnostic(@TempDir Path root) throws Exception {
        String previous = System.setProperty("java.io.tmpdir", root.toString());
        try {
            var tools = Path.of(System.getProperty("laevateinn.test.nativeLean"));
            var source = """
                    module
                    public import Init
                    public section
                    theorem Demo.identity (n : Nat) : n = n := by rfl
                    """.getBytes(UTF_8);
            // Some local 4.37.1 installations report missing module data even with the complete verifier kit.
            WindowsResearchProcess.Result full;
            String absolute;
            try (var process = WindowsResearchProcess.create(root)) {
                LeanWorkspaceKit.installVerifier(process.workspace(), tools);
                absolute = Files.write(process.workspace().resolve("Solution.lean"), source).toString();
                full = process.runVerifier(COMPILE, 30000, 4096);
            }
            assertFalse(full.timedOut() || full.truncated());
            assertTrue(full.exitCode() == 0 || full.exitCode() == 1 && full.output().contains("missing data file for module"));
            var result = WindowsVerifier.run(tools, COMPILE, Map.of("Solution.lean", source), "Solution.olean", 30000, 4096);
            assertEquals(full.exitCode(), result.exitCode());
            assertEquals(full.output().replace(absolute, "Solution.lean").replace(absolute.replace('\\', '/'),
                    "Solution.lean"), result.output());
            assertEquals(full.stderr(), result.stderr());
            assertFalse(result.timedOut() || result.truncated());
            assertEquals(full.exitCode() == 0, result.artifact().length > 0);
            assertEquals(full.exitCode() == 0, result.serverArtifact().length > 0);
            assertEquals(full.exitCode() == 0, result.privateArtifact().length > 0);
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
