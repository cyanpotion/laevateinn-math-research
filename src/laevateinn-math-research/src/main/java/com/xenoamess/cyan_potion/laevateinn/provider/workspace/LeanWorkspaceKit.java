package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.lean.NativeLeanInventory;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** A disposable Lean type checker. Only the isolated process may execute the resulting files. */
final class LeanWorkspaceKit implements AutoCloseable {
    enum Verifier { FULL, LEAN_VERSION, LAKE_VERSION, COMPILE, EXPORT, REPLAY, COMPARE }

    private static final String RELEASE = "v4.37.1";
    private static final String ROOT = "laevateinn.proof.nativeRoot";
    private static final String INVALID = "需要已安装的本机 Lean 4.37.1 和独立的研究副本。";
    private static final boolean WINDOWS = File.separatorChar == '\\';
    private static final String EXE = WINDOWS ? "lean.exe" : "lean";
    private static final byte[] PROGRAM = (WINDOWS ? "MZ" : "\177ELF").getBytes(US_ASCII);
    private static final byte[] MODULE = ("olean\004\001" + RELEASE.substring(1) + "\0").getBytes(US_ASCII);
    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,100}");
    private record Module(Path source, Path destination, String name) {}

    private final ConcurrentLinkedDeque<Path> created = new ConcurrentLinkedDeque<>();
    private final ConcurrentLinkedQueue<Module> pending = new ConcurrentLinkedQueue<>();
    private final Map<Path, RecoveryFiles.SourceDirectory> moduleSources;
    private final Path tools;
    private final Object key;
    private final boolean includeIr;
    private final int workers;
    private final byte[] buffer = new byte[64 * 1024];
    private long remaining = 1536L * 1024 * 1024;
    private int entries = 12000;

    private LeanWorkspaceKit(Path workspace, boolean verifier, Verifier selection) throws IOException {
        includeIr = verifier && selection != Verifier.COMPARE;
        moduleSources = verifier ? new LinkedHashMap<>() : null;
        workers = verifier ? Math.min(4, Runtime.getRuntime().availableProcessors()) : 1;
        tools = create(workspace.resolve("tools"));
        key = RecoveryFiles.fileKey(tools);
    }

    /** The author runs the installed Lean directly. Only independent checks need a private kit. */
    static Path authorBin(String lock) throws IOException {
        try {
            String version = LeanToolchains.choose(lock).version();
            Path root = RELEASE.equals(version) ? source() : installed(version);
            validate(root, version);
            return root.resolve("bin");
        } catch (IllegalArgumentException | SecurityException failure) {
            throw new IOException(INVALID);
        }
    }

    /** Call once before handing a fresh workspace to the shell. */
    static void install(Path workspace, String lock) throws IOException, InterruptedException {
        install(workspace, lock, null, Verifier.COMPILE);
    }

    /** The verifier uses the very installation selected for its evidence, in a separate AppContainer. */
    static void installVerifier(Path workspace, Path toolchain) throws IOException, InterruptedException {
        installVerifier(workspace, toolchain, Verifier.FULL);
    }

    static void installVerifier(Path workspace, Path toolchain, Verifier kit) throws IOException, InterruptedException {
        require(WINDOWS && toolchain != null && kit != null);
        install(workspace, RELEASE, toolchain, kit);
    }

    private static void install(Path workspace, String lock, Path toolchain, Verifier selection)
            throws IOException, InterruptedException {
        try {
            interrupted();
            require(RELEASE.equals(LeanToolchains.choose(lock).version()));
            Path source = toolchain == null ? source() : toolchain;
            validate(source, RELEASE);
            require(!source.startsWith(workspace) && !workspace.startsWith(source));
            var work = RecoveryFiles.inspect(workspace);
            require(work.attributes().isDirectory());
            Object original = RecoveryFiles.fileKey(source);
            // Module-mode imports may need IR. The fixed comparison driver imports only the default Init.
            try (var kit = new LeanWorkspaceKit(workspace, toolchain != null, selection)) {
                kit.copy(source, selection);
                require(original.equals(RecoveryFiles.fileKey(source)) && work.key().equals(RecoveryFiles.fileKey(workspace)));
                interrupted();
                kit.created.clear();
            }
        } catch (IOException | IllegalArgumentException | DirectoryIteratorException | SecurityException failure) {
            interrupted();
            // Neither the configured installation nor the workspace path belongs in a model response.
            throw new IOException(INVALID);
        }
    }

    // As for native proof replay, an explicit root takes precedence. Never run Elan or search PATH.
    private static Path source() throws IOException {
        String configured = System.getProperty(ROOT);
        return configured == null ? installed(RELEASE) : Path.of(configured);
    }

    private static void validate(Path root, String version) throws IOException {
        require(root.getParent() != null && root.toString().indexOf(File.pathSeparatorChar) < 0
                && RecoveryFiles.attributes(root).isDirectory());
        for (Path dir = root; dir != null; dir = dir.getParent())
            require(Files.notExists(dir.resolve("paper.json"), NOFOLLOW_LINKS));
        var inventory = NativeLeanInventory.inspect(root, version);
        require(inventory.lib() && inventory.version() != NativeLeanInventory.Version.CONFLICT
                && inventory.version() != NativeLeanInventory.Version.UNREADABLE);
        Path executable = root.resolve("bin").resolve(EXE);
        require(RecoveryFiles.attributes(executable).isRegularFile() && Files.isExecutable(executable)
                && Files.notExists(root.resolve(WINDOWS ? "bin/elan.exe" : "bin/elan"), NOFOLLOW_LINKS));
    }

    private static Path installed(String version) throws IOException {
        // Check the local parent before enumerating toolchains, including an explicit ELAN_HOME.
        String home = System.getenv("ELAN_HOME");
        Path elan = home == null || home.isBlank() ? Path.of(System.getProperty("user.home"), ".elan") : Path.of(home);
        require(RecoveryFiles.attributes(elan.resolve("toolchains")).isDirectory());
        return LeanToolchains.installed().stream().filter(choice -> version.equals(choice.version()))
                .map(choice -> Path.of(choice.localRoot())).findFirst().orElseThrow(IOException::new);
    }

    private void runtime(Path source, Path destination) throws IOException, InterruptedException {
        for (String name : List.of("libInit_shared", "libleanshared", "libleanshared_1", "libleanshared_2",
                "libleanshared_3")) {
            String library = name + (WINDOWS ? ".dll" : ".so");
            Path original = source.resolve(library);
            if (!WINDOWS && name.startsWith("libleanshared_") && Files.notExists(original, NOFOLLOW_LINKS)) continue;
            file(original, destination.resolve(library), PROGRAM);
        }
    }

    private void copy(Path root, Verifier selection) throws IOException, InterruptedException {
        Path bin = create(tools.resolve("bin"));
        if (WINDOWS) {
            Path source = root.resolve("bin");
            runtime(source, bin);
            var programs = switch (selection) {
                case LEAN_VERSION, COMPILE -> List.of("lean.exe");
                case LAKE_VERSION -> List.of("libLake_shared.dll", "lake.exe");
                case REPLAY -> List.of("libLake_shared.dll", "leanchecker.exe");
                case EXPORT, COMPARE -> List.of("libLake_shared.dll", "lean.exe");
                case FULL -> List.of("libLake_shared.dll", "leanexport.exe", "leanchecker.exe", "lake.exe", "lean.exe");
            };
            for (String name : programs) file(source.resolve(name), bin.resolve(name), PROGRAM);
            // The standalone kernel checker replays the export directly, without importing Lean modules.
            if (selection == Verifier.LEAN_VERSION || selection == Verifier.LAKE_VERSION || selection == Verifier.REPLAY)
                return;
        }
        Path lib = create(tools.resolve("lib"));
        Path modules = create(lib.resolve("lean"));
        Path source = root.resolve("lib/lean");
        if (!WINDOWS) runtime(source, modules);
        if (moduleSources != null) register(source);
        var groups = selection == Verifier.COMPARE ? List.of("Init") : List.of("Init", "Std");
        for (String group : groups) {
            if (group.equals("Std") && Files.notExists(source.resolve("Std.olean"), NOFOLLOW_LINKS)) continue;
            module(source, modules, group);
            directory(source.resolve(group), modules.resolve(group), 0);
        }
        if (!pending.isEmpty()) copyPending();
        // The map was populated on the installer thread before launching workers. All
        // source directories must still match before any of the tools can be executed.
        if (moduleSources != null) {
            for (var directory : moduleSources.values()) {
                interrupted();
                directory.verifyUnchanged();
            }
        }
        if (!WINDOWS) {
            Path exe = bin.resolve(EXE);
            file(root.resolve("bin").resolve(EXE), exe, PROGRAM);
            Files.setAttribute(exe, "posix:permissions", PosixFilePermissions.fromString("rwx------"), NOFOLLOW_LINKS);
        }
    }

    private void directory(Path source, Path destination, int depth) throws IOException, InterruptedException {
        interrupted();
        require(depth < 24);
        register(source);
        create(destination);
        try (var children = Files.newDirectoryStream(source)) {
            for (Path child : children) {
                interrupted();
                require(--entries >= 0);
                String name = child.getFileName().toString();
                if (name.endsWith(".olean")) {
                    String stem = name.substring(0, name.length() - ".olean".length());
                    if (NAME.matcher(stem).matches()) module(source, destination, stem);
                } else if (NAME.matcher(name).matches() && Files.isDirectory(child, NOFOLLOW_LINKS)) {
                    directory(child, destination.resolve(name), depth + 1);
                }
            }
        }
    }

    private void register(Path directory) throws IOException {
        if (moduleSources == null) require(RecoveryFiles.attributes(directory).isDirectory());
        else require(moduleSources.put(directory, new RecoveryFiles.SourceDirectory(directory)) == null);
    }

    private void module(Path source, Path destination, String name) throws IOException, InterruptedException {
        if (workers == 1) copyModule(source, destination, name, buffer);
        else pending.add(new Module(source, destination, name));
    }

    // Collect names and create directories on the installer thread. Each worker then checks and
    // copies complete modules into this workspace, with no writes shared between workspaces.
    private void copyPending() throws IOException, InterruptedException {
        int count = Math.min(workers, pending.size());
        var pool = Executors.newFixedThreadPool(count, Thread.ofPlatform().name("lean-module-", 0).factory());
        try {
            var tasks = new ExecutorCompletionService<Void>(pool);
            for (int i = 0; i < count; i++) {
                tasks.submit(() -> {
                    byte[] block = new byte[buffer.length];
                    for (Module next; (next = pending.poll()) != null;)
                        copyModule(next.source(), next.destination(), next.name(), block);
                    return null;
                });
            }
            for (int i = 0; i < count; i++) tasks.take().get();
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof InterruptedException cancelled) throw cancelled;
            if (failure.getCause() instanceof Error error) throw error;
            throw new IOException(INVALID);
        } finally {
            // Stop siblings on failure or cancellation, and join every writer before rollback.
            pool.shutdownNow();
            pool.close();
        }
    }

    private void copyModule(Path source, Path destination, String name, byte[] block)
            throws IOException, InterruptedException {
        for (String suffix : List.of(".olean", ".olean.server", ".olean.private"))
            file(source.resolve(name + suffix), destination.resolve(name + suffix), MODULE, block);
        if (includeIr) {
            file(source.resolve(name + ".ir"), destination.resolve(name + ".ir"), MODULE, block);
            // A meta import can need a private dependency's IR signature. Older local subsets may omit it.
            Path signature = source.resolve(name + ".ir.sig");
            if (!Files.notExists(signature, NOFOLLOW_LINKS))
                file(signature, destination.resolve(name + ".ir.sig"), MODULE, block);
        }
    }

    private void file(Path source, Path destination, byte[] header) throws IOException, InterruptedException {
        file(source, destination, header, buffer);
    }

    private synchronized void reserve(long size) throws IOException {
        require(size <= remaining);
        remaining -= size;
    }

    private void file(Path source, Path destination, byte[] header, byte[] buffer)
            throws IOException, InterruptedException {
        interrupted();
        var parent = moduleSources == null ? null : moduleSources.get(source.getParent());
        var before = parent == null ? RecoveryFiles.inspect(source) : parent.inspectFile(source);
        long size = before.attributes().size();
        require(before.attributes().isRegularFile() && size > header.length);
        reserve(size);
        try (var in = Files.newInputStream(source, NOFOLLOW_LINKS)) {
            require(Arrays.equals(header, in.readNBytes(header.length)));
            // Fresh files inherit the workspace's permissions. Never copy ACLs, links or metadata.
            try (var out = Files.newOutputStream(destination, CREATE_NEW, NOFOLLOW_LINKS)) {
                created.push(destination);
                out.write(header);
                long left = size - header.length;
                for (int n; (n = in.read(buffer)) >= 0;) {
                    interrupted();
                    require((left -= n) >= 0);
                    out.write(buffer, 0, n);
                }
                require(left == 0);
            }
        }
        var after = parent == null ? RecoveryFiles.inspect(source) : parent.inspectFile(source);
        require(before.key().equals(after.key()) && size == after.attributes().size()
                && before.attributes().lastModifiedTime().equals(after.attributes().lastModifiedTime()));
    }

    private Path create(Path directory) throws IOException {
        created.push(Files.createDirectory(directory));
        return directory;
    }

    // On failure the caller can still offer a plain shell. Undo only this attempt's new files.
    @Override public void close() throws IOException {
        if (created.isEmpty()) return;
        require(key.equals(RecoveryFiles.fileKey(tools)));
        for (Path path : created) {
            RecoveryFiles.attributes(path);
            Files.delete(path);
        }
    }

    private static void require(boolean ok) throws IOException {
        if (!ok) throw new IOException(INVALID);
    }

    private static void interrupted() throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
    }
}
