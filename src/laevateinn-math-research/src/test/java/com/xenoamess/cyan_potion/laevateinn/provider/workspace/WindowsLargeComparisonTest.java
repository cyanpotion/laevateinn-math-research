package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.json.JsonMapper;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.TRUNCATE_EXISTING;
import static org.junit.jupiter.api.Assertions.*;

/** Fixed, independent statements force both exporters and the comparator to use the entire inventory. */
@EnabledOnOs(OS.WINDOWS)
@EnabledIfSystemProperty(named = "laevateinn.test.largeLakeComparison", matches = "true")
@EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
@Timeout(value = 8, unit = TimeUnit.MINUTES)
class WindowsLargeComparisonTest {
    private static final List<String> AXIOMS = List.of("propext", "Quot.sound", "Classical.choice");

    private static Map<String, byte[]> comparison(List<String> names) throws IOException {
        var config = Map.of("theorem_names", names, "definition_names", List.of(), "permitted_axioms", AXIOMS,
                "challenge_module", "Challenge", "solution_module", "Solution");
        return WindowsLakeComparator.files(new JsonMapper().writeValueAsBytes(config));
    }

    private static void accepted(WindowsResearchProcess.Result result) {
        assertFalse(result.timedOut() || result.truncated());
        assertEquals(0, result.exitCode());
        assertTrue(result.stderr().isEmpty());
    }

    @Test void exportsAndChecksTheLastOfTwentyThousandAndOneTargets(@TempDir Path temp) throws Exception {
        var targets = new ArrayList<>(IntStream.rangeClosed(1, 20_001).mapToObj(i -> "Test.t" + i).toList());
        targets.set(0, "X".repeat(241));
        targets.set(1, "Test." + "long".repeat(8192)); // A single target already exceeds the Windows command line.
        var symbols = new ArrayList<>(WindowsLakeComparator.PRIMITIVES);
        symbols.addAll(targets);
        symbols.addAll(AXIOMS);
        var data = WindowsLeanExporter.symbols(symbols);
        assertTrue(data.length > 32767);
        try (var runner = WindowsResearchProcess.create(temp)) {
            var work = runner.workspace();
            LeanWorkspaceKit.installVerifier(work, Path.of(System.getProperty("laevateinn.test.nativeLean")));
            for (var input : comparison(targets).entrySet())
                Files.write(work.resolve(input.getKey()), input.getValue(), CREATE_NEW, NOFOLLOW_LINKS);
            Files.write(work.resolve("Symbols.txt"), data, CREATE_NEW, NOFOLLOW_LINKS);
            for (var module : List.of("Challenge", "Solution")) {
                String proof = module.equals("Challenge") ? "rfl" : "by rfl";
                StringBuilder lean = new StringBuilder();
                for (String target : targets)
                    lean.append("theorem ").append(target).append(" : (2 : Nat) = 2 := ").append(proof).append('\n');
                Files.writeString(work.resolve(module + ".lean"), lean, CREATE_NEW, NOFOLLOW_LINKS);
                accepted(runner.runVerifier(List.of("lean.exe", "-o", module + ".olean", module + ".lean"),
                        180_000, 1 << 20));
                var command = WindowsLeanExporter.command(module);
                var inputs = WindowsLeanExporter.files(module, data);
                assertArrayEquals(data, inputs.get("Symbols.txt"));
                Files.write(work.resolve(command.getLast()), inputs.get(command.getLast()), CREATE_NEW, NOFOLLOW_LINKS);
                var export = runner.runExporter(command, 180_000, 128 << 20);
                accepted(export);
                assertFalse(export.output().isBlank());
                Files.writeString(work.resolve(module + ".ndjson"), export.output(), CREATE_NEW, NOFOLLOW_LINKS);
            }
            accepted(runner.runVerifier(List.of("leanchecker.exe", "--silent", "--from-export", "Solution.ndjson"),
                    180_000, 1 << 20));
            var ok = runner.runVerifier(WindowsLakeComparator.command(), 180_000, 4096);
            accepted(ok);
            WindowsLakeComparator.verify(ok.output(), targets, Set.copyOf(AXIOMS));

            targets.set(targets.size() - 1, "Test.absent");
            Files.write(work.resolve("Theorems.txt"), comparison(targets).get("Theorems.txt"),
                    TRUNCATE_EXISTING, NOFOLLOW_LINKS);
            var bad = runner.runVerifier(WindowsLakeComparator.command(), 180_000, 4096);
            assertFalse(bad.timedOut() || bad.truncated());
            assertEquals(1, bad.exitCode());
            assertTrue(bad.stderr().contains("Test.absent"));
            assertThrows(IOException.class, () -> WindowsLakeComparator.verify(ok.output(), targets, Set.copyOf(AXIOMS)));
        }
    }
}
