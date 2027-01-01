package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
class WindowsResearchProcessTest {
    @TempDir Path parent;

    @Test void exitingShellIsRequeriedWithoutUsingAnIncompleteProcessList() throws Exception {
        try (var arena = Arena.ofConfined()) {
            var reads = new AtomicInteger();
            long[] actual = WindowsResearchProcess.readJobProcessIds(arena, ids -> {
                boolean partial = reads.incrementAndGet() == 1;
                ids.set(JAVA_INT, 0, partial ? 2 : 1);
                ids.set(JAVA_INT, 4, 1);
                ids.set(JAVA_LONG, 8, partial ? 19 : 23);
            });
            assertArrayEquals(new long[]{23}, actual);
            assertEquals(2, reads.get());
        }
    }

    @Test void processListRetryIsBoundedAndDoesNotMaskNativeErrors() {
        try (var arena = Arena.ofConfined()) {
            var reads = new AtomicInteger();
            assertThrows(IOException.class, () -> WindowsResearchProcess.readJobProcessIds(arena, ids -> {
                reads.incrementAndGet();
                ids.set(JAVA_INT, 0, 1);
                ids.set(JAVA_INT, 4, 0);
            }));
            assertEquals(6, reads.get());
            IOException failure = new IOException("query failed");
            assertSame(failure, assertThrows(IOException.class,
                    () -> WindowsResearchProcess.readJobProcessIds(arena, ids -> { throw failure; })));
            assertThrows(IOException.class, () -> WindowsResearchProcess.readJobProcessIds(arena, ids -> {
                ids.set(JAVA_INT, 0, 65);
                ids.set(JAVA_INT, 4, 65);
            }));
        }
    }

    @Test void onlyTheNewCopyAndItsChildrenAreAccessible() throws Exception {
        Path secret = Files.createDirectory(parent.resolve("sibling")).resolve("in.txt");
        Files.writeString(secret, "outside");
        Path copy;
        try (var session = WindowsResearchProcess.create(parent)) {
            copy = session.workspace();
            Files.writeString(copy.resolve("in.txt"), "inside");
            assertEquals(0, session.run("mkdir sub && type in.txt > sub\\out.txt", 5000, 1024).exitCode());
            assertEquals("inside", Files.readString(copy.resolve("sub/out.txt")));
            assertEquals(0, session.run("echo temp>\"%TEMP%\\test.tmp\"", 5000, 128).exitCode());
            assertTrue(Files.exists(copy.resolve("Packages").resolve(copy.getFileName()).resolve("AC/Temp/test.tmp")));
            var hidden = session.run("type ..\\sibling\\in.txt", 5000, 1024);
            assertNotEquals(0, hidden.exitCode());
            assertFalse(hidden.output().contains("outside"));
            assertNotEquals(0, session.run("echo changed>..\\sibling\\in.txt", 5000, 1024).exitCode());
            assertEquals("outside", Files.readString(secret));
            var env = session.run("if defined USERNAME (echo leaked) else (echo clean)", 5000, 128);
            assertEquals("clean", env.output().strip());
            Path bin = Files.createDirectories(copy.resolve("tools/bin"));
            Files.copy(system("cmd.exe"), bin.resolve("local.exe"));
            assertEquals("nested", session.run("local.exe /d /c echo nested", 5000, 128).output().strip());
        }
        assertFalse(Files.exists(copy));
        assertTrue(Files.notExists(Path.of(System.getenv("LOCALAPPDATA"), "Packages", copy.getFileName().toString())));
        assertEquals("outside", Files.readString(secret));
    }

