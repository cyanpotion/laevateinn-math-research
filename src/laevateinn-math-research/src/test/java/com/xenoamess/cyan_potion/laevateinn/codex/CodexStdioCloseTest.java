package com.xenoamess.cyan_potion.laevateinn.codex;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CodexStdioCloseTest {
    @TempDir Path directory;

    @Test
    void stdinEofLetsServerFinishCleanupBeforeCloseReturns() throws Exception {
        var process = launch(directory, "graceful");
        try (var rpc = new CodexStdio(process)) {
            rpc.event(TimeUnit.SECONDS.toNanos(10));
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor(Duration.ofSeconds(2));
        }
        assertTrue(Files.exists(directory.resolve("finished")));
    }

    @Test
    void cancellationWaitsForOwnedServerAndChildAndRestoresInterrupt() throws Exception {
        var process = launch(directory, "stubborn");
        var rpc = new CodexStdio(process);
        ProcessHandle child = null;
        try {
            rpc.event(TimeUnit.SECONDS.toNanos(10));
            child = process.children().findFirst().orElseThrow();
            Thread.currentThread().interrupt();
            try {
                rpc.close();
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
            assertFalse(process.isAlive());
            assertFalse(child.isAlive());
            rpc.close();
        } finally {
            if (child != null && child.isAlive()) child.destroyForcibly();
            if (process.isAlive()) process.destroyForcibly().waitFor(Duration.ofSeconds(2));
        }
    }

    @Test
    void interruptingPartialHandshakeRestoresInterruptAndReapsProcess() throws Exception {
        var process = launch(directory, "partial");
        try (var rpc = new CodexStdio(process)) {
            var pending = new FutureTask<>(() -> {
                assertThrows(InterruptedIOException.class, () -> rpc.request("initialize", Map.of()));
                return Thread.currentThread().isInterrupted();
            });
            Thread worker = Thread.startVirtualThread(pending);
            waitForFile(directory.resolve("partial"));
            worker.interrupt();
            assertTrue(pending.get(6, TimeUnit.SECONDS));
            assertFalse(process.isAlive());
        } finally {
            reap(process.toHandle());
        }
    }

    @Test
    void stalledHandshakeHasADeadlineEvenWhenTheWritePipeIsFull() throws Exception {
        for (String input : List.of("small", "x".repeat(1024 * 1024))) {
            var process = launch(directory, "silent");
            try (var rpc = new CodexStdio(process, Duration.ofMillis(300))) {
                var pending = new FutureTask<>(() -> assertThrows(IOException.class,
                        () -> rpc.request("initialize", Map.of("synthetic", input))));
                Thread.startVirtualThread(pending);
                pending.get(6, TimeUnit.SECONDS);
                assertFalse(process.isAlive());
            } finally {
                reap(process.toHandle());
            }
        }
    }

    @Test
    void normalVersionProbeExitsWithBoundedOutput() throws Exception {
        var process = launch(directory, "version");
        try {
            CodexProcess.checkVersion(process, Duration.ofSeconds(5));
            assertFalse(process.isAlive());
        } finally {
            reap(process.toHandle());
        }
    }

    @Test
    void interruptedVersionProbeReapsThreeGenerationsAndRestoresTheFlag() throws Exception {
        var process = launch(directory, "orphan");
        List<ProcessHandle> children = tree(directory);
        try {
            Thread.currentThread().interrupt();
            try {
                assertThrows(InterruptedIOException.class,
                        () -> CodexProcess.checkVersion(process, Duration.ofSeconds(5)));
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
            assertFalse(process.isAlive());
            assertFalse(children.stream().anyMatch(ProcessHandle::isAlive));
        } finally {
            children.forEach(CodexStdioCloseTest::reap);
            reap(process.toHandle());
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS) // Retained parent IDs let Windows identify descendants after exit.
    void versionCheckCannotWaitOnInheritedPipesAfterParentExits() throws Exception {
        var process = launch(directory, "orphan");
        List<ProcessHandle> children = tree(directory);
        try {
            Files.createFile(directory.resolve("release"));
            assertTrue(process.waitFor(Duration.ofSeconds(5)));
            var pending = new FutureTask<>(() -> assertThrows(IOException.class,
                    () -> CodexProcess.checkVersion(process, Duration.ofMillis(300))));
            Thread.startVirtualThread(pending);
            pending.get(6, TimeUnit.SECONDS);
            assertFalse(children.stream().anyMatch(ProcessHandle::isAlive));
        } finally {
            children.forEach(CodexStdioCloseTest::reap);
            reap(process.toHandle());
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void closeAfterServerExitAlsoReapsPipeHoldingChildAndGrandchild() throws Exception {
        var process = launch(directory, "orphan");
        List<ProcessHandle> children = tree(directory);
        try (var rpc = new CodexStdio(process)) {
            Files.createFile(directory.resolve("release"));
            assertTrue(process.waitFor(Duration.ofSeconds(5)));
            rpc.close();
            assertFalse(children.stream().anyMatch(ProcessHandle::isAlive));
        } finally {
            children.forEach(CodexStdioCloseTest::reap);
            reap(process.toHandle());
        }
    }

    private static void waitForFile(Path marker) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!Files.exists(marker) && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue(Files.exists(marker));
    }

    private static List<ProcessHandle> tree(Path directory) throws Exception {
        waitForFile(directory.resolve("ready"));
        return Files.readAllLines(directory.resolve("pids")).stream().mapToLong(Long::parseLong)
                .mapToObj(pid -> ProcessHandle.of(pid).orElseThrow()).toList();
    }

    private static void reap(ProcessHandle handle) {
        if (!handle.isAlive()) return;
        handle.destroyForcibly();
        try {
            handle.onExit().get(3, TimeUnit.SECONDS);
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }

    private static Process launch(Path directory, String mode) throws Exception {
        String classes = Path.of(Child.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        // Windows may retain a terminated grandchild's CWD handle briefly. Keep all fixture
        // data under @TempDir without pinning the directory JUnit must delete immediately.
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + directory, "-Duser.home=" + directory,
                "-cp", classes, Child.class.getName(), mode).directory(directory.getParent().toFile());
        if (mode.equals("holder") || mode.equals("leaf")) builder.inheritIO();
        var env = builder.environment();
        String windowsRoot = env.get("SystemRoot");
        env.clear();
        if (windowsRoot != null) env.put("SystemRoot", windowsRoot);
        for (String key : new String[]{"TEMP", "TMP", "TMPDIR"}) env.put(key, directory.toString());
        return builder.start();
    }

    /** Local stand-in for a server that needs a moment to release its files or ignores EOF. */
    public static class Child {
        public static void main(String[] args) throws Exception {
            Path directory = Path.of(System.getProperty("java.io.tmpdir"));
            switch (args[0]) {
                case "version" -> {
                    System.out.println("codex-cli " + CodexAppServer.REQUIRED_VERSION);
                    return;
                }
                case "partial" -> {
                    System.in.read();
                    System.out.print("{\"id\":1,\"result\":");
                    System.out.flush();
                    Files.createFile(directory.resolve("partial"));
                    Thread.sleep(20_000);
                    return;
                }
                case "orphan" -> {
                    launch(directory, "holder");
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
                    while (!Files.exists(directory.resolve("release")) && System.nanoTime() < deadline) Thread.sleep(10);
                    System.out.print("codex-cli ");
                    System.out.flush();
                    return;
                }
                case "holder" -> {
                    var leaf = launch(directory, "leaf");
                    Files.write(directory.resolve("pids"), List.of(Long.toString(ProcessHandle.current().pid()),
                            Long.toString(leaf.pid())));
                    Files.createFile(directory.resolve("ready"));
                    Thread.sleep(20_000);
                    return;
                }
                case "leaf", "silent" -> {
                    Thread.sleep(20_000);
                    return;
                }
                default -> { }
            }
            if ("stubborn".equals(args[0])) launch(directory, "sleeper");
            System.out.println("{\"method\":\"error\"}");
            if ("graceful".equals(args[0])) {
                System.in.readAllBytes();
                Thread.sleep(60);
                Files.createFile(directory.resolve("finished"));
            } else {
                Thread.sleep(20_000);
            }
        }
    }
}
