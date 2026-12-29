package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** One private working copy per delegation. Only this copy survives between commands. */
final class LinuxResearchProcess implements AutoCloseable {
    private static final String BWRAP = "/usr/bin/bwrap";
    static final String UNAVAILABLE = "需要可用的 Linux bubblewrap 隔离环境。";
    static final String INVALID = "研究副本或隔离命令无效。";
    // Announce successful setup before returning any command output. Host setup diagnostics may include paths.
    // The writable copy's libraries must not affect bubblewrap, prlimit or the setup shell.
    private static final String START = "umask 077; printf '\\001'; export LD_LIBRARY_PATH=/work/tools/lib; "
            + "exec /bin/sh -c -- \"$1\" research";

    record Result(int exitCode, String output, boolean timedOut, boolean truncated) {
        @Override public String toString() {
            return "Research process[exit=" + exitCode + ", timeout=" + timedOut + ", truncated=" + truncated + "]";
        }
    }

    private final Path workspace;
    private final Object key;
    // Null keeps verification offline. An empty snapshot still permits network access without a proxy.
    private final List<String> networkEnvironment;
    private Process active;
    private LinuxWorkspaceSession interactive;
    private volatile boolean closed;
    private boolean removed;

    private LinuxResearchProcess(Path workspace, Object key, List<String> networkEnvironment) {
        this.workspace = workspace;
        this.key = key;
        this.networkEnvironment = networkEnvironment;
    }

    static LinuxResearchProcess create(Path parent) throws IOException {
        return create(parent, null);
    }

    static LinuxResearchProcess create(Path parent, NetworkProxy proxy) throws IOException {
        var environment = proxy == null ? null : List.copyOf(ResearchNetwork.environment(proxy));
        var before = RecoveryFiles.inspect(parent);
        if (!before.attributes().isDirectory()) throw new IOException(INVALID);
        Path work = Files.createTempDirectory(parent, "research-");
        if (!before.key().equals(RecoveryFiles.fileKey(parent))) throw new IOException(INVALID);
        var created = RecoveryFiles.inspect(work);
        if (!created.attributes().isDirectory()) throw new IOException(INVALID);
        return new LinuxResearchProcess(work, created.key(), environment);
    }

    Path workspace() { return workspace; }

    // Separate arguments throughout. No caller-supplied path, shell or option enters the host command.
    List<String> arguments(String command) {
        var args = new ArrayList<>(List.of(BWRAP, "--unshare-user", "--disable-userns", "--unshare-pid"));
        if (networkEnvironment == null) args.add("--unshare-net");
        args.addAll(List.of("--unshare-ipc", "--unshare-uts", "--unshare-cgroup-try", "--hostname", "research",
                "--new-session", "--die-with-parent", "--cap-drop", "ALL", "--clearenv"));
        if (networkEnvironment != null) {
            // Mount individual resolver and public trust files only. Bundle paths vary by distribution.
            for (String path : List.of("/etc/resolv.conf", "/etc/hosts", "/etc/ssl/certs/ca-certificates.crt",
                    "/etc/ssl/cert.pem", "/etc/pki/tls/certs/ca-bundle.crt", "/etc/pki/tls/cert.pem")) {
                args.addAll(List.of("--ro-bind-try", path, path));
            }
            for (String entry : networkEnvironment) {
                int separator = entry.indexOf('=');
                args.addAll(List.of("--setenv", entry.substring(0, separator), entry.substring(separator + 1)));
            }
        }
        args.addAll(List.of("--ro-bind", "/usr/bin", "/usr/bin", "--ro-bind", "/usr/lib", "/usr/lib",
                "--ro-bind-try", "/usr/lib64", "/usr/lib64", "--ro-bind", "/lib", "/lib",
                "--ro-bind-try", "/lib64", "/lib64", "--symlink", "usr/bin", "/bin",
                "--dev", "/dev", "--proc", "/proc", "--dir", "/home", "--dir", "/root",
                "--size", "268435456", "--tmpfs", "/tmp", "--dir", "/tmp/home",
                "--bind", workspace.toString(), "/work", "--remount-ro", "/", "--chdir", "/work",
                "--setenv", "HOME", "/tmp/home", "--setenv", "TMPDIR", "/tmp",
                "--setenv", "PATH", "/work/tools/bin:/usr/bin:/bin", "--setenv", "LANG", "C.UTF-8",
                "--setenv", "LEAN_NUM_THREADS", "2",
                "--", "/usr/bin/prlimit", "--core=0", "--fsize=268435456", "--nproc=256", "--nofile=1024",
                "--", "/bin/sh", "-ec", START, "research", command));
        return List.copyOf(args);
    }

