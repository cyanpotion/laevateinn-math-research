package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

/** Exclusive access to a paper's persistent work tree and its separate local state. */
final class PaperDirectory implements AutoCloseable {
    static final String STATE = ".workspace-state";
    private static final String LOCK = ".paper.lock";
    private static final String UNAVAILABLE = "无法独占本篇工作目录，请检查论文库、目录权限或其他正在处理本篇的窗口。";
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,96}");
    private static final Pattern CANONICAL = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    // On POSIX, closing another descriptor for a locked file can release this process's lock.
    // Exclude contenders in this JVM before even opening the lock file.
    private static final Set<Path> ACTIVE = ConcurrentHashMap.newKeySet();

    private final Path paper;
    private final FileLock lock;

    private final String id;

    String id() { return id; }

    private PaperDirectory(Path paper, FileLock lock, String id) {
        this.id = id;
        this.paper = paper;
        this.lock = lock;
    }

    static PaperDirectory acquire(Path home, Path collection, UUID id) throws IOException {
        if (id == null) throw new IOException(UNAVAILABLE);
        return acquire(home, collection, id.toString());
    }

    // Reserve the legacy path before opening its lock file, even for a read-only probe.
    private static Path reserveLegacy(Path home, Path collection, String id, Map<Path, Object> keys) throws IOException {
        if (home == null || collection == null || id == null || !ID.matcher(id).matches())
            throw new IOException(UNAVAILABLE);
        Path game = home.toAbsolutePath().normalize();
        Path shelf = collection.toAbsolutePath().normalize();
        keys.put(game, directory(game));
        keys.put(shelf, directory(shelf));
        Path paper = legacyPath(game, shelf, id);
        if (!ACTIVE.add(paper)) throw new IOException();
        return paper;
    }

    /** Caller has inspected the absolute, normalized installation and collection directories. */
    static Path legacyPath(Path game, Path shelf, String id) throws IOException {
        if (id == null || !ID.matcher(id).matches()) throw new IOException(UNAVAILABLE);
        // The default shelf moves with the installation. Hash external paths and opaque,
        // case-sensitive legacy IDs so they cannot alias one another on a case-insensitive disk.
        Path base = game.resolve("research-workspaces");
        String key = game.resolve("researches").equals(shelf)
                ? (CANONICAL.matcher(id).matches() ? id : digest(id))
                : digest(shelf.toRealPath().toUri().toASCIIString() + "\0" + id);
        return base.resolve("paper-" + key);
    }

    static PaperDirectory acquire(Path home, Path collection, String id) throws IOException {
        return acquire(home, collection, id, false);
    }

    private static PaperDirectory acquire(Path home, Path collection, String id, boolean legacy) throws IOException {
        if (home == null || collection == null || id == null || !ID.matcher(id).matches())
            throw new IOException(UNAVAILABLE);
        try {
            var keys = new LinkedHashMap<Path, Object>();
            Path game = home.toAbsolutePath().normalize();
            Path shelf = collection.toAbsolutePath().normalize();
            keys.put(game, directory(game));
            keys.put(shelf, directory(shelf));
            var store = new PaperStore(shelf);
            // Some standalone tools work before a notebook exists. Never create a second
            // working tree in the installation once this identity belongs to a manuscript.
            boolean managed = !legacy && store.exists(id);
            Path paper;
            if (managed) {
                Path root = store.open(id).directory();
                keys.put(root, directory(root));
                paper = root.resolve("private/workspace");
                if (!ACTIVE.add(paper)) throw new IOException();
            } else {
                paper = reserveLegacy(home, collection, id, keys);
            }
            FileChannel channel = null;
            boolean acquired = false;
            try {
                Path base = paper.getParent();
                keys.put(base, createDirectory(base));
                if (managed && Files.notExists(paper, NOFOLLOW_LINKS) && locateLegacy(game, shelf, id).isPresent()) {
                    try (var old = acquire(game, shelf, id, true)) {
                        verifyDirectories(keys);
                        ProjectWorkspaceMigration.importLegacy(old.root(), paper, id);
                    }
                }
                keys.put(paper, createDirectory(paper));
                Path state = paper.resolve(STATE);
                keys.put(state, createDirectory(state));
                Path file = state.resolve(LOCK);
                try {
                    Files.createFile(file);
                } catch (FileAlreadyExistsException existing) {
                    // Never truncate, replace or remove the lock shared by cooperating processes.
                }
                Object fileKey = lockKey(file);
                channel = FileChannel.open(file, WRITE, NOFOLLOW_LINKS);
                FileLock lock = channel.tryLock();
                verifyLock(keys, file, fileKey, lock);
                var directory = new PaperDirectory(paper, lock, managed ? id : null);
                acquired = true;
                return directory;
            } finally {
                if (!acquired) {
                    try {
                        if (channel != null) channel.close();
                    } finally {
                        ACTIVE.remove(paper);
                    }
                }
            }
        } catch (IOException | OverlappingFileLockException | SecurityException failure) {
            throw new IOException(UNAVAILABLE);
        }
    }

    static Optional<Path> locateLegacy(Path home, Path collection, String id) throws IOException {
        var keys = new LinkedHashMap<Path, Object>();
        try {
            Path paper;
            try {
                paper = reserveLegacy(home, collection, id, keys);
            } catch (NoSuchFileException missing) {
                return Optional.empty();
            }
            try {
                Path base = paper.getParent();
                try {
                    keys.put(base, directory(base));
                    keys.put(paper, directory(paper));
                } catch (NoSuchFileException missing) {
                    verifyDirectories(keys);
                    return Optional.empty();
                }
                probeLock(keys, paper.resolve(STATE));
                return Optional.of(paper);
            } finally {
                ACTIVE.remove(paper);
            }
        } catch (IOException | OverlappingFileLockException | SecurityException failure) {
            throw new IOException(UNAVAILABLE);
        }
    }

    static void checkIdle(Path root) throws IOException {
        Path paper = root.toAbsolutePath().normalize().resolve("private/workspace");
        if (Files.notExists(paper, NOFOLLOW_LINKS)) return;
        if (!ACTIVE.add(paper)) throw new IOException(UNAVAILABLE);
        try {
            var keys = new LinkedHashMap<Path, Object>();
            keys.put(paper, directory(paper));
            probeLock(keys, paper.resolve(STATE));
        } catch (OverlappingFileLockException | SecurityException failure) {
            throw new IOException(UNAVAILABLE);
        } finally {
            ACTIVE.remove(paper);
        }
    }

    private static void probeLock(Map<Path, Object> keys, Path state) throws IOException {
        Path file = state.resolve(LOCK);
        Object fileKey;
        try {
            keys.put(state, directory(state));
            fileKey = lockKey(file);
        } catch (NoSuchFileException missing) {
            // A restored workspace may have no local state or lock. Never create either.
            verifyDirectories(keys);
            if (!Files.notExists(keys.containsKey(state) ? file : state, NOFOLLOW_LINKS)) throw new IOException();
            return;
        }
        try (var channel = FileChannel.open(file, READ, NOFOLLOW_LINKS);
             var lock = channel.tryLock(0, Long.MAX_VALUE, true)) {
            verifyLock(keys, file, fileKey, lock);
        }
    }

    private static void verifyLock(Map<Path, Object> keys, Path file, Object fileKey, FileLock lock) throws IOException {
        if (lock == null) throw new IOException();
        verifyDirectories(keys);
        if (!lock.isValid() || !fileKey.equals(lockKey(file))) throw new IOException();
    }

    private static void verifyDirectories(Map<Path, Object> keys) throws IOException {
        for (var entry : keys.entrySet()) {
            if (!entry.getValue().equals(directory(entry.getKey()))) throw new IOException();
        }
    }

    private static String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static Object directory(Path path) throws IOException {
        var entry = RecoveryFiles.inspect(path);
        if (!entry.attributes().isDirectory()) throw new IOException();
        return entry.key();
    }

    private static Object createDirectory(Path path) throws IOException {
        try {
            Files.createDirectory(path);
        } catch (FileAlreadyExistsException existing) {
            // Another paper can share the parent directories. Recheck all components either way.
        }
        Object key = directory(path);
        if (!Files.isReadable(path) || !Files.isWritable(path)) throw new IOException();
        return key;
    }

    private static Object lockKey(Path path) throws IOException {
        var entry = RecoveryFiles.inspect(path);
        if (!entry.attributes().isRegularFile() || entry.attributes().size() != 0) throw new IOException();
        return entry.key();
    }

    Path root() { return paper; }
    Path state() { return paper.resolve(STATE); }

    @Override public synchronized void close() throws IOException {
        if (!lock.channel().isOpen()) return;
        try {
            lock.channel().close();
        } finally {
            ACTIVE.remove(paper);
        }
    }
}
