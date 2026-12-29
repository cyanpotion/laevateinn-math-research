package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
@Timeout(20)
class WindowsInteractiveSessionTest {
    private static final String COMMAND = "cmd.exe /d /q /c compute.cmd";
    private static final String SPIN = """
            echo READY
            :again
            goto again
            """;
    @TempDir Path parent;

    private static void script(WindowsResearchProcess host, String body) throws IOException {
        Files.writeString(host.workspace().resolve("compute.cmd"),
                "@echo off\r\n" + body.replace("\n", "\r\n"), US_ASCII);
    }

    private static void expect(WorkspaceSession session, String text) throws Exception {
        var live = session.read(5000);
        assertEquals(text + "\r\n", live.output());
        assertNull(live.exitCode());
        assertFalse(live.truncated());
        assertFalse(live.timedOut());
    }

    private static WorkspaceSession.Update finish(WorkspaceSession session, String expected) throws Exception {
        var output = new StringBuilder();
        for (;;) {
            var frame = session.read(5000);
            output.append(frame.output());
            if (frame.exitCode() == null) continue;
            assertTrue(session.done());
            assertEquals(expected, output.toString());
            assertEquals("", session.read(0).output());
            return frame;
        }
    }

    @Test void exchangesMultipleInputsAndDrainsMergedOutputBeforeFinalStatus() throws Exception {
        try (var host = WindowsResearchProcess.create(parent)) {
            script(host, """
                    echo READY
                    set /p a=
                    set /a b=a*2
                    echo FIRST=%b%
                    set /p c=
                    set /a d=b+c
                    echo TOTAL=%d%
                    echo STDERR 1>&2
                    exit /b 7
                    """);
            try (var session = host.start(COMMAND, 10000, 1024, () -> true)) {
                expect(session, "READY");
                assertFalse(session.done());
                assertThrows(IOException.class, () -> host.start("echo stale", 1000, 128, () -> true));
                assertThrows(IOException.class, () -> host.run("echo stale", 1000, 128));
                session.write("");
                assertEquals("", session.read(40).output());
                session.write("17\r\n");
                expect(session, "FIRST=34");
                session.write("8\r\n");
                var exit = finish(session, "TOTAL=42\r\nSTDERR \r\n");
                assertEquals(7, exit.exitCode());
                assertFalse(exit.timedOut());
                assertFalse(exit.truncated());
            }
            assertThrows(IOException.class, () -> host.runVerifier(List.of("lean.exe", "--version"), 1000, 128));
            assertEquals(0, host.run("echo alive", 3000, 128).exitCode());
        }
    }

    @Test void sendsLiteralInputAndClosesStdinAfterPendingWrites() throws Exception {
        try (var host = WindowsResearchProcess.create(parent)) {
            script(host, """
                    set /p literal=
                    set literal
                    set /p eof=
                    if defined eof exit /b 1
                    echo DONE
                    """);
            try (var session = host.start(COMMAND, 5000, 1024, () -> true)) {
                session.write("a & echo leaked>outside.txt\r\n");
                session.endInput();
                var exit = finish(session, "literal=a & echo leaked>outside.txt\r\nDONE\r\n");
                assertEquals(0, exit.exitCode());
                assertTrue(Files.notExists(host.workspace().resolve("outside.txt")));
            }
        }
    }

    @Test void carriesPartialUtf8AcrossPollsAndAppliesOneOutputLimitToTheEntireJob() throws Exception {
        try (var host = WindowsResearchProcess.create(parent)) {
            byte[] bytes = "式".getBytes(UTF_8);
            Files.write(host.workspace().resolve("part1"), new byte[]{'A', bytes[0]});
            Files.write(host.workspace().resolve("part2"), new byte[]{bytes[1], bytes[2], 'B', 'C'});
            script(host, """
                    type part1
                    set /p go=
                    type part2
                    """);
            try (var session = host.start(COMMAND, 5000, 5, () -> true)) {
                assertEquals("A", session.read(3000).output());
                assertEquals("", session.read(30).output());
                session.write("go\r\n");
                var exit = finish(session, "式B");
                assertEquals(0, exit.exitCode());
                assertTrue(exit.truncated());
            }
        }
    }

