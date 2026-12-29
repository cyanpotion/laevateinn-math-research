package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.WRITE;

/** Exclusive access to a paper's persistent work tree and its separate local state. */
final class PaperDirectory implements AutoCloseable {
    static final String STATE = ".workspace-state";
    private static final String UNAVAILABLE = "无法独占本篇工作目录，请检查论文库、目录权限或其他正在处理本篇的窗口。";
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,96}");
    private static final Pattern CANONICAL = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    // On POSIX, closing another descriptor for a locked file can release this process's lock.
    // Exclude contenders in this JVM before even opening the lock file.
    private static final Set<Path> ACTIVE = ConcurrentHashMap.newKeySet();

    private final Path paper;
    private final FileLock lock;

    private PaperDirectory(Path paper, FileLock lock) {
        this.paper = paper;
        this.lock = lock;
    }

    static PaperDirectory acquire(Path home, Path collection, UUID id) throws IOException {
        if (id == null) throw new IOException(UNAVAILABLE);
        return acquire(home, collection, id.toString());
    }

    static PaperDirectory acquire(Path home, Path collection, String id) throws IOException {
        if (home == null || collection == null || id == null || !ID.matcher(id).matches())
            throw new IOException(UNAVAILABLE);
        try {
            Path game = home.toAbsolutePath().normalize();
            Path shelf = collection.toAbsolutePath().normalize();
            var keys = new LinkedHashMap<Path, Object>();
            keys.put(game, directory(game));
            keys.put(shelf, directory(shelf));
            // The default shelf moves with the installation. Hash external paths and opaque,
            // case-sensitive legacy IDs so they cannot alias one another on a case-insensitive disk.
            Path base = game.resolve("research-workspaces");
            String key = game.resolve("researches").equals(shelf)
                    ? (CANONICAL.matcher(id).matches() ? id : digest(id))
                    : digest(shelf.toRealPath().toUri().toASCIIString() + "\0" + id);
            Path paper = base.resolve("paper-" + key);
            if (!ACTIVE.add(paper)) throw new IOException();
            FileChannel channel = null;
            boolean acquired = false;
            try {
                keys.put(base, createDirectory(base));
                keys.put(paper, createDirectory(paper));
                Path state = paper.resolve(STATE);
                keys.put(state, createDirectory(state));
                Path file = state.resolve(".paper.lock");
                try {
                    Files.createFile(file);
                } catch (FileAlreadyExistsException existing) {
                    // Never truncate, replace or remove the lock shared by cooperating processes.
                }
                Object fileKey = lockKey(file);
                channel = FileChannel.open(file, WRITE, NOFOLLOW_LINKS);
                FileLock lock = channel.tryLock();
                if (lock == null) throw new IOException();
                for (var entry : keys.entrySet()) {
                    if (!entry.getValue().equals(directory(entry.getKey()))) throw new IOException();
                }
                if (!lock.isValid() || !fileKey.equals(lockKey(file))) throw new IOException();
                var directory = new PaperDirectory(paper, lock);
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
