package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.formalization.ProofSandbox.Observation;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** Local replay of canonical data only. No project directory, inherited command search or user build files. */
final class NativeLeanProcess {
    private static final int LOG_LIMIT = 512 * 1024;
    private static final long EXPORT_LIMIT = 128L << 20;
    private static final long MODULE_LIMIT = 256L << 20;
    private static final Duration TIMEOUT = Duration.ofSeconds(120);
    private static final boolean WINDOWS = File.separatorChar == '\\';

    private NativeLeanProcess() {}

    record Step(String name, long elapsedMillis, Integer exitCode, boolean timedOut,
                String oleanSha256, String stderrSha256) {}

    private static final class Capture {
        Integer exitCode;
        boolean timedOut;
        // Keep bounded chunks already received even if a timeout closes the pipe before EOF.
        final ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        String stderrSha256() {
            byte[] bytes = stderr.toByteArray();
            return bytes.length == 0 || bytes.length > LOG_LIMIT ? "" : ProofInputs.sha256(bytes);
        }
    }

    /** Only the last process can fail after a complete, independently checkable kernel replay. */
    record Attempt(List<Observation> completed, String comparisonFailure) {
        Attempt { completed = List.copyOf(completed); }
    }

    /** The caller validates the toolchain and temporary parent against the paper before replay. */
    static Attempt run(Path tools, NativeProofInputs inputs) throws IOException, InterruptedException {
        return run(tools, inputs, new ArrayList<>());
    }

