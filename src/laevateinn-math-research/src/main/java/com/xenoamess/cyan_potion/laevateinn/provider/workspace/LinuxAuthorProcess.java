package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Ordinary user commands in an existing paper directory. Closing never removes the directory. */
final class LinuxAuthorProcess implements AutoCloseable {
    private static final String ERROR = "无法启动或管理 Linux 主笔命令。";
    private static final String SETSID = "/usr/bin/setsid";
    private static final String KILL = "/bin/kill";
    // LinuxWorkspaceSession expects a ready byte before output. Keep user text out of the setup script.
    private static final String START = "umask 077; printf '\\001'; exec /bin/sh -c -- \"$1\" author";

    private final Path root;
    private final Object key;
    private final Map<String, String> environment;
    private volatile boolean closed;
    private WorkspaceSession active;

    private LinuxAuthorProcess(Path root, Object key, Map<String, String> environment) {
        this.root = root;
        this.key = key;
        this.environment = Map.copyOf(environment);
    }

    static LinuxAuthorProcess author(Path root, Map<String, String> env) throws IOException {
        var entry = RecoveryFiles.inspect(root);
        if (!entry.attributes().isDirectory()) throw new IOException(ERROR);
        return new LinuxAuthorProcess(root, entry.key(), env);
    }

    private boolean authorized(BooleanSupplier valid) {
        try {
            return !closed && valid != null && valid.getAsBoolean() && key.equals(RecoveryFiles.fileKey(root));
        } catch (IOException | RuntimeException unavailable) {
            return false;
        }
    }

    ProcessBuilder builder(String command) {
        var builder = new ProcessBuilder(SETSID, "/bin/sh", "-ec", START, "author", command)
                .directory(root.toFile()).redirectErrorStream(true);
        builder.environment().clear();
        builder.environment().putAll(environment);
        return builder;
    }

    synchronized WorkspaceSession start(String command, int timeoutMillis, int maxOutputBytes, BooleanSupplier valid)
            throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        if (command == null || command.isBlank() || command.indexOf('\0') >= 0 || timeoutMillis < 0
                || maxOutputBytes < 0 || !authorized(valid)) throw new IOException(ERROR);
        if (active != null) {
            if (!active.done()) throw new IOException(ERROR);
            active.close();
            active = null;
        }
        if (File.separatorChar != '/' || !"Linux".equals(System.getProperty("os.name"))
                || !Files.isExecutable(Path.of(KILL))) throw new IOException(ERROR);
        Process child;
        try {
            child = builder(command).start();
        } catch (IOException | IllegalArgumentException failure) {
            throw new IOException(ERROR);
        }
        try {
            active = new LinuxWorkspaceSession(child, timeoutMillis, maxOutputBytes, () -> authorized(valid),
                    LinuxAuthorProcess::stop, ERROR);
            return active;
        } catch (RuntimeException | Error failure) {
            stop(child);
            throw failure;
        }
    }

    private static void stop(Process child) throws IOException {
        // setsid makes the new process its own group leader. Background jobs keep that group ID
        // after the shell exits and Linux reparents them, when descendants() alone is too late.
        List<ProcessHandle> descendants = child.isAlive() ? child.descendants().toList() : List.of();
        try {
            LinuxResearchProcess.stop(child);
        } finally {
            for (var process : descendants) if (process.isAlive()) process.destroyForcibly();
            stopGroup(child.toHandle());
        }
    }

    private static void stopGroup(ProcessHandle leader) throws IOException {
        long pid = leader.pid();
        if (pid <= 1 || ProcessHandle.of(pid).filter(p -> !p.equals(leader)).isPresent()) return;
        var signal = new ProcessBuilder(KILL, "-KILL", "--", "-" + pid)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
        signal.environment().clear();
        var helper = signal.start();
        boolean interrupted = Thread.interrupted();
        try {
            // An empty group is normal when the command has no background jobs.
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (helper.isAlive() && System.nanoTime() - end < 0) {
                try { helper.waitFor(50, TimeUnit.MILLISECONDS); }
                catch (InterruptedException cancelled) { interrupted = true; }
            }
            if (helper.isAlive()) {
                LinuxResearchProcess.stop(helper);
                throw new IOException(ERROR);
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    @Override public synchronized void close() throws IOException {
        closed = true;
        if (active != null) {
            active.close();
            active = null;
        }
    }
}
