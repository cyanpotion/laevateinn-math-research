package com.xenoamess.cyan_potion.laevateinn.codex;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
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

    private static Process launch(Path directory, String mode) throws Exception {
        String classes = Path.of(Child.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + directory, "-Duser.home=" + directory,
                "-cp", classes, Child.class.getName(), mode).directory(directory.toFile());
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
