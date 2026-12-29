package com.xenoamess.cyan_potion.laevateinn.formalization;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic tools only. Never select, start or stop an actual WSL distribution. */
@Timeout(20)
class ProofSandboxLifetimeTest {
    @TempDir Path work;

    public static class Probe {
        public static void main(String[] args) throws Exception {
            switch (args[0]) {
                case "exit" -> System.exit(124);
                case "blocked" -> Files.writeString(Path.of(args[1]), Long.toString(ProcessHandle.current().pid()));
                case "overflow" -> {
                    System.out.write(new byte[600_000]);
                    System.out.flush();
                }
                default -> throw new AssertionError();
            }
            Thread.sleep(30_000);
        }
    }

    private List<String> probe(String mode) throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin", File.separatorChar == '\\' ? "java.exe" : "java");
        Path classes = Path.of(Probe.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        return List.of(java.toString(), "-XX:ActiveProcessorCount=2", "-Djava.io.tmpdir=" + work,
                "-Duser.home=" + work, "-cp", classes.toString(), Probe.class.getName(), mode,
                work.resolve("ready").toString());
    }

    @Test void anOldStartTimeOnlyExhaustsAnExplicitDeadline() {
        long yesterday = System.nanoTime() - Duration.ofDays(1).toNanos();
        assertTrue(ProofSandbox.pollNanos(ProofSandbox.NO_DEADLINE, yesterday) > 0);
        assertTrue(ProofSandbox.pollNanos(Duration.ofMinutes(2), yesterday) <= 0);
    }

    @Test void anActualExitCodeIsNotAnInjectedTimeout() throws Exception {
        var result = ProofSandbox.execute(probe("exit"), new byte[0], ProofSandbox.NO_DEADLINE);
        assertEquals(124, result.exitCode());
        assertFalse(result.timedOut());
        assertFalse(result.ok());
        assertTrue(ProofSandbox.execute(probe("blocked"), new byte[0], Duration.ZERO).timedOut());
    }

    @Test void outputBudgetStillStopsAnUnboundedProducerBeforeItExits() {
        assertThrows(IOException.class,
                () -> ProofSandbox.execute(probe("overflow"), new byte[0], ProofSandbox.NO_DEADLINE));
    }

    @Test void cancellationReleasesAWriterBlockedOnUnconsumedInput() throws Exception {
        var blocked = probe("blocked");
        var task = new FutureTask<>(() -> ProofSandbox.execute(blocked, new byte[1024 * 1024], ProofSandbox.NO_DEADLINE));
        var worker = Thread.startVirtualThread(task);
        try {
            var marker = work.resolve("ready");
            while (!Files.exists(marker) || Files.size(marker) == 0) {
                if (task.isDone()) fail("tool stopped before indicating readiness");
                Thread.sleep(10);
            }
            var child = ProcessHandle.of(Long.parseLong(Files.readString(marker))).orElseThrow();
            worker.interrupt();
            var failure = assertThrows(ExecutionException.class, () -> task.get(5, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, failure.getCause());
            child.onExit().get(5, TimeUnit.SECONDS);
            assertFalse(child.isAlive());
        } finally {
            worker.interrupt();
        }
    }

    @Test @EnabledOnOs(OS.LINUX)
    void wslCommandFollowsTheClientPipeAndPreservesRealExitCodes() throws Exception {
        var args = ProofSandbox.wslArguments(new ProofEnvironment("Proof-24.04", "/opt/lean/4.22.0"));
        String script = args.get(args.size() - 2);
        for (int status : List.of(0, 43, -1)) {
            String command = status < 0 ? "exec /usr/bin/sleep 30" : "exit " + status;
            var builder = new ProcessBuilder("/bin/sh", "-ec", script, "local-replay",
                    "/bin/sh", "-ec", "printf 'ready\\n'; " + command);
            builder.environment().clear();
            var child = builder.directory(work.toFile()).redirectErrorStream(true).start();
            try {
                var pipe = child.getOutputStream();
                pipe.write("YWJj\n".repeat(6).getBytes(UTF_8));
                pipe.flush();
                assertEquals("ready", child.inputReader().readLine());
                if (status < 0) pipe.close();
                assertTrue(child.waitFor(5, TimeUnit.SECONDS));
                if (status < 0) assertNotEquals(0, child.exitValue());
                else assertEquals(status, child.exitValue());
                assertEquals("abc", Files.readString(work.resolve("Solution.lean")));
            } finally {
                child.descendants().forEach(ProcessHandle::destroyForcibly);
                child.destroyForcibly();
            }
        }
    }
}
