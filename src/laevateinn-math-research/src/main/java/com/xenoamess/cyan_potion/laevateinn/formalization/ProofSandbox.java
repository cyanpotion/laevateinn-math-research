package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier.require;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One throwaway Linux namespace per command, including both version probes. No unsandboxed fallback. */
final class ProofSandbox {
    private static final int OUTPUT_LIMIT = 512 * 1024;
    // A finite duration is opt-in. Zero still means an immediate deadline.
    static final Duration NO_DEADLINE = null;
    private static final String MISSING = "所选隔离环境缺少本篇的 Linux 工具链或 bubblewrap。可改用本机原生工具链。";
    private static final Set<List<String>> COMMANDS = Set.of(
            List.of("lean", "--version"), List.of("lean", "Audit.lean"), List.of("lake", "--version"),
            List.of("lake", "help", "comparator"), List.of("lake", "check"), List.of("lake", "check", "--json"),
            List.of("lake", "comparator"), List.of("lake", "comparator", "--json"));
    // The command is fixed. The only manuscript input consists of six base64 records on stdin.
    private static final String LOAD = "umask 077; "
            + "for f in lakefile.toml lake-manifest.json Challenge.lean Solution.lean comparator.json Audit.lean; "
            + "do IFS= read -r line; printf %s \"$line\" | /usr/bin/base64 --decode > \"$f\"; done; ";
    // Windows cannot enumerate the Linux children of wsl.exe. Keep the input pipe open after the
    // six records. Losing the client stops this command inside its own PID namespace, never a distro.
    private static final String WSL_RUN = """
            exec 3<&0
            "$@" </dev/null 3<&- &
            tool=$!
            (IFS= read -r line <&3 || kill -KILL "$tool" 2>/dev/null) &
            owner=$!
            result=0
            wait "$tool" || result=$?
            kill -KILL "$owner" 2>/dev/null || :
            exit "$result"
            """;
    private final List<String> prefix;

    private ProofSandbox(List<String> prefix) {
        this.prefix = List.copyOf(prefix);
    }

    record Observation(int exitCode, boolean timedOut, String output) {
        boolean ok() { return exitCode == 0 && !timedOut; }
        @Override public String toString() { return "Process[exit=" + exitCode + ", timeout=" + timedOut + "]"; }
    }

    static ProofSandbox open(Path root, String lock) throws IOException {
        return open(root, lock, null);
    }

    static ProofSandbox open(Path root, String lock, Path profile) throws IOException {
        if (java.io.File.separatorChar == '\\') {
            // Opt in to one trusted Linux installation. Never start the player's default WSL environment.
            var selected = ProofEnvironment.resolve(profile, root);
            Path wsl = Path.of(System.getenv().getOrDefault("SystemRoot", ""), "System32", "wsl.exe");
            require(wsl.isAbsolute() && Files.isRegularFile(wsl) && wsl.equals(wsl.toRealPath())
                    && !wsl.startsWith(root.toRealPath()), MISSING);
            var argv = new ArrayList<>(wslArguments(selected));
            argv.addFirst(wsl.toString());
            return new ProofSandbox(argv);
        }
        require("Linux".equals(System.getProperty("os.name")) && Files.isExecutable(Path.of("/usr/bin/bwrap")), MISSING);
        String tag = LeanToolchains.choose(lock).version();
        var found = LeanToolchains.installed().stream().filter(s -> s.version().equals(tag)).findFirst()
                .orElseThrow(() -> new IOException(MISSING));
        Path bin = Path.of(found.localRoot());
        require(bin.equals(bin.toRealPath()) && !bin.startsWith(root.toRealPath()) && !root.toRealPath().startsWith(bin)
                && bin.resolve("bin").equals(bin.resolve("bin").toRealPath())
                && bin.resolve("lib").equals(bin.resolve("lib").toRealPath()), MISSING);
        return new ProofSandbox(isolated(bin.toString(), false));
    }

    static List<String> wslArguments(ProofEnvironment selected) {
        var args = new ArrayList<>(List.of("--distribution", selected.distribution(), "--cd", "/", "--exec"));
        args.addAll(isolated(selected.toolchainRoot(), true));
        return List.copyOf(args);
    }

