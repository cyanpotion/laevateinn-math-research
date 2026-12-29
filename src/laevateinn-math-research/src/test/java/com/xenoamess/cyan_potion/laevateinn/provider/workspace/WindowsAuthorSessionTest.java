package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@EnabledOnOs(OS.WINDOWS)
@Timeout(30)
class WindowsAuthorSessionTest {
    @TempDir Path parent;

    private Map<String, String> environment() {
        var env = new HashMap<String, String>();
        for (var name : List.of("SystemRoot", "COMSPEC", "PATH", "PATHEXT"))
            env.put(name, System.getenv(name));
        for (var name : List.of("HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "TEMP", "TMP", "TMPDIR"))
            env.put(name, parent.toString());
        env.put("PSModuleAnalysisCachePath", parent.resolve("modules").toString());
        return env;
    }

    private static String execute(WindowsResearchProcess host, String command) throws Exception {
        try (var session = host.start(command, 0, 8192, () -> true)) {
            session.endInput();
            var output = new StringBuilder();
            for (;;) {
                var frame = session.read(1000);
                output.append(frame.output());
                if (frame.exitCode() == null) continue;
                assertEquals(0, frame.exitCode(), output::toString);
                assertFalse(frame.truncated());
                assertFalse(frame.timedOut());
                return output.toString().strip();
            }
        }
    }

    @Test void callerOwnsTheWorkingDirectoryAndSuppliesTheEntireEnvironment() throws Exception {
        Path paper = Files.createDirectory(parent.resolve("persistent paper"));
        Path original = Files.writeString(paper.resolve("notes.txt"), "original");
        var env = environment();
        env.put("PAPER_MARKER", "before=launch");
        try (var host = WindowsResearchProcess.author(paper, env)) {
            env.put("PAPER_MARKER", "changed");
            assertEquals(paper, host.workspace());
            assertEquals(paper, Path.of(execute(host, "cd")));
            assertEquals("before=launch", execute(host, "echo %paper_marker%"));
            assertEquals("filtered", execute(host, "if defined USERNAME (echo leaked) else (echo filtered)"));
            assertEquals("original", execute(host, "type \"" + original + "\""));
            execute(host, "echo draft>draft.txt");
        }
        assertEquals("original", Files.readString(original));
        assertEquals("draft", Files.readString(paper.resolve("draft.txt")).strip());
        assertTrue(Files.notExists(paper.resolve("Packages")));
        try (var reopened = WindowsResearchProcess.author(paper, env)) {
            assertEquals("draft", execute(reopened, "type draft.txt"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"cmd", "git", "python", "powershell"})
    void invokesInstalledToolsByNameAndByAbsolutePath(String tool) throws Exception {
        try (var host = WindowsResearchProcess.author(parent, environment())) {
            Path executable = null;
            for (String entry : System.getenv("PATH").split(";")) {
                if (entry.isBlank()) continue;
                Path path = Path.of(entry.replace("\"", "")).resolve(tool + ".exe");
                if (path.isAbsolute() && Files.isRegularFile(path) && Files.size(path) > 0) {
                    executable = path;
                    break;
                }
            }
            assumeTrue(executable != null, tool + " is not installed on PATH");
            String args = switch (tool) {
                case "cmd" -> " /d /c echo working";
                case "powershell" -> " -NoLogo -NoProfile -NonInteractive -Command 1+1";
                default -> " --version";
            };
            String result = execute(host, tool + args);
            assertEquals(result, execute(host, "\"" + executable + "\"" + args));
            switch (tool) {
                case "cmd" -> assertEquals("working", result);
                case "powershell" -> assertEquals("2", result);
                case "git" -> assertTrue(result.startsWith("git version "));
                case "python" -> assertTrue(result.startsWith("Python "));
            }
        }
    }

    @Test void authorOnlyAcceptsLiveGrantsAndNeverReplaysVerification() throws Exception {
        Path missing = parent.resolve("missing");
        assertThrows(IOException.class, () -> WindowsResearchProcess.author(missing, environment()));
        assertTrue(Files.notExists(missing));
        assertThrows(IOException.class, () -> WindowsResearchProcess.author(parent, Map.of("X", "v\0Y=2")));
        assertThrows(IOException.class, () -> WindowsResearchProcess.author(parent, Map.of("X=Y", "v")));
        assertThrows(IOException.class, () -> WindowsResearchProcess.author(parent, Map.of("PATH", "a", "Path", "b")));
        try (var host = WindowsResearchProcess.author(parent, environment())) {
            var verify = assertThrows(IOException.class,
                    () -> host.runVerifier(List.of("lean.exe", "--version"), 1000, 128));
            var export = assertThrows(IOException.class, () -> host.runExporter(
                    List.of("leanexport.exe", "Solution", "--", "Example"), 1000, 128));
            assertFalse(verify instanceof NoSuchFileException);
            assertFalse(export instanceof NoSuchFileException);
            assertThrows(IOException.class, () -> host.run("echo bypass", 1000, 128));
            assertThrows(IOException.class, () -> host.start("echo denied", 0, 128, () -> false));
            assertThrows(IOException.class, () -> host.start("echo denied", -1, 128, () -> true));
        }
        try (var offline = WindowsResearchProcess.create(parent)) {
            assertThrows(IOException.class, () -> offline.start("echo denied", 0, 128, () -> true));
        }
    }

    @Test void refusesAReplacedWorkingDirectoryAndLeavesBothCopiesAlone() throws Exception {
        var paper = Files.createDirectory(parent.resolve("paper"));
        var saved = parent.resolve("saved");
        Files.writeString(paper.resolve("notes"), "original");
        try (var host = WindowsResearchProcess.author(paper, environment())) {
            Files.move(paper, saved);
            Files.createDirectory(paper);
            Files.writeString(paper.resolve("notes"), "replacement");
            assertThrows(IOException.class, () -> host.start("echo denied", 0, 128, () -> true));
        }
        assertEquals("original", Files.readString(saved.resolve("notes")));
        assertEquals("replacement", Files.readString(paper.resolve("notes")));
    }

    @Test void checksTheGrantWhileIdleAndStillAcceptsInputAfterMultipleChecks() throws Exception {
        Files.writeString(parent.resolve("input.cmd"), "@echo off\r\necho READY\r\nset /p v=\r\necho %v%\r\n", US_ASCII);
        var waiting = new AtomicBoolean();
        var checks = new CountDownLatch(2);
        try (var host = WindowsResearchProcess.author(parent, environment());
             var session = host.start("input.cmd", 0, 128, () -> {
                 if (waiting.get()) checks.countDown();
                 return true;
             })) {
            assertEquals("READY\r\n", session.read(5000).output());
            waiting.set(true);
            assertTrue(checks.await(5, TimeUnit.SECONDS));
            assertFalse(session.done());
            session.write("resumed\r\n");
            assertEquals("resumed\r\n", session.read(5000).output());
            var result = session.read(5000);
            assertEquals(0, result.exitCode());
            assertFalse(result.timedOut());
        }
    }

    @Test void revocationReapsDescendantsAndBlockedStdinWithoutPollingOrDeletingFiles() throws Exception {
        var script = Files.writeString(parent.resolve("busy.cmd"),
                "@echo off\r\necho READY\r\n:loop\r\ngoto loop\r\n", US_ASCII);
        var valid = new AtomicBoolean(true);
        try (var host = WindowsResearchProcess.author(parent, environment())) {
            try (var session = host.start("cmd /d /c busy.cmd", 0, 128, valid::get)) {
                assertEquals("READY\r\n", session.read(5000).output());
                session.write("x".repeat(256 * 1024));
                valid.set(false);
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (!session.done() && System.nanoTime() < until) Thread.sleep(20);
                assertTrue(session.done());
                valid.set(true);
                assertThrows(IOException.class, () -> session.read(0));
            }
            assertEquals("alive", execute(host, "echo alive"));
        }
        assertTrue(Files.isRegularFile(script));
    }

    @Test void closingAuthorCancelsABlockedGrantCheckEvenWithoutADeadline() throws Exception {
        var block = new AtomicBoolean();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var host = WindowsResearchProcess.author(parent, environment());
             var session = host.start("echo READY&set /p v=", 0, 128, () -> {
                 if (block.get()) {
                     entered.countDown();
                     try {
                         release.await();
                     } catch (InterruptedException cancelled) {
                         Thread.currentThread().interrupt();
                         return false;
                     }
                 }
                 return true;
             })) {
            assertEquals("READY\r\n", session.read(5000).output());
            block.set(true);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            host.close();
            assertTrue(session.done());
            assertTrue(Files.isDirectory(parent));
        } finally {
            release.countDown();
        }
    }
}
