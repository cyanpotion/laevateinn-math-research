package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class LinuxWorkspaceSessionTest {
    @TempDir Path temp;

    /** Fixed Java pipe fixture only. No shell or production launcher is used for these tests. */
    public static final class Peer {
        public static void main(String[] args) throws Exception {
            if (args[0].equals("setup-error")) {
                System.err.print("host path /private\n\001untrusted");
                return;
            }
            System.out.write(1);
            System.out.write('R');
            byte[] symbol = "🌿".getBytes(UTF_8);
            if (args[0].equals("split")) System.out.write(symbol, 0, 2);
            System.out.flush();
            switch (args[0]) {
                case "echo" -> {
                    System.in.transferTo(System.out);
                    System.exit(7);
                }
                case "split" -> {
                    if (System.in.read() != 'y') throw new IOException();
                    System.out.write(symbol, 2, 2);
                    System.out.write("树".getBytes(UTF_8));
                    System.out.write(new byte[1 << 20]);
                }
                case "blocked" -> Thread.sleep(30_000);
                default -> throw new IOException();
            }
        }
    }

    private Process peer(String mode) throws Exception {
        var java = Path.of(System.getProperty("java.home"), "bin", "java");
        var tests = Path.of(Peer.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var builder = new ProcessBuilder(java.toString(), "-XX:-UsePerfData", "-Djava.io.tmpdir=" + temp,
                "-Duser.home=" + temp, "-cp", tests.toString(), Peer.class.getName(), mode)
                .directory(temp.toFile()).redirectErrorStream(true);
        var env = builder.environment();
        env.clear();
        for (String key : List.of("TEMP", "TMP", "TMPDIR")) env.put(key, temp.toString());
        return builder.start();
    }

    private static void ready(WorkspaceSession session) throws Exception {
        var first = session.read(5000);
        assertNull(first.exitCode());
        assertEquals("R", first.output());
    }

    private static WorkspaceSession.Update finish(WorkspaceSession session) throws Exception {
        var text = new StringBuilder();
        while (true) {
            var frame = session.read(1000);
            text.append(frame.output());
            if (frame.exitCode() != null) {
                assertTrue(session.done());
                return new WorkspaceSession.Update(text.toString(), frame.exitCode(), frame.timedOut(), frame.truncated());
            }
        }
    }

    @Test void fifoInputDoesNotAddLineBreaksAndEofStillLeavesOutputToRead() throws Exception {
        var child = peer("echo");
        try (var session = new LinuxWorkspaceSession(child, 10_000, 128, () -> true)) {
            ready(session);
            assertEquals(new WorkspaceSession.Update("", null, false, false), session.read(0));
            session.write("tree");
            session.write("🌿\n树");
            session.endInput();
            assertThrows(IOException.class, () -> session.write("late"));
            assertEquals(new WorkspaceSession.Update("tree🌿\n树", 7, false, false), finish(session));
            assertEquals("", session.read(0).output());
        }
        assertFalse(child.isAlive());
    }

    @Test void splitUtf8CarriesAcrossFramesAndTheByteLimitAppliesOnce() throws Exception {
        var child = peer("split");
        try (var session = new LinuxWorkspaceSession(child, 10_000, 6, () -> true)) {
            ready(session);
            assertEquals("", session.read(30).output());
            session.write("y");
            // The first frame consumed one byte, leaving just one byte of the second symbol.
            assertEquals(new WorkspaceSession.Update("🌿?", 0, false, true), finish(session));
        }
        assertFalse(child.isAlive());
    }

    @Test void earlyInputAndEofSurviveSetupEvenWithNoOutputAllowance() throws Exception {
        var child = peer("echo");
        try (var session = new LinuxWorkspaceSession(child, 10_000, 0, () -> true)) {
            session.write("test");
            session.endInput();
            assertEquals(new WorkspaceSession.Update("", 7, false, true), finish(session));
        }
    }

    @Test void setupFailureCannotBeMistakenForAnIsolatedCommand() throws Exception {
        var child = peer("setup-error");
        try (var session = new LinuxWorkspaceSession(child, 10_000, 1024, () -> true)) {
            IOException failure = assertThrows(IOException.class, () -> finish(session));
            assertFalse(failure.getMessage().contains("private"));
        }
    }

    @Test void zeroTimeoutRechecksWhileIdleAndRunsTheCleanupHookEvenOnNormalExit() throws Exception {
        var rechecked = new CountDownLatch(1);
        var stopped = new AtomicBoolean();
        var child = peer("echo");
        try (var session = new LinuxWorkspaceSession(child, 0, 128, () -> {
            rechecked.countDown();
            return true;
        }, process -> {
            stopped.set(true);
            LinuxResearchProcess.stop(process);
        }, "startup failed")) {
            assertTrue(rechecked.await(4, TimeUnit.SECONDS));
            assertTrue(child.isAlive());
            ready(session);
            session.write("after idle");
            session.endInput();
            assertEquals(new WorkspaceSession.Update("after idle", 7, false, false), finish(session));
            assertTrue(stopped.get());
        }
        assertFalse(child.isAlive());
    }

    @Test void blockedWriterDoesNotPreventTimeoutOrCancellation() throws Exception {
        for (boolean cancel : List.of(true, false)) {
            var child = peer("blocked");
            try (var session = new LinuxWorkspaceSession(child, cancel ? 0 : 3000, 128, () -> true)) {
                ready(session);
                session.write("x".repeat(Math.min(1 << 20, ResearchTools.REPLY_BUFFER)));
                session.endInput();
                Thread.sleep(100);
                assertTrue(child.isAlive());
                if (!cancel) {
                    assertEquals(new WorkspaceSession.Update("", -1, true, false), finish(session));
                }
                session.close();
                assertTrue(session.done());
                assertFalse(child.isAlive());
            }
        }
    }

    @ParameterizedTest @ValueSource(ints = {0, 15_000})
    void revocationIsObservedWithoutAnotherPoll(int timeout) throws Exception {
        var allowed = new AtomicBoolean(true);
        var child = peer("blocked");
        try (var session = new LinuxWorkspaceSession(child, timeout, 128, allowed::get)) {
            ready(session);
            allowed.set(false);
            assertTrue(child.waitFor(4, TimeUnit.SECONDS));
            allowed.set(true);
            assertThrows(IOException.class, () -> session.read(0));
            assertThrows(IOException.class, () -> session.write("late"));
        }
    }

    @Test void throwingAuthorizationOnWriteStopsTheChildBeforeRejectingInput() throws Exception {
        var allowed = new AtomicBoolean(true);
        var child = peer("blocked");
        try (var session = new LinuxWorkspaceSession(child, 15_000, 128, () -> {
            if (!allowed.get()) throw new IllegalStateException("private");
            return true;
        })) {
            ready(session);
            session.write("a".repeat(Math.min(256 * 1024, ResearchTools.REPLY_BUFFER)));
            allowed.set(false);
            var failure = assertThrows(IOException.class, () -> session.write("late"));
            assertFalse(failure.toString().contains("private"));
            assertTrue(session.done());
            assertFalse(child.isAlive());
        }
    }

    @Test void closePreservesInterruptionAndAllowsNoFurtherReads() throws Exception {
        var child = peer("blocked");
        try (var session = new LinuxWorkspaceSession(child, 15_000, 128, () -> true)) {
            ready(session);
            Thread.currentThread().interrupt();
            try {
                session.close();
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
            assertTrue(session.done());
            assertFalse(child.isAlive());
            assertThrows(IOException.class, () -> session.read(0));
        }
    }

    @Test void interruptedPollCancelsAndJoinsBeforeReturning() throws Exception {
        var child = peer("blocked");
        try (var session = new LinuxWorkspaceSession(child, 15_000, 128, () -> true)) {
            ready(session);
            var task = new FutureTask<>(() -> session.read(10_000));
            var caller = Thread.startVirtualThread(task);
            Thread.sleep(100);
            caller.interrupt();
            var error = assertThrows(ExecutionException.class, () -> task.get(4, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, error.getCause());
            assertTrue(session.done());
            assertFalse(child.isAlive());
        }
    }

    @Test void invalidAndCancelledStartsCannotLaunch() throws Exception {
        try (var copy = LinuxResearchProcess.create(temp)) {
            assertThrows(IOException.class, () -> copy.start("echo test", 1000, 1, () -> false));
            assertThrows(IOException.class, () -> copy.start("true", 1000, 1, () -> {
                throw new IllegalStateException("private");
            }));
            assertThrows(IOException.class, () -> copy.start("echo\0x", 1000, 1, () -> true));
            assertThrows(IOException.class, () -> copy.start("true", 0, 1, () -> true));
            assertThrows(IOException.class, () -> copy.start("true", 1000, -1, () -> true));
            Thread.currentThread().interrupt();
            try { assertThrows(InterruptedException.class, () -> copy.start("true", 100, 1, () -> true)); }
            finally { Thread.interrupted(); }
        }
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void interactiveLaunchHasNoHostFallback() throws Exception {
        var proxy = new NetworkProxy(temp);
        proxy.save("直连");
        try (var offline = LinuxResearchProcess.create(temp);
             var online = LinuxResearchProcess.create(temp, proxy)) {
            for (var copy : List.of(offline, online)) {
                var failure = assertThrows(IOException.class, () -> copy.start("echo private", 100, 10, () -> true));
                assertEquals(LinuxResearchProcess.UNAVAILABLE, failure.getMessage());
            }
        }
    }

    @Test @EnabledOnOs(OS.LINUX)
    @EnabledIfSystemProperty(named = "laevateinn.test.linuxResearch", matches = "true")
    void ordinaryAndInteractiveCommandsCanReachTheConfiguredProxyInsideBubblewrap() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                byte[] body = exchange.getRequestURI().toString().getBytes(UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var proxy = new NetworkProxy(temp);
            proxy.save("127.0.0.1:" + server.getAddress().getPort());
            try (var copy = LinuxResearchProcess.create(temp, proxy)) {
                String request = """
                        set -eu
                        test ! -e /etc/passwd
                        test ! -e /etc/ssl/private
                        test -r /etc/resolv.conf
                        test ! -w /etc/resolv.conf
                        test "$http_proxy" = "$https_proxy"
                        curl -q -fsS --max-time 3 http://research.invalid/""";
                assertEquals(new LinuxResearchProcess.Result(0, "http://research.invalid/run", false, false),
                        copy.run(request + "run", 5000, 512));
                try (var session = copy.start("read path\n" + request + "\"$path\"", 5000, 512, () -> true)) {
                    session.write("interactive\n");
                    session.endInput();
                    assertEquals(new WorkspaceSession.Update("http://research.invalid/interactive", 0, false, false),
                            finish(session));
                }
            }
        } finally {
            server.stop(0);
        }
    }

    @Test @EnabledOnOs(OS.LINUX)
    @EnabledIfSystemProperty(named = "laevateinn.test.linuxResearch", matches = "true")
    void onlyOneBubblewrapNamespaceCanUseTheCopyAndClosingKillsItsChildren() throws Exception {
        try (var copy = LinuxResearchProcess.create(temp)) {
            try (var session = copy.start("printf R; cat", 10_000, 128, () -> true)) {
                ready(session);
                assertThrows(IOException.class, () -> copy.run("true", 100, 128));
                assertThrows(IOException.class, () -> copy.start("true", 100, 128, () -> true));
                session.write("树");
                session.endInput();
                assertEquals(new WorkspaceSession.Update("树", 0, false, false), finish(session));
            }
            assertEquals(0, copy.run("true", 5000, 128).exitCode());
            var session = copy.start("sleep 30 & printf R; wait", 35_000, 128, () -> true);
            ready(session);
            copy.close();
            assertTrue(session.done());
            assertFalse(Files.exists(copy.workspace()));
            assertThrows(IOException.class, () -> session.write("late"));
        }
    }
}
