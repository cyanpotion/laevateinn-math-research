package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.laevateinn.provider.workspace.WindowsLeanExporter.*;
import static com.xenoamess.cyan_potion.laevateinn.provider.workspace.WindowsResearchProcess.verification;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class WindowsLeanExporterTest {
    @TempDir Path root;

    @Test void onlyTheDataFileDependsOnTheNamesAndTheCommandStaysShort() throws Exception {
        var names = IntStream.range(0, 20_001).mapToObj(i -> "Demo.n" + i).toList();
        byte[] encoded = symbols(names);
        assertTrue(encoded.length > 32767);
        for (var module : List.of("Challenge", "Solution")) {
            var argv = command(module);
            String script = "Export" + module + ".lean";
            var files = files(module, encoded);
            assertEquals(Set.of(script, "Symbols.txt"), files.keySet());
            assertArrayEquals(encoded, files.get("Symbols.txt"));
            assertArrayEquals(files(module, symbols(List.of("A"))).get(script), files.get(script));
            assertEquals(List.of("lean.exe", "--plugin=tools/bin/libLake_shared.dll=initialize_LeanExport_Basic",
                    "--run", script), argv);
            assertTrue(verification(root, argv, true).arguments().length() < 125);
            assertThrows(IOException.class, () -> verification(root, argv, false));
        }
        var copy = files("Solution", encoded).get("Symbols.txt");
        encoded[0] = 'X';
        assertNotEquals(encoded[0], copy[0]);
    }

    @Test void fileExportSupportsAnIndividualSymbolLongerThanTheEntireWindowsCommandLine() throws Exception {
        String name = "Long.".repeat(20_000) + "last";
        byte[] encoded = symbols(List.of("a".repeat(241), name));
        assertArrayEquals(encoded, files("Solution", encoded).get("Symbols.txt"));
        assertThrows(IOException.class, () -> verification(root, List.of("leanexport.exe", "Solution", "--", name), true));
        assertDoesNotThrow(() -> verification(root, command("Solution"), true));
        assertThrows(IOException.class, () -> symbols(List.of(name + "..bad")));
    }

    @Test void rejectsMalformedSymbolFilesAndAlternateScripts() throws Exception {
        for (String text : List.of("", "Name", "\n", "A\r\n", "A\nA\n", "A\n\n", "x.y\nZ..\n",
                "--run\n", "A\n#eval x\n", "A\nx y\n", "@file\n", "X\0Y\n", "A\nB\n..\n")) {
            assertThrows(IOException.class, () -> files("Solution", text.getBytes(UTF_8)));
        }
        assertThrows(IOException.class, () -> files("Challenge", new byte[]{(byte) 0xff, 10}));
        assertThrows(IllegalArgumentException.class, () -> command("../Solution"));
        assertThrows(IOException.class, () -> files("../Solution", symbols(List.of("Demo"))));
        var bad = new ArrayList<>(command("Solution"));
        bad.set(3, "Driver.lean");
        assertThrows(IOException.class, () -> verification(root, bad, true));
        assertThrows(IOException.class, () -> verification(root, bad, false));
        bad.set(3, "ExportSolution.lean");
        bad.set(1, "--plugin=tools/bin/libLake_shared.dll=initialize_Lake");
        assertThrows(IOException.class, () -> verification(root, bad, true));
        assertThrows(IOException.class, () -> verification(root, bad, false));
        bad.set(3, "Driver.lean");
        assertDoesNotThrow(() -> verification(root, bad, false));
        bad.add("Extra.lean");
        assertThrows(IOException.class, () -> verification(root, bad, false));
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    @EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
    @EnabledIfSystemProperty(named = "laevateinn.proof.nativeRoot", matches = ".+")
    void sameOrderedNdjsonAsTheOfficialCliForBothInputs() throws Exception {
        try (var session = WindowsResearchProcess.create(root)) {
            var work = session.workspace();
            LeanWorkspaceKit.installVerifier(work, Path.of(System.getProperty("laevateinn.proof.nativeRoot")));
            var names = List.of("Nat.add", "Nat.mul", "Nat.pow", "Demo.second", "Demo.first", "propext");
            for (String module : List.of("Challenge", "Solution")) {
                String proof = module.equals("Challenge") ? "by sorry" : "rfl";
                Files.writeString(work.resolve(module + ".lean"),
                        "theorem Demo.first : (1 : Nat) = 1 := " + proof + "\n"
                        + "theorem Demo.second : (3 : Nat) = 3 := " + proof + "\n");
                var compile = session.runVerifier(List.of("lean.exe", "-o", module + ".olean", module + ".lean"),
                        60000, 4096);
                assertEquals(0, compile.exitCode());
                var cli = new ArrayList<>(List.of("leanexport.exe", module, "--"));
                cli.addAll(names);
                var expected = session.runExporter(cli, 60000, 128 << 20);
                assertEquals(0, expected.exitCode());
                assertEquals("", expected.stderr());
                assertTrue(expected.output().endsWith("\n"));
                for (var file : files(module, symbols(names)).entrySet()) {
                    Files.write(work.resolve(file.getKey()), file.getValue());
                }
                var actual = session.runExporter(command(module), 60000, 128 << 20);
                assertEquals(0, actual.exitCode());
                assertEquals("", actual.stderr());
                assertArrayEquals(expected.output().getBytes(UTF_8), actual.output().getBytes(UTF_8));
            }
            Files.write(work.resolve("Symbols.txt"), symbols(List.of("Demo.absent")));
            var missing = session.runExporter(command("Solution"), 60000, 128 << 20);
            assertTrue(missing.exitCode() != 0 || !missing.stderr().isEmpty());
        }
    }
}
