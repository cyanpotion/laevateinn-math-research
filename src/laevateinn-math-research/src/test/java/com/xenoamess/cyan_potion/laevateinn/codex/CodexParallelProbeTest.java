package com.xenoamess.cyan_potion.laevateinn.codex;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Opt-in local stdio handshakes only. No personal profile, model turn, or tool execution. */
@Isolated
@EnabledIfSystemProperty(named = "laevateinn.codex.parallel", matches = "true")
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
class CodexParallelProbeTest {
    private static final int LANES = 8;

    private record Timing(long start, long finish) {}

    @Test
    @Timeout(value = 2, unit = TimeUnit.MINUTES)
    void parallelHandshakesReleaseProcessesAndPrivateDirectories(@TempDir Path temp, TestReporter report)
            throws Exception {
        Path supplied = Path.of(System.getProperty("laevateinn.codex.executable"));
        assertTrue(supplied.isAbsolute(), "Supply an absolute path to the trusted executable");
        Path executable = supplied.toRealPath();
        Path root = temp.toRealPath();
        var ready = new CyclicBarrier(LANES);
        var baseline = children(executable);
        var observed = new HashSet<ProcessHandle>();
        var times = new ArrayList<Timing>();
        int sampledPeak = 0;
        try (var workers = Executors.newFixedThreadPool(LANES)) {
            var tasks = new ArrayList<Future<Timing>>();
            for (int lane = 0; lane < LANES; lane++) {
                Path directory = Files.createDirectory(root.resolve("probe-" + lane));
                tasks.add(workers.submit(() -> {
                    ready.await(30, TimeUnit.SECONDS);
                    long start = System.nanoTime();
                    String agent = CodexAppServer.probe(executable, directory);
                    long finish = System.nanoTime();
                    assertTrue(agent.contains("/" + CodexAppServer.REQUIRED_VERSION + " "));
                    for (String name : List.of("codex-home", "profile", "work", "tmp")) {
                        Path privatePath = directory.resolve(name);
                        assertTrue(Files.isDirectory(privatePath));
                        assertEquals(privatePath, privatePath.toRealPath());
                    }
                    assertTrue(Files.notExists(directory.resolve("codex-home/auth.json")));
                    return new Timing(start, finish);
                }));
            }
            while (tasks.stream().anyMatch(task -> !task.isDone())) {
                var active = children(executable);
                active.removeAll(baseline);
                observed.addAll(active);
                sampledPeak = Math.max(sampledPeak, active.size());
                Thread.sleep(5);
            }
            for (var task : tasks) times.add(task.get());
        }
        var started = times.stream().mapToLong(Timing::start).summaryStatistics();
        var finished = times.stream().mapToLong(Timing::finish).summaryStatistics();
        assertTrue(started.getMax() < finished.getMin(), "All eight probe calls must overlap");
        assertTrue(sampledPeak >= 2, "No overlapping native Codex processes observed");
        observed.addAll(children(executable));
        observed.removeAll(baseline);
        assertTrue(observed.stream().noneMatch(ProcessHandle::isAlive), "A probe process is still running");
        // Each probe also starts a short version check. Sampling executable lifetimes
        // cannot distinguish these from servers, so only report it as a diagnostic.
        report.publishEntry("probeCalls", Integer.toString(LANES));
        report.publishEntry("sampledPeakCodexProcesses", Integer.toString(sampledPeak));
        report.publishEntry("elapsedMs", Long.toString(TimeUnit.NANOSECONDS.toMillis(
                finished.getMax() - started.getMin())));
        // JUnit removes the entire @TempDir on return, catching SQLite handles still open on Windows.
    }

    private static Set<ProcessHandle> children(Path executable) {
        var matches = new HashSet<ProcessHandle>();
        try (var children = ProcessHandle.current().children()) {
            children.filter(child -> child.info().command().map(Path::of).filter(executable::equals).isPresent())
                    .forEach(matches::add);
        }
        return matches;
    }
}