    static Attempt run(Path tools, NativeProofInputs inputs, List<Step> steps)
            throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        String stage = "prepare";
        try {
            var plan = NativeLeanCommands.plan(tools, inputs.targets(), inputs.axioms());
            Path temp = Path.of(System.getProperty("java.io.tmpdir"));
            if (temp.toString().indexOf(File.pathSeparatorChar) >= 0 || !RecoveryFiles.attributes(temp).isDirectory()) {
                throw new IOException();
            }
            Path work = Files.createTempDirectory(temp, "laevateinn-lean-");
            Attempt attempt;
            try {
                var env = environment(tools, work);
                Files.write(work.resolve("Challenge.lean"), inputs.challenge(), CREATE_NEW);
                Files.write(work.resolve("Solution.lean"), inputs.solution(), CREATE_NEW);
                Files.write(work.resolve("Audit.lean"), inputs.audit(), CREATE_NEW);
                Files.write(work.resolve("comparator.json"), inputs.config(), CREATE_NEW);
                var completed = new ArrayList<Observation>();
                for (var action : plan.subList(0, plan.size() - 1)) {
                    if (Thread.interrupted()) throw new InterruptedException();
                    stage = action.name();
                    completed.add(runStep(action, work, env, TIMEOUT, steps));
                }
                stage = "compare";
                attempt = compare(plan.getLast(), work, env, steps, completed);
                stage = "cleanup";
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                throw cancelled;
            } finally {
                clean(work);
            }
            if (Thread.interrupted()) throw new InterruptedException();
            return attempt;
        } catch (IOException | RuntimeException failure) {
            if (Thread.interrupted()) throw new InterruptedException();
            // A process exception can include its command line, local path or manuscript text.
            throw new LocalProofVerifier.Diagnostic("本机 Lean 核验未完成（" + stage + "）。请核对工具链和本版证明。");
        }
    }

    /** Run only the fixed version probes and Lean's type checker, never a paper project or a build script. */
    static Observation trial(Path tools, ProofDraft draft, String lock) throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        var targets = draft.declarations().stream().map(ProofDraft.Declaration::target).toList();
        var plan = NativeLeanCommands.plan(tools, targets, Formalization.AXIOMS);
        Path temp = Path.of(System.getProperty("java.io.tmpdir"));
        if (temp.toString().indexOf(File.pathSeparatorChar) >= 0 || !RecoveryFiles.attributes(temp).isDirectory())
            throw new IOException();
        Path work = Files.createTempDirectory(temp, "laevateinn-trial-");
        try {
            var env = environment(tools, work);
            var probes = new ArrayList<Step>();
            var compiler = runStep(plan.get(0), work, env, TIMEOUT, probes);
            var lake = runStep(plan.get(1), work, env, TIMEOUT, probes);
            LocalProofVerifier.versions(compiler, lake, lock);
            if (Thread.interrupted()) throw new InterruptedException();
            Files.write(work.resolve("Solution.lean"), draft.files().get("lean/Solution.lean"), CREATE_NEW);
            var command = new ProcessBuilder(plan.getFirst().argv().getFirst(), "--json", "Solution.lean")
                    .directory(work.toFile());
            command.environment().clear();
            command.environment().putAll(env);
            return collect(command.start(), null, TIMEOUT, new Capture(), true);
        } finally {
            clean(work);
        }
    }

    static Attempt compare(NativeLeanCommands.Invocation action, Path work, Map<String, String> env,
                           List<Step> steps, List<Observation> completed) throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        try {
            var results = new ArrayList<>(completed);
            results.add(runStep(action, work, env, TIMEOUT, steps));
            return new Attempt(results, "");
        } catch (IOException failure) {
            return new Attempt(completed, failure instanceof LocalProofVerifier.Diagnostic ? failure.getMessage()
                    : "本机 Lean 核验未完成（compare）。请核对工具链和本版证明。");
        }
    }

    static Observation runStep(NativeLeanCommands.Invocation action, Path work, Map<String, String> env,
                               Duration limit, List<Step> steps) throws IOException, InterruptedException {
        var builder = new ProcessBuilder(action.argv()).directory(work.toFile());
        builder.environment().clear();
        builder.environment().putAll(env);
        Path output = action.output().isEmpty() ? null : work.resolve(action.output());
        var capture = new Capture();
        String module = "";
        long start = System.nanoTime();
        try {
            Process child;
            try {
                child = builder.start();
            } catch (IOException failure) {
                if (action.name().equals("compare")) {
                    throw new LocalProofVerifier.Diagnostic("本机 Comparator 未执行。请核对本机 Lake 是否可启动。");
                }
                throw failure;
            }
            var result = collect(child, output, limit, capture);
            if (action.name().equals("challenge")) module = compiled(work.resolve("Challenge.olean"));
            if (action.name().equals("solution")) module = compiled(work.resolve("Solution.olean"));
            return result;
        } finally {
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            steps.add(new Step(action.name(), elapsed, capture.exitCode, capture.timedOut, module, capture.stderrSha256()));
        }
    }

    private static String compiled(Path module) throws IOException, InterruptedException {
        var file = RecoveryFiles.attributes(module);
        if (!file.isRegularFile() || file.size() == 0 || file.size() > MODULE_LIMIT) throw new IOException();
        var key = RecoveryFiles.fileKey(module);
        try (var source = Files.newInputStream(module, NOFOLLOW_LINKS)) {
            var hash = MessageDigest.getInstance("SHA-256");
            var buffer = new byte[64 * 1024];
            long size = 0;
            for (int n; (n = source.read(buffer)) != -1;) {
                if (Thread.interrupted()) throw new InterruptedException();
                size += n;
                if (size > file.size()) throw new IOException();
                hash.update(buffer, 0, n);
            }
            if (size != file.size() || !key.equals(RecoveryFiles.fileKey(module))) throw new IOException();
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static Map<String, String> environment(Path tools, Path work) throws IOException {
        var env = new HashMap<String, String>();
        for (String name : List.of("HOME", "USERPROFILE", "TEMP", "TMP", "TMPDIR")) env.put(name, work.toString());
        env.put("LEAN_PATH", tools.resolve("lib/lean") + File.pathSeparator + work);
        env.put("LEAN_NUM_THREADS", "2");
        var search = new LinkedHashSet<String>();
        search.add(tools.resolve("bin").toString());
        if (WINDOWS) {
            Path windows = Path.of(System.getenv("SystemRoot"));
            if (!RecoveryFiles.attributes(windows.resolve("System32")).isDirectory()) throw new IOException();
            env.put("WINDIR", windows.toString());
            env.put("SystemRoot", windows.toString());
            search.add(windows.resolve("System32").toString());
            // Lake may locate git, which and env. Never consult the player's PATH or the current workspace.
            Path drive = windows.getRoot();
            for (String relative : List.of("Program Files/Git/cmd", "cygwin64/bin", "Program Files/Git/usr/bin",
                    "Program Files (x86)/Git/cmd", "Program Files (x86)/Git/usr/bin")) {
                Path bin = drive.resolve(relative);
                try {
                    if (RecoveryFiles.attributes(bin).isDirectory()) search.add(bin.toString());
                } catch (IOException unavailable) {
                    // Absent or redirected installations are not search roots.
                }
            }
        } else {
            if (!"Linux".equals(System.getProperty("os.name"))) throw new IOException();
            search.add("/usr/bin");
            search.add("/bin");
            env.put("LANG", "C.UTF-8");
        }
        env.put("PATH", String.join(File.pathSeparator, search));
        return Map.copyOf(env);
    }

    // Read both pipes independently. Stderr is bounded and never folded into the JSON or version strings.
    static Observation collect(Process process, Path output, Duration limit) throws IOException, InterruptedException {
        return collect(process, output, limit, new Capture());
    }

    private static Observation collect(Process process, Path output, Duration limit, Capture capture)
            throws IOException, InterruptedException {
        return collect(process, output, limit, capture, false);
    }

    private static Observation collect(Process process, Path output, Duration limit, Capture capture,
                                       boolean trialDiagnostics) throws IOException, InterruptedException {
        var stdout = new FutureTask<>(() -> {
            try (var source = process.getInputStream()) {
                if (output != null) return export(source, output);
                return UTF_8.newDecoder().decode(ByteBuffer.wrap(log(source))).toString();
            }
        });
        var stderr = new FutureTask<>(() -> {
            try (var source = process.getErrorStream()) {
                var buffer = new byte[8192];
                for (int n; (n = source.read(buffer)) != -1;) {
                    capture.stderr.write(buffer, 0, n);
                    if (capture.stderr.size() > LOG_LIMIT) throw new IOException();
                }
            }
            return null;
        });
        var children = new HashSet<ProcessHandle>();
        try {
            process.getOutputStream().close();
            Thread.startVirtualThread(stdout);
            Thread.startVirtualThread(stderr);
            long start = System.nanoTime();
            do {
                process.descendants().forEach(children::add);
                if (System.nanoTime() - start >= limit.toNanos()) {
                    capture.timedOut = true;
                    throw new IOException();
                }
                if (stdout.state() == Future.State.FAILED || stderr.state() == Future.State.FAILED) throw new IOException();
            } while (!process.waitFor(50, TimeUnit.MILLISECONDS));
            capture.exitCode = process.exitValue();
            stderr.get(2, TimeUnit.SECONDS);
            if (trialDiagnostics && capture.stderr.size() != 0) throw new IOException();
            if (capture.exitCode != 0 && !(trialDiagnostics && capture.exitCode == 1)) throw new IOException();
            return new Observation(capture.exitCode, false, stdout.get(2, TimeUnit.SECONDS));
        } catch (TimeoutException failure) {
            capture.timedOut = true;
            throw new IOException();
        } catch (ExecutionException failure) {
            throw new IOException();
        } finally {
            try {
                // An OS termination code after forced cleanup is not the tool's exit code.
                if (capture.exitCode == null && !process.isAlive()) capture.exitCode = process.exitValue();
                terminate(process, children);
            } finally {
                stdout.cancel(true);
                stderr.cancel(true);
            }
        }
    }

    private static byte[] log(InputStream source) throws IOException {
        byte[] bytes = source.readNBytes(LOG_LIMIT + 1);
        if (bytes.length > LOG_LIMIT) throw new IOException();
        return bytes;
    }

    private static String export(InputStream source, Path output) throws IOException, NoSuchAlgorithmException {
        var hash = MessageDigest.getInstance("SHA-256");
        try (var sink = new DigestOutputStream(Files.newOutputStream(output, CREATE_NEW), hash)) {
            var buffer = new byte[64 * 1024];
            long size = 0;
            for (int count; (count = source.read(buffer)) != -1;) {
                size += count;
                if (size > EXPORT_LIMIT) throw new IOException();
                sink.write(buffer, 0, count);
            }
            if (size == 0) throw new IOException();
        }
        return "sha256:" + HexFormat.of().formatHex(hash.digest());
    }

    private static void terminate(Process process, Set<ProcessHandle> children) {
        if (process.isAlive()) {
            process.descendants().forEach(children::add);
            process.destroyForcibly();
        }
        for (var child : children) if (child.isAlive()) child.destroyForcibly();
        try {
            if (process.isAlive()) process.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
        }
    }

    private static void clean(Path work) throws IOException {
        boolean interrupted = Thread.interrupted();
        try {
            for (int attempt = 0; ; attempt++) {
                try {
                    if (Files.notExists(work, NOFOLLOW_LINKS)) return;
                    remove(work);
                    return;
                } catch (IOException locked) {
                    if (attempt >= 10) throw locked;
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException cancelled) {
                        interrupted = true;
                    }
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static void remove(Path directory) throws IOException {
        if (!RecoveryFiles.attributes(directory).isDirectory()) throw new IOException();
        try (var files = Files.newDirectoryStream(directory)) {
            for (var file : files) {
                if (Files.isDirectory(file, NOFOLLOW_LINKS)) remove(file);
                else Files.delete(file);
            }
        }
        Files.delete(directory);
    }
}