    @Test void onlineAuthorHasOnlyTheConfiguredProxyAndCannotActAsVerifier() throws Exception {
        var route = new NetworkProxy(parent);
        route.save("localhost:8111");
        Files.writeString(parent.resolve("private.txt"), "outside");
        try (var author = WindowsResearchProcess.create(parent, route)) {
            assertThrows(IOException.class, () -> author.runVerifier(java.util.List.of("lean.exe", "--version"), 5000, 2048));
            route.save("直连");
            var r = author.run("echo %http_proxy% %https_proxy%", 5000, 2048);
            assertEquals("http://localhost:8111 http://localhost:8111", r.output().strip());
            assertNotEquals(0, author.run("type ..\\private.txt", 5000, 2048).exitCode());
        }
        try (var offline = WindowsResearchProcess.create(parent)) {
            assertEquals("offline", offline.run("if defined https_proxy (echo bad) else (echo offline)",
                    5000, 2048).output().strip());
        }
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.network", matches = "true")
    void authorCanFetchPublicHttpsWithBothCommandTools() throws Exception {
        var route = new NetworkProxy(parent);
        route.save("直连");
        try (var work = PaperWorkspace.open(parent, "demo", "", () -> true, route)) {
            var grant = work.tools();
            var json = JsonNodeFactory.instance;
            String curl = "curl.exe -q -fsS --max-time 20 -I https://example.com/";
            var once = grant.call("one", "run_shell", json.objectNode().put("command", curl));
            assertTrue(once.startsWith("exit=0") && once.contains(" 200"), once);
            var interactive = grant.call("two", "exec_command", json.objectNode()
                    .put("cmd", curl).put("yield_time_ms", 30000));
            StringBuilder response = new StringBuilder(interactive);
            for (int i = 0; interactive.startsWith("session_id="); i++) {
                String id = interactive.lines().findFirst().orElseThrow().substring("session_id=".length());
                interactive = grant.call("poll" + i, "write_stdin", json.objectNode()
                        .put("session_id", id).put("chars", "").put("yield_time_ms", 30000));
                response.append(interactive);
            }
            assertTrue(interactive.startsWith("exit=0") && response.toString().contains(" 200"), response::toString);
        }
    }

    @Test void localhostIsBlockedEvenWhenReachableFromCaller() throws Exception {
        try (var listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             var session = WindowsResearchProcess.create(parent)) {
            String url = "http://127.0.0.1:" + listener.getLocalPort() + "/";
            String[] args = {system("curl.exe").toString(), "-q", "--noproxy", "*", "--max-time", "3",
                    "-sS", "--output", "NUL", url};
            var control = new ProcessBuilder(args).directory(parent.toFile());
            control.environment().clear();
            control.environment().put("SystemRoot", System.getenv("SystemRoot"));
            control.environment().put("TEMP", parent.toString());
            control.environment().put("TMP", parent.toString());
            listener.setSoTimeout(5000);
            var child = control.start();
            try (var socket = listener.accept()) {
                socket.getOutputStream().write("HTTP/1.0 204 No Content\r\n\r\n".getBytes());
                assertTrue(child.waitFor(5, TimeUnit.SECONDS));
                assertEquals(0, child.exitValue());
            } finally {
                child.destroyForcibly();
            }
            args[0]="curl.exe";
            args[args.length-2]="loopback.body";
            var blocked = session.run(String.join(" ", args), 5000, 512);
            assertFalse(blocked.timedOut());
            assertTrue(blocked.exitCode() == 7 || blocked.exitCode() == 28);
            listener.setSoTimeout(150);
            assertThrows(SocketTimeoutException.class, listener::accept);
        }
    }

    private static Path system(String file) {
        return Path.of(System.getenv("SystemRoot"), "System32", file);
    }

    @Test void truncatesMergedOutputAndPreservesExitCode() throws Exception {
        var session = WindowsResearchProcess.create(parent);
        try (session) {
            var result = session.run("echo err 1>&2 & echo out & exit /b 19", 5000, 256);
            assertEquals(19, result.exitCode());
            assertTrue(result.output().contains("err"));
            assertTrue(result.output().contains("out"));
            assertFalse(result.truncated());
            assertFalse(result.timedOut());
            assertFalse(result.toString().contains("err"));
            var big = session.run("for /L %i in (1,1,2000) do @echo abcdefghij", 5000, 129);
            assertEquals(129, big.output().length());
            assertTrue(big.truncated());
            assertFalse(big.timedOut());
            assertThrows(IOException.class, () -> session.run("echo bad\0", 1000, 10));
        }
        assertThrows(IOException.class, () -> session.run("echo bad", 1000, 10));
    }

    @Test void timeoutAndInterruptKillTheNestedShellBeforeReturn() throws Exception {
        try (var session = WindowsResearchProcess.create(parent)) {
            // The private executable identifies this test's nested shell even during parallel runs.
            Path shell = Files.copy(system("cmd.exe"), session.workspace().resolve("nested.exe"));
            stopNestedShell(session, shell, false);
            stopNestedShell(session, shell, true);
            assertEquals("alive", session.run("echo alive", 5000, 128).output().strip());
        }
    }

    private record Shells(ProcessHandle command, ProcessHandle nested) {}

    private static Shells awaitShells(Thread caller, Path shell, Path live) throws InterruptedException {
        // The script marker and the JVM's process tree are separate observations. Require
        // both live handles from this exact job before testing either termination path.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (caller.isAlive() && System.nanoTime() < deadline) {
            if (Files.exists(live)) {
                for (var command : ProcessHandle.current().children().toList()) {
                    var nested = command.children()
                            .filter(p -> p.info().command().map(Path::of).filter(shell::equals).isPresent())
                            .findFirst();
                    if (nested.isPresent() && command.isAlive() && nested.get().isAlive())
                        return new Shells(command, nested.get());
                }
            }
            Thread.sleep(10);
        }
        return fail("Did not observe a live shell and its nested.exe before termination, marker="
                + Files.exists(live) + ", caller alive=" + caller.isAlive());
    }