    private static boolean trustedLauncher() throws IOException {
        if (File.separatorChar != '/' || !"Linux".equals(System.getProperty("os.name"))) return false;
        Path executable = Path.of(BWRAP);
        if (!RecoveryFiles.attributes(executable).isRegularFile() || !Files.isExecutable(executable)) return false;
        for (Path path = executable; path != null; path = path.getParent()) {
            if ((int) Files.getAttribute(path, "unix:uid", NOFOLLOW_LINKS) != 0
                    || ((int) Files.getAttribute(path, "unix:mode", NOFOLLOW_LINKS) & 0022) != 0) return false;
        }
        return true;
    }

    private synchronized Process launch(String command) throws IOException {
        if (interactive != null && interactive.done()) {
            interactive.close();
            interactive = null;
            active = null;
        }
        if (closed || active != null || !key.equals(RecoveryFiles.fileKey(workspace))) throw new IOException(INVALID);
        try {
            if (!trustedLauncher()) throw new IOException();
            var builder = new ProcessBuilder(arguments(command))
                    .directory(new File("/")).redirectErrorStream(true);
            builder.environment().clear();
            active = builder.start();
            return active;
        } catch (IOException failure) {
            throw new IOException(UNAVAILABLE);
        }
    }

    private static void check(String command, int timeoutMillis, int maxOutputBytes)
            throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        if (command == null || command.isBlank() || command.indexOf('\0') >= 0
                || timeoutMillis <= 0 || maxOutputBytes < 0) throw new IOException(INVALID);
    }

    private boolean authorized(BooleanSupplier valid) {
        try {
            return !closed && valid != null && valid.getAsBoolean() && key.equals(RecoveryFiles.fileKey(workspace));
        } catch (IOException | RuntimeException unavailable) {
            return false;
        }
    }

    synchronized WorkspaceSession start(String command, int timeoutMillis, int maxOutputBytes, BooleanSupplier valid)
            throws IOException, InterruptedException {
        check(command, timeoutMillis, maxOutputBytes);
        if (!authorized(valid)) throw new IOException(INVALID);
        Process child = launch(command);
        try {
            interactive = new LinuxWorkspaceSession(child, timeoutMillis, maxOutputBytes, () -> authorized(valid));
            return interactive;
        } catch (RuntimeException | Error failure) {
            stop(child);
            active = null;
            throw failure;
        }
    }

    Result run(String command, int timeoutMillis, int maxOutputBytes) throws IOException, InterruptedException {
        check(command, timeoutMillis, maxOutputBytes);
        Process child = launch(command);
        var capture = new Capture();
        var reader = new FutureTask<Void>(() -> {
            try (var source = child.getInputStream()) { capture.read(source, maxOutputBytes); }
            return null;
        });
        try {
            child.getOutputStream().close();
            Thread.startVirtualThread(reader);
            boolean finished = child.waitFor(timeoutMillis, TimeUnit.MILLISECONDS);
            if (!finished) stop(child);
            try {
                reader.get(2, TimeUnit.SECONDS);
            } catch (ExecutionException failed) {
                // A forced stop can close the pipe before EOF. Preserve the prefix already read.
                if (finished) throw new IOException(UNAVAILABLE);
            } catch (TimeoutException failed) {
                throw new IOException(UNAVAILABLE);
            }
            if (Thread.interrupted()) throw new InterruptedException();
            synchronized (this) {
                if (closed) throw new IOException(INVALID);
            }
            if (finished && !capture.ready) throw new IOException(UNAVAILABLE);
            return new Result(finished ? child.exitValue() : -1, capture.output(), !finished, capture.truncated);
        } finally {
            reader.cancel(true);
            synchronized (this) {
                stop(child);
                active = null;
            }
        }
    }

    // Drain excess output so a writer cannot block the shell on a full pipe.
    static final class Capture {
        private ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        volatile boolean ready;
        volatile boolean truncated;

        void read(InputStream source, int limit) throws IOException {
            ready = source.read() == 1;
            if (ready) {
                synchronized (this) { notifyAll(); }
                byte[] buffer = new byte[8192];
                while (limit > 0) {
                    int n = source.read(buffer, 0, Math.min(buffer.length, limit));
                    if (n == -1) return;
                    limit -= n;
                    synchronized (this) {
                        bytes.write(buffer, 0, n);
                        notifyAll();
                    }
                }
                truncated = source.read() != -1;
                synchronized (this) { notifyAll(); }
            }
            source.transferTo(OutputStream.nullOutputStream());
        }

        synchronized String output() throws IOException { return take(true); }

        // A read may fall between two bytes of the same code point. Retain just that suffix for the next frame.
        synchronized String take(boolean last) throws IOException {
            if (bytes.size() == 0) return "";
            ByteBuffer input = ByteBuffer.wrap(bytes.toByteArray());
            CharBuffer text = CharBuffer.allocate(input.remaining());
            // A partial UTF-8 character at the boundary must not expand beyond the caller's byte limit.
            var decoder = UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE).replaceWith("?");
            if (!decoder.decode(input, text, last).isUnderflow()) throw new IOException(INVALID);
            // A completed session may stay attached to an idle copy until its next command.
            bytes = new ByteArrayOutputStream();
            bytes.write(input.array(), input.position(), input.remaining());
            return text.flip().toString();
        }
    }

    // The namespace's init and its children also die when the bubblewrap monitor is killed.
    static void stop(Process child) throws IOException {
        if (!child.isAlive()) return;
        // Process.destroyForcibly may synchronously close a pipe still held by a blocked writer.
        child.toHandle().destroyForcibly();
        boolean interrupted = Thread.interrupted();
        try {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (child.isAlive() && System.nanoTime() < end) {
                try { child.waitFor(50, TimeUnit.MILLISECONDS); }
                catch (InterruptedException cancelled) { interrupted = true; }
            }
            if (child.isAlive()) throw new IOException(UNAVAILABLE);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    @Override public synchronized void close() throws IOException {
        if (removed) return;
        closed = true;
        if (interactive != null) interactive.close();
        else if (active != null) stop(active);
        if (!key.equals(RecoveryFiles.fileKey(workspace))) throw new IOException(INVALID);
        // The shell can leave symlinks, FIFOs, unreadable directories and very deep trees behind.
        var pending = new ArrayDeque<Path>();
        pending.push(workspace);
        while (!pending.isEmpty()) {
            Path directory = pending.peek();
            if (!RecoveryFiles.attributes(directory).isDirectory()) throw new IOException(INVALID);
            // A mode-000 directory cannot be opened for descriptor-based chmod. The command has stopped
            // and every path component was checked above. Only restore access to real directories.
            if (File.separatorChar == '/' && (!Files.isReadable(directory) || !Files.isWritable(directory)
                    || !Files.isExecutable(directory))) {
                Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
            }
            try (var files = Files.newDirectoryStream(directory)) {
                for (Path file : files) {
                    if (Files.isDirectory(file, NOFOLLOW_LINKS)) pending.push(file);
                    else Files.delete(file);
                }
            }
            if (directory.equals(pending.peek())) Files.delete(pending.pop());
        }
        removed = true;
    }
}
