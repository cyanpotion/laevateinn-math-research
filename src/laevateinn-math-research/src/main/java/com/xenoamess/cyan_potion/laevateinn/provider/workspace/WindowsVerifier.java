package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.LeanWorkspaceKit.Verifier;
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
    private static final Set<String> COMPARISON = Set.of("Challenge.ndjson", "Solution.ndjson", "comparator.json");
    private static final List<String> REPLAY = List.of("leanchecker.exe", "--silent", "--from-export", "Solution.ndjson");

    private WindowsVerifier() {}

    /** Wait for the verified command to finish unless its owning thread is interrupted. */
    public static final int UNTIL_COMPLETION = 0;

    /** Last trusted operation attempted. No process output or filesystem exception crosses this boundary. */
    public enum Phase { INPUT, WORKSPACE, TOOLCHAIN, STAGING, EXECUTION, MODULE, OUTPUT, CLEANUP }

    public static final class Failure extends IOException {
        @java.io.Serial private static final long serialVersionUID = 1L;
        private final Phase phase;

        private Failure(Phase phase) {
            super(ERROR);
            this.phase = phase;
        }

        public Phase phase() { return phase; }
    }

    /** All three channels are untrusted. Callers must reject exporter stderr even on a zero exit status. */
    public record Result(int exitCode, String output, boolean timedOut, boolean truncated, byte[] artifact,
                         String stderr, byte[] serverArtifact, byte[] privateArtifact) {
        public Result(int exitCode, String output, boolean timedOut, boolean truncated, byte[] artifact, String stderr) {
            this(exitCode, output, timedOut, truncated, artifact, stderr, new byte[0], new byte[0]);
        }
        public Result {
            if ((serverArtifact.length == 0) != (privateArtifact.length == 0)
                    || (artifact.length == 0 && serverArtifact.length > 0))
                throw new IllegalArgumentException(ERROR);
            artifact = artifact.clone();
            serverArtifact = serverArtifact.clone();
            privateArtifact = privateArtifact.clone();
        }
        @Override public byte[] artifact() { return artifact.clone(); }
        @Override public byte[] serverArtifact() { return serverArtifact.clone(); }
        @Override public byte[] privateArtifact() { return privateArtifact.clone(); }
        @Override public String toString() { return "Windows verifier result"; }
    }

    public static Result run(Path toolchain, List<String> argv, Map<String, byte[]> files, String artifact,
                             int timeoutMillis, int maxOutputBytes) throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        Phase phase = Phase.INPUT;
        try {
            require(toolchain != null && argv != null && files != null && artifact != null
                    && timeoutMillis >= UNTIL_COMPLETION && maxOutputBytes >= 0);
            var command = List.copyOf(argv);
            var inputs = prepare(command, Map.copyOf(files), artifact);
            phase = Phase.WORKSPACE;
            Path parent = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();
            try (var process = WindowsResearchProcess.create(parent)) {
                Path work = process.workspace();
                Object key = RecoveryFiles.fileKey(work);
                phase = Phase.TOOLCHAIN;
                LeanWorkspaceKit.installVerifier(work, toolchain, inputs.kit());
                phase = Phase.STAGING;
                require(key.equals(RecoveryFiles.fileKey(work)));
                stage(work, inputs);
                phase = Phase.EXECUTION;
                var result = inputs.exporter()
                        ? process.runExporter(command, timeoutMillis, maxOutputBytes)
                        : process.runVerifier(command, timeoutMillis, maxOutputBytes);
                // The job and all descendants have stopped. Only a requested module can leave the container.
                byte[] module = new byte[0], server = new byte[0], privatePart = new byte[0];
                if (!artifact.isEmpty() && result.exitCode() == 0 && !result.timedOut() && !result.truncated()) {
                    phase = Phase.MODULE;
                    require(key.equals(RecoveryFiles.fileKey(work)));
                    // The three regions, including copies returned to the caller, share one heap budget.
                    int moduleBudget = Formalization.readBudget();
                    module = RecoveryFiles.read(work.resolve(artifact), moduleBudget);
                    Path secondary = work.resolve(artifact + ".server"), hidden = work.resolve(artifact + ".private");
                    if (!Files.notExists(secondary, NOFOLLOW_LINKS) || !Files.notExists(hidden, NOFOLLOW_LINKS)) {
                        server = RecoveryFiles.read(secondary, moduleBudget - module.length);
                        privatePart = RecoveryFiles.read(hidden, moduleBudget - module.length - server.length);
                        require(server.length > 0 && privatePart.length > 0);
                    }
                    require(module.length > 0 && key.equals(RecoveryFiles.fileKey(work)));
                }
                if (Thread.interrupted()) throw new InterruptedException();
                phase = Phase.OUTPUT;
                // Only the two -o invocations expand their source argument to an absolute path.
                String out = result.output(), err = result.stderr();
                if (!artifact.isEmpty()) {
                    String name = command.getLast(), absolute = work.resolve(name).toString();
                    out = out.replace(absolute, name).replace(absolute.replace('\\', '/'), name);
                    err = err.replace(absolute, name).replace(absolute.replace('\\', '/'), name);
                }
                var verified = new Result(result.exitCode(), out, result.timedOut(), result.truncated(), module, err,
                        server, privatePart);
                phase = Phase.CLEANUP;
                return verified;
            }
        } catch (IOException | IllegalArgumentException | NullPointerException | SecurityException invalid) {
            if (Thread.interrupted()) throw new InterruptedException();
            // Never propagate paths, process output or paper data through a filesystem diagnostic.
            throw new Failure(phase);
        }
    }

    record Inputs(Map<String, byte[]> files, Map<String, byte[]> hashes, boolean exporter, Verifier kit) {
        @Override public String toString() { return "Windows verifier inputs"; }
    }

    // WindowsResearchProcess checks the full command line. Keep all scripts fixed and separate from paper data.
    static Inputs prepare(List<String> command, Map<String, byte[]> files, String artifact) throws IOException {
        require(command.size() >= 2);
        // Only exact, input-free version queries may omit the compiler modules.
        if (command.equals(List.of("lean.exe", "--version")) || command.equals(List.of("lake.exe", "--version"))) {
            require(files.isEmpty() && artifact.isEmpty());
            return new Inputs(Map.of(), Map.of(), false,
                    command.getFirst().equals("lean.exe") ? Verifier.LEAN_VERSION : Verifier.LAKE_VERSION);
        }
        var stage = new HashMap<>(files);
        String module = exportModule(command);
        Verifier kit;
        if (command.equals(WindowsLakeComparator.command())) {
            require(artifact.isEmpty() && stage.keySet().equals(COMPARISON));
            kit = Verifier.COMPARE;
            var generated = WindowsLakeComparator.files(stage.remove("comparator.json").clone());
            require(generated.keySet().equals(Set.of("Driver.lean", "Theorems.txt", "Axioms.txt")));
            stage.putAll(generated);
        } else if (!module.isEmpty()) {
            require(artifact.isEmpty() && matches(stage.keySet(), Set.of(module + ".olean", "Symbols.txt")));
            kit = Verifier.EXPORT;
            var generated = WindowsLeanExporter.files(module, stage.remove("Symbols.txt").clone());
            require(generated.keySet().equals(Set.of("Export" + module + ".lean", "Symbols.txt")));
            stage.putAll(generated);
        } else {
            require(matches(stage.keySet(), inputs(command, artifact)));
            // inputs() accepts only the two exact -o commands and the audit script for lean.exe.
            if (command.equals(REPLAY)) kit = Verifier.REPLAY;
            else if (command.getFirst().equals("lean.exe")) kit = Verifier.COMPILE;
            else kit = Verifier.FULL;
        }
        var hashes = new HashMap<String, byte[]>();
        var digest = sha256();
        for (var entry : stage.entrySet()) {
            String name = entry.getKey();
            byte[] bytes = entry.getValue();
            require(bytes != null && (bytes.length > 0 || name.equals("Axioms.txt")));
            hashes.put(name, digest.digest(bytes));
        }
        boolean exporter = !module.isEmpty() || command.getFirst().equals("leanexport.exe");
        return new Inputs(Map.copyOf(stage), Map.copyOf(hashes), exporter, kit);
    }

    // Lean's module header produces two additional regions. Both belong to the same, exact input stem.
    private static boolean matches(Set<String> actual, Set<String> expected) {
        if (actual.equals(expected)) return true;
        if (actual.size() != expected.size() + 2 || !actual.containsAll(expected)) return false;
        for (String name : expected) {
            if (name.endsWith(".olean")) return actual.contains(name + ".server") && actual.contains(name + ".private");
        }
        return false;
    }

    private static String exportModule(List<String> command) {
        for (String module : List.of("Challenge", "Solution"))
            if (command.equals(WindowsLeanExporter.command(module))) return module;
        return "";
    }

    // The arrays may be large. Hash the exact chunks written and reject changes since entry before launch.
    private static void stage(Path work, Inputs inputs) throws IOException, InterruptedException {
        if (inputs.files().isEmpty()) return;
        long size = inputs.files().values().stream().mapToLong(bytes -> bytes.length).sum();
        // Input arrays are already resident. Staging streams them, with space left for the job's own output.
        require(size <= Files.getFileStore(work).getUsableSpace() / 2);
        var buffer = new byte[64 * 1024];
        var digest = sha256();
        for (var entry : inputs.hashes().entrySet()) {
            byte[] bytes = inputs.files().get(entry.getKey());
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
        if (command.equals(List.of("lean.exe", "Audit.lean"))) return Set.of("Audit.lean", "Solution.olean");
        if (program.equals("leanexport.exe") && (argument.equals("Challenge") || argument.equals("Solution")))
            return Set.of(argument + ".olean");
        if (command.equals(REPLAY)) return Set.of("Solution.ndjson");
        if (program.equals("lake.exe") && argument.equals("comparator"))
            return COMPARISON;
        throw new IOException(ERROR);
    }

    private static void require(boolean value) throws IOException {
        if (!value) throw new IOException(ERROR);
    }
}
