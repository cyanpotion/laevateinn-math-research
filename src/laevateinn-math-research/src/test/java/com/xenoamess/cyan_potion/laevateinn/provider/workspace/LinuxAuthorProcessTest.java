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
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class LinuxAuthorProcessTest {
    @TempDir Path temp;

    @Test void usesOnlyTheGivenEnvironmentAndKeepsThePaperDirectory() throws Exception {
        Path root = Files.createDirectory(temp.resolve("paper directory"));
        Path existing = Files.writeString(root.resolve("keep"), "draft");
        var env = new HashMap<>(Map.of("LANG", "C.UTF-8", "http_proxy", "http://127.0.0.1:8111"));
        String command = "printf '%s' '--'; echo \"$HOME\"\nexit 17";
        try (var process = LinuxAuthorProcess.author(root, env)) {
            env.put("SECRET", "late");
            var builder = process.builder(command);
            assertEquals(root.toFile(), builder.directory());
            assertEquals(Map.of("LANG", "C.UTF-8", "http_proxy", "http://127.0.0.1:8111"), builder.environment());
            assertTrue(builder.redirectErrorStream());
            var args = builder.command();
            assertEquals(List.of("/usr/bin/setsid", "/bin/sh", "-ec"), args.subList(0, 3));
            assertTrue(args.get(3).contains("printf '\\001'"));
            assertTrue(args.get(3).contains("exec /bin/sh -c -- \"$1\""));
            assertEquals(List.of("author", command), args.subList(4, args.size()));
            process.close();
            assertThrows(IOException.class, () -> process.start("true", 0, 16, () -> true));
        }
        assertEquals("draft", Files.readString(existing));
    }

    @Test void invalidArgumentsRevocationAndReplacementCannotStartCommands() throws Exception {
        Path root = Files.createDirectory(temp.resolve("paper"));
        assertThrows(IOException.class, () -> LinuxAuthorProcess.author(root.resolve("missing"), Map.of()));
        assertThrows(IOException.class, () -> LinuxAuthorProcess.author(Files.createFile(temp.resolve("file")), Map.of()));
        try (var process = LinuxAuthorProcess.author(root, Map.of())) {
            assertThrows(IOException.class, () -> process.start("true", -1, 128, () -> true));
            assertThrows(IOException.class, () -> process.start("true", 0, -1, () -> true));
            assertThrows(IOException.class, () -> process.start("bad\0cmd", 0, 128, () -> true));
            assertThrows(IOException.class, () -> process.start("true", 0, 128, () -> false));
            assertThrows(IOException.class, () -> process.start("true", 0, 128, () -> { throw new IllegalStateException(); }));
            Thread.currentThread().interrupt();
            try { assertThrows(InterruptedException.class, () -> process.start("true", 0, 128, () -> true)); }
            finally { Thread.interrupted(); }
            Files.move(root, temp.resolve("original"));
            Files.createDirectory(root);
            assertThrows(IOException.class, () -> process.start("true", 0, 128, () -> true));
        }
        assertTrue(Files.isDirectory(root));
        assertTrue(Files.isDirectory(temp.resolve("original")));
    }

    private static WorkspaceSession.Update finish(WorkspaceSession session) throws Exception {
        var output = new StringBuilder();
        for (;;) {
            var frame = session.read(1000);
            output.append(frame.output());
            if (frame.exitCode() != null)
                return new WorkspaceSession.Update(output.toString(), frame.exitCode(), frame.timedOut(), frame.truncated());
        }
    }

    @Test @EnabledOnOs(OS.LINUX)
    void usesTheUserNetworkAndFilesAndAcceptsStdinAcrossCommands() throws Exception {
        Path root = Files.createDirectory(temp.resolve("paper"));
        Files.writeString(temp.resolve("outside"), "normal user");
        var env = Map.of("PATH", "/usr/bin:/bin", "LANG", "C.UTF-8", "HOME", temp.toString());
        try (var process = LinuxAuthorProcess.author(root, env)) {
            try (var session = process.start("cat ../outside > note && readlink /proc/self/ns/net", 0, 256, () -> true)) {
                var network = Files.readSymbolicLink(Path.of("/proc/self/ns/net"));
                assertEquals(new WorkspaceSession.Update(network + "\n", 0, false, false), finish(session));
            }
            try (var session = process.start("cat >> note; cat note; exit 17", 0, 128, () -> true)) {
                assertThrows(IOException.class, () -> process.start("true", 0, 128, () -> true));
                session.write(" input");
                session.endInput();
                assertEquals(new WorkspaceSession.Update("normal user input", 17, false, false), finish(session));
            }
        }
        assertEquals("normal user input", Files.readString(root.resolve("note")));
    }

    @ParameterizedTest @EnabledOnOs(OS.LINUX)
    @ValueSource(strings = {"exit", "revoke", "close", "timeout"})
    void stopsBackgroundJobsEvenAfterTheShellExits(String action) throws Exception {
        var allowed = new AtomicBoolean(true);
        String command = "(sleep 3; touch leaked) & printf R; " + (action.equals("exit") ? "exit 7" : "wait");
        try (var process = LinuxAuthorProcess.author(temp, Map.of("PATH", "/usr/bin:/bin"));
             var session = process.start(command, action.equals("timeout") ? 1000 : 0, 128, allowed::get)) {
            var start = session.read(5000);
            assertEquals("R", start.output());
            switch (action) {
                case "exit" -> assertEquals(7, start.exitCode() == null ? finish(session).exitCode() : start.exitCode());
                case "revoke" -> {
                    allowed.set(false);
                    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
                    while (!session.done() && System.nanoTime() - end < 0) Thread.sleep(25);
                    assertTrue(session.done());
                    assertThrows(IOException.class, () -> session.read(0));
                }
                case "close" -> process.close();
                case "timeout" -> assertTrue(start.timedOut() || finish(session).timedOut());
                default -> fail();
            }
            assertTrue(session.done());
        }
        Thread.sleep(3200);
        assertFalse(Files.exists(temp.resolve("leaked")));
    }
}
