package com.xenoamess.cyan_potion.laevateinn.formalization;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.AXIOMS;
import static com.xenoamess.cyan_potion.laevateinn.formalization.NativeLeanCommands.Invocation;
import static com.xenoamess.cyan_potion.laevateinn.formalization.NativeLeanCommands.plan;
import static org.junit.jupiter.api.Assertions.*;

final class NativeLeanCommandsTest {
    private static final List<String> TARGETS = List.of("Trees.case_2", "Other.first");
    private static final List<String> COMMANDS = List.of("leanVersion", "lakeVersion", "solution", "challenge",
            "audit", "exportChallenge", "exportSolution", "replay", "compare");
    @TempDir Path home;

    @Test void fixedProgramOrderAndIndependentExportsMatchTheArithmeticProbe() throws IOException {
        Path tools = home.resolve("PRIVATE 证明工具 (x64)");
        Path bin = tools.resolve("bin");
        var steps = plan(tools, TARGETS, AXIOMS);
        assertFalse(Files.exists(tools));
        assertFalse(steps.toString().contains("PRIVATE"));
        assertFalse(steps.toString().contains("Trees"));
        assertEquals(COMMANDS, steps.stream().map(Invocation::name).toList());
        assertEquals(List.of("", "", "", "", "", "Challenge.ndjson", "Solution.ndjson", "", ""),
                steps.stream().map(Invocation::output).toList());
        String suffix = File.separatorChar == '\\' ? ".exe" : "";
        String lean = bin.resolve("lean" + suffix).toString();
        String lake = bin.resolve("lake" + suffix).toString();
        assertEquals(List.of(lean, "--version"), steps.get(0).argv());
        assertEquals(List.of(lake, "--version"), steps.get(1).argv());
        assertEquals(List.of(lean, "-o", "Solution.olean", "Solution.lean"), steps.get(2).argv());
        assertEquals(List.of(lean, "-o", "Challenge.olean", "Challenge.lean"), steps.get(3).argv());
        assertEquals(List.of(lean, "Audit.lean"), steps.get(4).argv());

        String symbols = "Nat.add Nat.sub Nat.mul Nat.pow Nat.gcd Nat.div Nat.mod Nat.beq Nat.ble "
                + "Nat.land Nat.lor Nat.xor Nat.shiftLeft Nat.shiftRight String.ofList Char.ofNat List "
                + "eagerReduce Nat String String.mk Char optParam autoParam semiOutParam outParam "
                + "Quot Quot.mk Quot.lift Quot.ind Trees.case_2 Other.first propext Quot.sound Classical.choice";
        for (int i : List.of(5, 6)) {
            var argv = steps.get(i).argv();
            assertEquals(List.of(bin.resolve("leanexport" + suffix).toString(), i == 5 ? "Challenge" : "Solution", "--"),
                    argv.subList(0, 3));
            assertEquals(List.of(symbols.split(" ")), argv.subList(3, argv.size()));
        }
        assertEquals(List.of(bin.resolve("leanchecker" + suffix).toString(), "--silent", "--from-export",
                "Solution.ndjson"), steps.get(7).argv());
        assertEquals(List.of(lake, "comparator", "--json", "--challenge-from-export", "Challenge.ndjson",
                "--solution-from-export", "Solution.ndjson", "--inadvisably-no-sandbox"), steps.get(8).argv());
    }

    @Test void auditInspectsTheBuiltModuleInTargetOrderWithoutRepeatingTheSolution() {
        String expected = "import Solution\n#print axioms Trees.case_2\n#print axioms Other.first\n";
        assertArrayEquals(expected.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                NativeLeanCommands.moduleAudit(TARGETS));
    }

    @Test void snapshotsCannotBeEditedAndASubsetNeverExpands() throws IOException {
        var targets = new ArrayList<>(TARGETS);
        var allowed = new HashSet<>(Set.of("Quot.sound"));
        var steps = plan(home, targets, allowed);
        targets.clear();
        allowed.add("Classical.choice");
        assertThrows(UnsupportedOperationException.class, steps::clear);
        for (var step : steps) assertThrows(UnsupportedOperationException.class, () -> step.argv().clear());
        for (int i : List.of(5, 6)) {
            var argv = steps.get(i).argv();
            assertEquals("Quot.sound", argv.getLast());
            assertTrue(argv.containsAll(TARGETS));
            assertFalse(argv.contains("Classical.choice"));
            assertFalse(argv.contains("propext"));
        }
    }

    @Test void noProjectPathFlagOrRepeatedDeclarationCanEnterAnArgument() {
        for (String invalid : List.of("", ".", "A..B", "A.", ".B", "A B", "A\tB", "A\nB", "A--B",
                "a/b", "..\\PRIVATE", "E:\\PRIVATE", "--", "--config=PRIVATE", "@PRIVATE", "A'B", "1a",
                "Nat.add", "Quot.sound", "sorryAx", "PRIVATE.IO.run", "by", "A.".repeat(20_000) + ".bad", "Trees.case_2")) {
            var problem = assertThrows(IOException.class, () -> plan(home, List.of("Trees.case_2", invalid), AXIOMS));
            assertFalse(problem.getMessage().contains("PRIVATE"));
        }
        assertThrows(IOException.class, () -> plan(home, List.of(), AXIOMS));
        assertThrows(IOException.class, () -> plan(home, Arrays.asList("a", null), AXIOMS));
        assertThrows(IOException.class, () -> plan(home, TARGETS, Set.of("--help")));
        assertThrows(IOException.class, () -> plan(home, TARGETS, Set.of("sorryAx")));
        assertThrows(IOException.class, () -> plan(home, TARGETS, null));
        assertThrows(IOException.class, () -> plan(home, null, AXIOMS));
    }

    @Test void noWorkingDirectoryFallbackOrToolSearchPathInjection() {
        assertThrows(IOException.class, () -> plan(null, TARGETS, AXIOMS));
        for (Path path : List.of(Path.of("lean"), home.getRoot(), home.resolve("alpha/../PRIVATE"),
                home.resolve("PRIVATE;extra"), Path.of("\\\\server\\share\\PRIVATE"))) {
            var error = assertThrows(IOException.class, () -> plan(path, TARGETS, AXIOMS));
            assertFalse(error.getMessage().contains("PRIVATE"));
        }
    }

    @Test void theCommandBudgetIncludesAllNamesAndSeparatorsWithoutDroppingAnyTargets() throws IOException {
        String deep = "Long.".repeat(20_000) + "last";
        assertTrue(NativeLeanCommands.symbols(List.of("a".repeat(241), deep), AXIOMS).contains(deep));
        assertFalse(NativeLeanCommands.isolatedPlan(List.of(deep), AXIOMS).get(5).argv().contains(deep));
        var compact = IntStream.range(0, 1000).mapToObj(i -> "Result" + i).toList();
        var commands = plan(home, compact, AXIOMS);
        assertTrue(commands.get(5).argv().containsAll(compact));
        assertTrue(commands.get(6).argv().containsAll(compact));
        var large = IntStream.range(0, 20_001).mapToObj(i -> "n".repeat(26) + i).toList();
        assertTrue(plan(home, large, AXIOMS).get(5).argv().contains(large.getLast()));
        var isolated = NativeLeanCommands.isolatedPlan(large, AXIOMS);
        assertEquals(COMMANDS, isolated.stream().map(Invocation::name).toList());
        assertEquals(4, isolated.get(5).argv().size());
        assertEquals(4, isolated.get(6).argv().size());
        assertTrue(NativeLeanCommands.library(isolated.getLast().argv()));
    }
}
