package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** One fixed local verification command per AppContainer. Never part of the model's tool grant. */
public final class WindowsVerifier {
    private static final String ERROR = "无法安全完成本次 Windows 隔离核验。";
    private static final int MODULE_LIMIT = 256 << 20;
    private static final int EXPORT_LIMIT = 128 << 20;

    private WindowsVerifier() {}

    /** All three channels are untrusted. Callers must reject exporter stderr even on a zero exit status. */
    public record Result(int exitCode, String output, boolean timedOut, boolean truncated, byte[] artifact,
                         String stderr) {
        public Result { artifact = artifact.clone(); }
        @Override public byte[] artifact() { return artifact.clone(); }
        @Override public String toString() { return "Windows verifier result"; }
    }

    public static Result run(Path toolchain, List<String> argv, Map<String, byte[]> files, String artifact,
                             int timeoutMillis, int maxOutputBytes) throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        require(toolchain != null && argv != null && files != null && artifact != null
                && timeoutMillis > 0 && maxOutputBytes >= 0);
        try {
            var command = List.copyOf(argv);
            var inputs = Map.copyOf(files);
            var hashes = fingerprints(command, inputs, artifact);
            Path parent = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();
            try (var process = WindowsResearchProcess.create(parent)) {
                Path work = process.workspace();
                Object key = RecoveryFiles.fileKey(work);
                LeanWorkspaceKit.installVerifier(work, toolchain);
                require(key.equals(RecoveryFiles.fileKey(work)));
                stage(work, inputs, hashes);
                var result = command.getFirst().equals("leanexport.exe")
                        ? process.runExporter(command, timeoutMillis, maxOutputBytes)
                        : process.runVerifier(command, timeoutMillis, maxOutputBytes);
                // The job and all descendants have stopped. Transfer only the requested ordinary file.
                byte[] module = new byte[0];
                if (!artifact.isEmpty() && result.exitCode() == 0 && !result.timedOut() && !result.truncated()) {
                    require(key.equals(RecoveryFiles.fileKey(work)));
                    module = RecoveryFiles.read(work.resolve(artifact), MODULE_LIMIT);
                    require(module.length > 0 && key.equals(RecoveryFiles.fileKey(work)));
                }
                if (Thread.interrupted()) throw new InterruptedException();
                return new Result(result.exitCode(), result.output(), result.timedOut(), result.truncated(), module,
                        result.stderr());
            }
        } catch (IOException | IllegalArgumentException | NullPointerException | SecurityException invalid) {
            if (Thread.interrupted()) throw new InterruptedException();
            // Never propagate paths, process output or paper data through a filesystem diagnostic.
            throw new IOException(ERROR);
        }
    }

    // WindowsResearchProcess checks the full command line. Bind each step to just its own input files here.
    static Map<String, byte[]> fingerprints(List<String> command, Map<String, byte[]> files, String artifact)
            throws IOException {
        var names = inputs(command, artifact);
        require(names.equals(files.keySet()));
        var hashes = new HashMap<String, byte[]>();
        var digest = sha256();
        for (String name : names) {
            byte[] bytes = files.get(name);
            require(bytes != null && bytes.length > 0);
            if (name.endsWith(".olean")) require(bytes.length <= MODULE_LIMIT);
            if (name.endsWith(".ndjson")) require(bytes.length <= EXPORT_LIMIT);
            hashes.put(name, digest.digest(bytes));
        }
        return hashes;
    }

    // The arrays may be large. Hash the exact chunks written and reject changes since entry before launch.
    private static void stage(Path work, Map<String, byte[]> inputs, Map<String, byte[]> hashes)
            throws IOException, InterruptedException {
        if (inputs.isEmpty()) return;
        long size = inputs.values().stream().mapToLong(bytes -> bytes.length).sum();
        require(Files.getFileStore(work).getUsableSpace() >= size);
        var buffer = new byte[64 * 1024];
        var digest = sha256();
        for (var entry : hashes.entrySet()) {
            byte[] bytes = inputs.get(entry.getKey());
            try (var out = Files.newOutputStream(work.resolve(entry.getKey()), CREATE_NEW, NOFOLLOW_LINKS)) {
                for (int position = 0; position < bytes.length;) {
                    if (Thread.interrupted()) throw new InterruptedException();
                    int count = Math.min(bytes.length - position, buffer.length);
                    System.arraycopy(bytes, position, buffer, 0, count);
                    digest.update(buffer, 0, count);
                    out.write(buffer, 0, count);
                    position += count;
                }
            }
            require(MessageDigest.isEqual(entry.getValue(), digest.digest()));
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static Set<String> inputs(List<String> command, String artifact) throws IOException {
        require(command.size() >= 2);
        String program = command.getFirst();
        String argument = command.get(1);
        if (program.equals("lean.exe") && argument.equals("-o")) {
            for (String module : List.of("Challenge", "Solution")) {
                String output = module + ".olean";
                if (command.equals(List.of(program, "-o", output, module + ".lean"))) {
                    require(artifact.isEmpty() || artifact.equals(output));
                    return Set.of(module + ".lean");
                }
            }
            throw new IOException(ERROR);
        }
        require(artifact.isEmpty());
        if ((program.equals("lean.exe") || program.equals("lake.exe")) && argument.equals("--version"))
            return Set.of();
        if (program.equals("lean.exe") && argument.equals("Audit.lean")) return Set.of("Audit.lean");
        if (program.equals("leanexport.exe") && (argument.equals("Challenge") || argument.equals("Solution")))
            return Set.of(argument + ".olean");
        if (program.equals("leanchecker.exe") && argument.equals("--silent"))
            return Set.of("Solution.ndjson");
        if (program.equals("lake.exe") && argument.equals("comparator"))
            return Set.of("Challenge.ndjson", "Solution.ndjson", "comparator.json");
        throw new IOException(ERROR);
    }

    private static void require(boolean value) throws IOException {
        if (!value) throw new IOException(ERROR);
    }
}