    private static void stopNestedShell(WindowsResearchProcess session, Path shell, boolean interrupt) throws Exception {
        Path script = Files.writeString(session.workspace().resolve("loop.cmd"),
                "@echo live>live.txt\r\n:spin\r\n@goto spin\r\n");
        Path live = session.workspace().resolve("live.txt");
        var thrown = new AtomicReference<Throwable>();
        var result = new AtomicReference<WindowsResearchProcess.Result>();
        Thread caller = Thread.ofVirtual().start(() -> {
            try {
                result.set(session.run("nested.exe /d /c loop.cmd", interrupt ? 30000 : 5000, 256));
            } catch (Throwable e) {
                thrown.set(e);
            }
        });
        Shells shells;
        try {
            shells = awaitShells(caller, shell, live);
        } finally {
            if (interrupt) caller.interrupt();
            caller.join(interrupt ? 5000 : 10000);
        }
        assertFalse(caller.isAlive());
        assertFalse(shells.command().isAlive(), "command shell still running after return");
        assertFalse(shells.nested().isAlive(), "nested shell still running after return");
        Files.delete(script);
        Files.delete(live);
        if (interrupt) {
            assertInstanceOf(InterruptedException.class, thrown.get());
            assertEquals(0, thrown.get().getSuppressed().length, "job cleanup failed during interruption");
        } else {
            assertNull(thrown.get());
            assertTrue(result.get().timedOut());
        }
    }

    @Test void closeStopsAnActiveJobBeforeRemovingItsFiles() throws Exception {
        var session = WindowsResearchProcess.create(parent);
        Path copy = session.workspace();
        var thrown = new AtomicReference<Throwable>();
        try (session) {
            Files.writeString(copy.resolve("loop.cmd"), "@echo live>live.txt\r\n:spin\r\n@goto spin\r\n");
            Thread caller = Thread.ofVirtual().start(() -> {
                try {
                    session.run("cmd /d /c loop.cmd", 30000, 128);
                } catch (Throwable e) {
                    thrown.set(e);
                }
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (Files.notExists(copy.resolve("live.txt")) && System.nanoTime() < deadline) Thread.sleep(10);
            assertTrue(Files.exists(copy.resolve("live.txt")));
            session.close();
            caller.join(5000);
            assertFalse(caller.isAlive());
            assertInstanceOf(IOException.class, thrown.get());
            assertFalse(Files.exists(copy));
        }
    }

    @Test void refusesAReplacementAndStillDeletesItsOwnProfile() throws Exception {
        var session = WindowsResearchProcess.create(parent);
        Path original = session.workspace();
        Path retained = parent.resolve("saved");
        try (session) {
            Files.move(original, retained);
            Files.createDirectory(original);
            Path marker = Files.writeString(original.resolve("retained.txt"), "outside");
            try {
                assertThrows(IOException.class, () -> session.run("echo unexpected", 1000, 128));
                assertThrows(IOException.class, session::close);
                assertEquals("outside", Files.readString(marker));
                assertTrue(Files.notExists(Path.of(System.getenv("LOCALAPPDATA"), "Packages",
                        original.getFileName().toString())));
            } finally {
                Files.delete(marker);
                Files.delete(original);
                Files.move(retained, original);
            }
        }
        assertFalse(Files.exists(original));
    }

    @Test void cleanupDeletesJunctionWithoutTouchingTarget() throws Exception {
        Path sibling = Files.createDirectory(parent.resolve("sibling"));
        Path marker = Files.writeString(sibling.resolve("retained.txt"), "outside");
        try (var session = WindowsResearchProcess.create(parent)) {
            var junction = new ProcessBuilder(system("cmd.exe").toString(), "/d", "/c",
                    "mklink", "/J", "alias", "..\\sibling").directory(session.workspace().toFile());
            junction.environment().clear();
            junction.environment().put("SystemRoot", System.getenv("SystemRoot"));
            junction.environment().put("TEMP", parent.toString());
            junction.environment().put("TMP", parent.toString());
            var child = junction.start();
            try {
                assertTrue(child.waitFor(5, TimeUnit.SECONDS));
                assertEquals(0, child.exitValue());
            } finally {
                child.destroyForcibly();
            }
            Path alias = session.workspace().resolve("alias");
            assertTrue(Files.isSameFile(alias, sibling));
            Path file = Files.writeString(session.workspace().resolve("readonly.txt"), "temporary");
            Files.setAttribute(file, "dos:readonly", true);
        }
        assertEquals("outside", Files.readString(marker));
    }
}