    private static List<String> isolated(String tools, boolean wsl) {
        return List.of("/usr/bin/bwrap", "--unshare-all", "--new-session", "--die-with-parent", "--clearenv",
                "--ro-bind", "/usr/bin", "/usr/bin", "--ro-bind", "/usr/lib", "/usr/lib",
                // Debian's /usr/bin/which can point here. Lake probes its sandbox and bundled checker via which.
                "--ro-bind-try", "/etc/alternatives/which", "/etc/alternatives/which",
                "--ro-bind-try", "/usr/lib64", "/usr/lib64", "--ro-bind", "/lib", "/lib",
                "--ro-bind-try", "/lib64", "/lib64", "--symlink", "usr/bin", "/bin",
                "--ro-bind", tools + "/bin", "/tools/bin", "--ro-bind", tools + "/lib", "/tools/lib",
                "--dev", "/dev", "--proc", "/proc", "--dir", "/home", "--dir", "/root", "--dir", "/run/user",
                "--size", "536870912", "--tmpfs", "/tmp", "--dir", "/tmp/home",
                "--size", "536870912", "--tmpfs", "/work", "--chdir", "/work",
                "--setenv", "HOME", "/tmp/home", "--setenv", "PATH", "/tools/bin:/usr/bin:/bin",
                "--setenv", "LANG", "C.UTF-8", "--setenv", "LEAN_NUM_THREADS", "2",
                "--", "/usr/bin/prlimit", "--fsize=268435456", "--nproc=256", "--nofile=1024",
                "--", "/bin/sh", "-ec", LOAD + (wsl ? WSL_RUN : "exec \"$@\""), "local-replay");
    }

    Observation invoke(List<String> command, byte[] input) throws IOException, InterruptedException {
        command = List.copyOf(command);
        require(COMMANDS.contains(command), "仅能运行固定的核验命令。");
        var argv = new ArrayList<>(prefix);
        argv.add("/tools/bin/" + command.getFirst());
        argv.addAll(command.subList(1, command.size()));
        // Each audited theorem contributes a line. Scale the pipe budget with the actual frozen payload.
        int outputLimit = Math.max(OUTPUT_LIMIT, Math.min(input.length, Formalization.readBudget()));
        return execute(argv, input, NO_DEADLINE, outputLimit, java.io.File.separatorChar == '\\');
    }

    // Keep pipe readers and writers off the waiting thread: a hung child may never consume its stdin.
    static Observation execute(List<String> argv, byte[] input, Duration limit) throws IOException, InterruptedException {
        return execute(argv, input, limit, OUTPUT_LIMIT, false);
    }

    // Wake periodically to notice failed IO even on an otherwise silent command.
    static long pollNanos(Duration limit, long start) {
        long interval = TimeUnit.MILLISECONDS.toNanos(50);
        return limit == NO_DEADLINE ? interval : Math.min(interval, limit.toNanos() - (System.nanoTime() - start));
    }

    static <T> T drain(Future<T> pipe, Duration limit, long start)
            throws InterruptedException, ExecutionException, TimeoutException {
        if (limit == NO_DEADLINE) return pipe.get();
        return pipe.get(Math.max(0, limit.toNanos() - (System.nanoTime() - start)), TimeUnit.NANOSECONDS);
    }

    private static Observation execute(List<String> argv, byte[] input, Duration limit, int outputLimit, boolean wsl)
            throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        var builder = new ProcessBuilder(argv).redirectErrorStream(true);
        builder.directory(Path.of("").toAbsolutePath().getRoot().toFile());
        builder.environment().clear();
        if (java.io.File.separatorChar == '\\') {
            builder.environment().put("SystemRoot", System.getenv("SystemRoot"));
            for (String key : List.of("TEMP", "TMP", "TMPDIR")) {
                builder.environment().put(key, System.getProperty("java.io.tmpdir"));
            }
        }
        Process process = builder.start();
        var writer = new FutureTask<Void>(() -> {
            var sink = process.getOutputStream();
            sink.write(input);
            if (wsl) sink.flush();
            else sink.close();
            return null;
        });
        var reader = new FutureTask<byte[]>(() -> {
            try (var stream = process.getInputStream()) {
                byte[] bytes = stream.readNBytes(outputLimit + 1);
                require(bytes.length <= outputLimit, "核验日志过长，无法完整验证。");
                return bytes;
            }
        });
        try {
            Thread.startVirtualThread(writer);
            Thread.startVirtualThread(reader);
            long start = System.nanoTime();
            // A failed reader must abort a still-running producer, including an over-budget log.
            while (true) {
                long wait = pollNanos(limit, start);
                if (wait <= 0) throw new TimeoutException();
                if (reader.state() == Future.State.FAILED || writer.state() == Future.State.FAILED) {
                    throw new IOException("未取得完整的隔离核验日志。");
                }
                if (process.waitFor(wait, TimeUnit.NANOSECONDS)) break;
            }
            byte[] bytes = drain(reader, limit, start);
            if (process.exitValue() == 0) drain(writer, limit, start);
            return new Observation(process.exitValue(), false, UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
        } catch (TimeoutException timedOut) {
            return new Observation(-1, true, "等待本机隔离进程超时。");
        } catch (ExecutionException failed) {
            throw new IOException("未取得完整的隔离核验日志。");
        } finally {
            if (wsl && process.isAlive() && writer.state() == Future.State.SUCCESS) {
                // Only bound teardown, after cancellation or an IO failure. Never race a blocked write.
                try {
                    process.getOutputStream().close();
                    process.waitFor(2, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (IOException closed) {
                    // The launcher may have already gone away. Reap it below if necessary.
                }
            }
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
            writer.cancel(true);
            reader.cancel(true);
        }
    }
}
