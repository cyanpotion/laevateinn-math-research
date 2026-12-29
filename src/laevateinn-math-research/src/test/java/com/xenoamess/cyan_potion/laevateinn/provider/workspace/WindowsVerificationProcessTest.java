package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.provider.workspace.WindowsResearchProcess.verification;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class WindowsVerificationProcessTest {
    @TempDir Path parent;

    @Test void alwaysUsesCopyAndOnlyTheRecordedInvocations() throws IOException {
        var root = parent.resolve("native copy");
        var commands = List.of(
                List.of("lean.exe", "--version"), List.of("lake.exe", "--version"),
                List.of("lean.exe", "Audit.lean"),
                List.of("lean.exe", "-o", "Challenge.olean", "Challenge.lean"),
                List.of("lean.exe", "-o", "Solution.olean", "Solution.lean"),
                List.of("leanchecker.exe", "--silent", "--from-export", "Solution.ndjson"),
                List.of("lake.exe", "comparator", "--json", "--challenge-from-export", "Challenge.ndjson",
                        "--solution-from-export", "Solution.ndjson", "--inadvisably-no-sandbox"));
        for (var argv : commands) {
            var command = verification(root, argv, false);
            assertEquals(root.resolve("tools/bin").resolve(argv.getFirst()), command.executable());
            var expected = argv.get(1).equals("-o") ? "-o " + argv.get(2) + " \"" + root.resolve(argv.getLast()) + "\""
                    : String.join(" ", argv.subList(1, argv.size()));
            assertEquals(expected, command.arguments());
            assertFalse(command.toString().contains(root.toString()));
            assertThrows(IOException.class, () -> verification(root, argv, true));
            var appended = new ArrayList<>(argv);
            appended.add("--help");
            assertThrows(IOException.class, () -> verification(root, appended, false));
        }
    }

    @Test void rejectsPathOverridesShellSyntaxResponseFilesAndUnknownOptions() {
        for (var bad : List.of(List.of("cmd.exe", "/c", "echo hidden"), List.of("lean", "--version"),
                List.of("C:\\lean.exe", "--version"), List.of("..\\lean.exe", "Audit.lean"),
                List.of("lean.exe", "--run", "Audit.lean"), List.of("lean.exe", "--version\0"),
                List.of("lean.exe", "-o", "Solution.olean", "Challenge.lean"),
                List.of("leanchecker.exe", "--silent", "--from-export", "..\\Solution.ndjson"),
                List.of("leanexport.exe", "Challenge", "--", "Target"))) {
            assertThrows(IOException.class, () -> verification(parent, bad, false));
        }
        for (String name : List.of("", "--stdin", "@args", "Foo\nBar", "A|B", "A B", "A.B&del", "X/Y",
                "A.B\\file", "A..B", "A.", ".B", "A\"B", "A\0", "A.".repeat(12_000) + ".bad")) {
            var argv = List.of("leanexport.exe", "Challenge", "--", name);
            assertThrows(IOException.class, () -> verification(parent, argv, true));
        }
    }

    @Test void onlyWindowsCommandSizeLimitsTheSymbolCount() throws IOException {
        var symbol = "A".repeat(241);
        assertEquals("Solution -- " + symbol, verification(parent,
                List.of("leanexport.exe", "Solution", "--", symbol), true).arguments());
        var argv = new ArrayList<>(List.of("leanexport.exe", "Solution", "--", "Nat.add"));
        var command = verification(parent, argv, true);
        assertEquals("Solution -- Nat.add", command.arguments());
        int left = 32767 - command.executable().toString().length() - 4 - command.arguments().length();
        argv.addAll(Collections.nCopies(left / 2, "X"));
        if (left % 2 != 0) argv.set(4, "XX");
        assertTrue(argv.size() > 4096);
        var full = verification(parent, argv, true);
        assertEquals(32767, full.executable().toString().length() + 4 + full.arguments().length());
        argv.set(5, "XX");
        var tooLong = assertThrows(IOException.class, () -> verification(parent, argv, true));
        assertTrue(tooLong.getMessage().contains("符号文件"));
    }

    @Test void strictExportRetainsWhitespaceSplitUtf8AndRejectsInvalidOrExcessBytes() throws IOException {
        String ndjson = "  " + "x".repeat(8189) + "𐐷\n" + "界".repeat(5000) + " \r\n";
        byte[] data = ndjson.getBytes(UTF_8);
        var capture = new WindowsResearchProcess.Capture(data.length, true);
        var source = MemorySegment.ofArray(data);
        capture.append(source, 8192);
        capture.append(source.asSlice(8192), data.length - 8192);
        assertEquals(ndjson, capture.decode());
        assertThrows(IOException.class, () -> capture.append(source, 1));
        assertThrows(IOException.class, () -> new WindowsResearchProcess.Capture(-1, true));
        var bad = new WindowsResearchProcess.Capture(10, true);
        bad.append(MemorySegment.ofArray(new byte[]{(byte) 0xc0}), 1);
        assertThrows(IOException.class, bad::decode);
        var result = new WindowsResearchProcess.Result(0, "private-out", false, false, "private-err");
        assertFalse(result.toString().contains("private"));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.largeLakeComparison", matches = "true")
    void captureAndReplayKeepTheLastRecordPastTheFormerExportAndModuleLimits() throws Exception {
        int size = (128 << 20) + 8;
        var capture = new WindowsResearchProcess.Capture(size, true);
        var expected = MessageDigest.getInstance("SHA-256");
        byte[] block = "{\"n\":1}\n".repeat(8192).getBytes(UTF_8);
        var chunk = MemorySegment.ofArray(block);
        for (int i = 0; i < 2048; i++) {
            capture.append(chunk, block.length);
            expected.update(block);
        }
        byte[] tail = "{\"n\":2}\n".getBytes(UTF_8);
        capture.append(MemorySegment.ofArray(tail), tail.length);
        byte[] export = capture.decode().getBytes(UTF_8);
        assertEquals(size, export.length);
        var replay = WindowsVerifier.prepare(
                List.of("leanchecker.exe", "--silent", "--from-export", "Solution.ndjson"),
                Map.of("Solution.ndjson", export), "");
        assertArrayEquals(expected.digest(tail), replay.hashes().get("Solution.ndjson"));
        assertThrows(IOException.class, () -> capture.append(chunk, 1));
        // Reuse the byte array as two synthetic regions to exercise the aggregate module check.
        var audit = WindowsVerifier.prepare(List.of("lean.exe", "Audit.lean"), Map.of(
                "Solution.olean", export, "Solution.olean.server", export,
                "Solution.olean.private", new byte[]{1}, "Audit.lean", new byte[]{2}), "");
        assertEquals(4, audit.hashes().size());
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void noVerifierCanUseAFormerModelShell() throws Exception {
        try (var session = WindowsResearchProcess.create(parent)) {
            assertEquals(0, session.run("echo ready", 5000, 80).exitCode());
            var e = assertThrows(IOException.class,
                    () -> session.runVerifier(List.of("lean.exe", "--version"), 5000, 80));
            assertFalse(e instanceof java.nio.file.NoSuchFileException);
            assertFalse(e.getMessage().contains(parent.toString()));
        }
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    @EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
    @EnabledIfSystemProperty(named = "laevateinn.proof.nativeRoot", matches = ".+")
    void realExportSeparatesZeroExitPanicsAndRetainsTheFinalNewline() throws Exception {
        try (var session = WindowsResearchProcess.create(parent)) {
            var work = session.workspace();
            LeanWorkspaceKit.installVerifier(work, Path.of(System.getProperty("laevateinn.proof.nativeRoot")));
            Files.writeString(work.resolve("Solution.lean"), "theorem Demo : (1 : Nat) = 1 := rfl\n");
            var compile = session.runVerifier(List.of("lean.exe", "-o", "Solution.olean", "Solution.lean"),
                    30000, 4096);
            assertEquals(0, compile.exitCode());
            var command = List.of("leanexport.exe", "Solution", "--", "Demo");
            var valid = session.runExporter(command, 30000, 128 << 20);
            assertEquals(0, valid.exitCode());
            assertEquals("", valid.stderr());
            assertTrue(valid.output().endsWith("\n"));
            assertTrue(valid.output().contains("Demo"));
            var missing = session.runExporter(List.of("leanexport.exe", "Solution", "--", "NoSuchTarget"),
                    30000, 128 << 20);
            assertEquals(0, missing.exitCode());
            assertTrue(missing.stderr().contains("not found"));
            assertFalse(missing.output().contains("PANIC"));
            assertThrows(IOException.class, () -> session.runExporter(command, 30000, 10));
            assertThrows(IOException.class, () -> session.run("echo mixed", 30000, 4096));
        }
    }
}