    @Test void idleRevocationReapsEveryProcessEvenIfNoCallerIsPolling() throws Exception {
        Path copy;
        try (var host = WindowsResearchProcess.create(parent)) {
            copy = host.workspace();
            script(host, "echo READY\nset /p value=\n");
            assertThrows(IOException.class, () -> host.start(COMMAND, 1000, 128, () -> false));
            var grant = new AtomicBoolean(true);
            try (var session = host.start(COMMAND, 12000, 128, grant::get)) {
                expect(session, "READY");
                grant.set(false);
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
                while (!session.done() && System.nanoTime() < until) Thread.sleep(20);
                assertTrue(session.done());
                grant.set(true);
                assertThrows(IOException.class, () -> session.read(0));
                assertThrows(IOException.class, () -> session.write("forbidden\r\n"));
            }
        }
        assertTrue(Files.notExists(copy));
    }

    @Test void cancellationReapsJobEvenWhileBackgroundGrantCheckIsBlocked() throws Exception {
        var block = new AtomicBoolean();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var host = WindowsResearchProcess.create(parent)) {
            script(host, SPIN);
            try (var session = host.start(COMMAND, 15000, 128, () -> {
                if (block.get()) {
                    entered.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
                return true;
            })) {
                expect(session, "READY");
                session.write("x".repeat(256 * 1024));
                block.set(true);
                assertTrue(entered.await(4, TimeUnit.SECONDS));
                session.close();
                assertTrue(session.done());
                assertEquals(0, host.run("echo alive", 3000, 128).exitCode());
            } finally {
                release.countDown();
            }
        }
    }

    @Test void invalidAuthorizationOnWriteStopsEvenAnAlreadyBlockedPipe() throws Exception {
        try (var host = WindowsResearchProcess.create(parent)) {
            script(host, SPIN);
            var grant = new AtomicBoolean(true);
            try (var session = host.start(COMMAND, 12000, 128, () -> {
                if (!grant.get()) throw new IllegalStateException("private");
                return true;
            })) {
                expect(session, "READY");
                session.write("x".repeat(256 * 1024));
                assertEquals("", session.read(50).output());
                grant.set(false);
                var failure = assertThrows(IOException.class, () -> session.write("y"));
                assertFalse(failure.toString().contains("private"));
                assertTrue(session.done());
            }
            assertEquals(0, host.run("echo alive", 3000, 128).exitCode());
        }
    }

    @Test void timeoutBreaksBlockedStdinAndPreservesAllOutput() throws Exception {
        try (var host = WindowsResearchProcess.create(parent)) {
            script(host, SPIN);
            try (var session = host.start(COMMAND, 1500, 128, () -> true)) {
                session.write("x".repeat(256 * 1024));
                var exit = finish(session, "READY\r\n");
                assertEquals(-1, exit.exitCode());
                assertTrue(exit.timedOut());
            }
        }
    }

    @Test void interruptedReadWaitsForCleanupOfBlockedWriterAndDescendants() throws Exception {
        try (var host = WindowsResearchProcess.create(parent)) {
            script(host, SPIN);
            try (var session = host.start(COMMAND, 15000, 128, () -> true)) {
                expect(session, "READY");
                session.write("x".repeat(256 * 1024));
                var entered = new CountDownLatch(1);
                var result = new AtomicReference<Exception>();
                var reader = Thread.ofPlatform().start(() -> {
                    entered.countDown();
                    try {
                        session.read(10000);
                    } catch (Exception failure) {
                        result.set(failure);
                    }
                });
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                Thread.sleep(50);
                reader.interrupt();
                reader.join(7000);
                assertFalse(reader.isAlive());
                assertInstanceOf(InterruptedException.class, result.get());
                assertTrue(session.done());
                assertEquals(0, host.run("echo alive", 3000, 128).exitCode());
            }
        }
    }

    @Test void closingWorkspaceCancelsSessionBeforeDeletingItsFilesAndRestoresInterruption() throws Exception {
        Path copy;
        try (var host = WindowsResearchProcess.create(parent)) {
            copy = host.workspace();
            script(host, SPIN);
            try (var session = host.start(COMMAND, 15000, 128, () -> true)) {
                expect(session, "READY");
                session.write("x".repeat(256 * 1024));
                assertNull(session.read(50).exitCode());
                Thread.currentThread().interrupt();
                try {
                    host.close();
                    assertTrue(Thread.currentThread().isInterrupted());
                } finally {
                    Thread.interrupted();
                }
                assertTrue(session.done());
                assertThrows(IOException.class, () -> session.read(0));
                assertTrue(Files.notExists(copy));
            }
        }
    }
}
