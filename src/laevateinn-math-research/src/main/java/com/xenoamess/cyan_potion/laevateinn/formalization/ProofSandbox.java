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
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier.require;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One throwaway Linux namespace per command, including both version probes. No unsandboxed fallback. */
final class ProofSandbox {
    private static final int OUTPUT_LIMIT = 512 * 1024;
    private static final String MISSING = "所选隔离环境缺少本篇的 Linux 工具链或 bubblewrap。可改用本机原生工具链。";
    private static final Set<List<String>> COMMANDS = Set.of(
            List.of("lean", "--version"), List.of("lean", "Audit.lean"), List.of("lake", "--version"),
            List.of("lake", "help", "comparator"), List.of("lake", "check"), List.of("lake", "check", "--json"),
            List.of("lake", "comparator"), List.of("lake", "comparator", "--json"));
    // The command is fixed. The only manuscript input consists of six base64 records on stdin.
    private static final String LOAD = "umask 077; "
            + "for f in lakefile.toml lake-manifest.json Challenge.lean Solution.lean comparator.json Audit.lean; "
            + "do IFS= read -r line; printf %s \"$line\" | /usr/bin/base64 --decode > \"$f\"; done; "
            + "exec \"$@\"";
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
        return new ProofSandbox(isolated(bin.toString()));
    }

    static List<String> wslArguments(ProofEnvironment selected) {
        var args = new ArrayList<>(List.of("--distribution", selected.distribution(), "--cd", "/", "--exec"));
        args.addAll(isolated(selected.toolchainRoot()));
        return List.copyOf(args);
    }

    private static List<String> isolated(String tools) {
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
                "--", "/usr/bin/prlimit", "--cpu=120", "--fsize=268435456", "--nproc=256", "--nofile=1024",
                "--", "/usr/bin/timeout", "--kill-after=3s", "120s", "/bin/sh", "-ec", LOAD, "local-replay");
    }

    Observation invoke(List<String> command, byte[] input) throws IOException, InterruptedException {
        command = List.copyOf(command);
        require(COMMANDS.contains(command), "仅能运行固定的核验命令。");
        var argv = new ArrayList<>(prefix);
        argv.add("/tools/bin/" + command.getFirst());
        argv.addAll(command.subList(1, command.size()));
        // Each audited theorem contributes a line. Scale the pipe budget with the actual frozen payload.
        int outputLimit = Math.max(OUTPUT_LIMIT, Math.min(input.length, Formalization.readBudget()));
        return execute(argv, input, Duration.ofSeconds(130), outputLimit);
    }

    // Keep pipe readers and writers off the waiting thread: a hung child may never consume its stdin.
    static Observation execute(List<String> argv, byte[] input, Duration limit) throws IOException, InterruptedException {
        return execute(argv, input, limit, OUTPUT_LIMIT);
    }

    private static Observation execute(List<String> argv, byte[] input, Duration limit, int outputLimit)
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
            try (var sink = process.getOutputStream()) { sink.write(input); }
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
            if (!process.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS)) {
                return new Observation(-1, true, "等待本机隔离进程超时。");
            }
            byte[] bytes = reader.get(2, TimeUnit.SECONDS);
            if (process.exitValue() == 0) writer.get(2, TimeUnit.SECONDS);
            return new Observation(process.exitValue(), process.exitValue() == 124,
                    UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
        } catch (ExecutionException | TimeoutException failed) {
            throw new IOException("未取得完整的隔离核验日志。");
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
            writer.cancel(true);
            reader.cancel(true);
        }
    }
}
