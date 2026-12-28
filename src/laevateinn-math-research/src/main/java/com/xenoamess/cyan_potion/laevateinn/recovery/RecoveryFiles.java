package com.xenoamess.cyan_potion.laevateinn.recovery;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.FileLockInterruptionException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Open only ordinary single-link files. Never run Git, resolve Git references, or follow aliases. */
public final class RecoveryFiles {
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';

    private RecoveryFiles() {}

    /**
     * Wait for an exclusive lease without entering a blocking native lock. On Windows,
     * interrupting a thread in FileChannel.lock can block the caller until the other
     * process releases the file. Keep same-JVM overlap errors visible to callers.
     */
    public static FileLock awaitLock(FileChannel channel) throws IOException {
        while (!Thread.currentThread().isInterrupted()) {
            FileLock held = channel.tryLock();
            if (held != null) return held;
            try {
                Thread.sleep(25);
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            }
        }
        throw new FileLockInterruptionException();
    }

    static final class UnsafePath extends IOException {
        private static final long serialVersionUID = 1L;
    }

    static final class TooLarge extends IOException {
        private static final long serialVersionUID = 1L;
    }

    /**
     * Check every component without following aliases. This metadata check alone does not
     * authorize a path or rule out hard links. Use {@link #read(Path, int)} to read a file.
     *
     * @param path absolute normalized local path inside a caller-approved tree
     * @return attributes for the last component
     * @throws NoSuchFileException when a component is absent
     * @throws IOException on an unsafe path, including a link, junction or special file
     */
    public static BasicFileAttributes attributes(Path path) throws IOException {
        if (path == null || path.getFileSystem() != java.nio.file.FileSystems.getDefault()
                || !path.isAbsolute() || !path.normalize().equals(path) || WINDOWS && path.toString().startsWith("\\\\")) {
            throw new UnsafePath();
        }
        Path cursor = path.getRoot();
        for (Path part : path) {
            cursor = cursor.resolve(part);
            var attrs = Files.readAttributes(cursor, BasicFileAttributes.class, NOFOLLOW_LINKS);
            if (attrs.isSymbolicLink() || attrs.isOther()
                    || WINDOWS && ((int) Files.getAttribute(cursor, "dos:attributes", NOFOLLOW_LINKS) & 0x400) != 0
                    || !cursor.equals(cursor.toRealPath())) {
                throw new UnsafePath();
            }
            if (cursor.equals(path)) return attrs;
            if (!attrs.isDirectory()) throw new IOException();
        }
        throw new UnsafePath();
    }

    /**
     * Obtain an opaque local identity for either a directory or a single-link regular file.
     * The result can be compared with {@code equals} while checking a workspace for replacement.
     * It does not describe content and is not a permanent ID; the OS may recycle file IDs.
     *
     * @param path absolute normalized local path inside a caller-approved tree
     * @return a non-null identity including the entry type and volume
     * @throws NoSuchFileException when a component is absent
     * @throws IOException on an alias, multiple links or unavailable identity
     */
    public static Object fileKey(Path path) throws IOException {
        return identity(path, attributes(path));
    }

    /** Metadata and opaque identity from one path inspection. Reinspect after any I/O. */
    public record Entry(BasicFileAttributes attributes, Object key) {}

    /**
     * For a caller that needs the type or size as well as the identity, walk the path once.
     * Does not cache metadata or accept attributes obtained outside these checks.
     */
    public static Entry inspect(Path path) throws IOException {
        var attrs = attributes(path);
        return new Entry(attrs, identity(path, attrs));
    }

    private record Key(boolean directory, Object volumeAndFile) {}

    static Object directoryKey(Path directory) throws IOException {
        var attrs = attributes(directory);
        if (!attrs.isDirectory()) throw new UnsafePath();
        return identity(directory, attrs);
    }

    private static Key identity(Path path, BasicFileAttributes attrs) throws IOException {
        if (!attrs.isRegularFile() && !attrs.isDirectory()) throw new UnsafePath();
        if (WINDOWS) return new Key(attrs.isDirectory(), WindowsLinks.fileKey(path, attrs.isDirectory()));
        if (attrs.fileKey() == null || attrs.isRegularFile()
                && !Integer.valueOf(1).equals(Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS))) {
            throw new UnsafePath();
        }
        return new Key(attrs.isDirectory(), attrs.fileKey());
    }

    static boolean present(Path path) throws IOException {
        try {
            attributes(path);
            return true;
        } catch (NoSuchFileException absent) {
            return false;
        }
    }

    /**
     * Read an existing regular file after verifying the path, link count and byte limit.
     * The caller must select the allowed root and supply only approved relative components.
     *
     * @param path absolute normalized local path
     * @param limit maximum byte count, zero for an empty file
     * @return a fresh copy of the bytes
     * @throws NoSuchFileException when a component is absent
     * @throws IOException on an unsafe or changing file, invalid limit, or oversized input
     */
    public static byte[] read(Path path, int limit) throws IOException {
        if (limit < 0) throw new IOException("读取上限不能为负数");
        var before = snapshot(path, limit);
        try (InputStream in = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes((int) before.attributes().size());
            if (in.read() != -1) throw new IOException("读取期间文件增长");
            verify(path, before, bytes.length);
            return bytes;
        }
    }

    static String digest(Path path) throws IOException {
        var before = snapshot(path, 128L * 1024 * 1024);
        try (InputStream in = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            for (int n; (n = in.read(buffer)) >= 0;) {
                total += n;
                if (total > before.attributes().size()) throw new IOException();
                sha.update(buffer, 0, n);
            }
            verify(path, before, total);
            return HexFormat.of().formatHex(sha.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static BasicFileAttributes ordinary(Path path, long limit) throws IOException {
        return snapshot(path, limit).attributes();
    }

    private record Snapshot(BasicFileAttributes attributes, Key key) {}

    private static Snapshot snapshot(Path path, long limit) throws IOException {
        var attrs = attributes(path);
        if (!attrs.isRegularFile()) throw new UnsafePath();
        if (attrs.size() > limit) throw new TooLarge();
        return new Snapshot(attrs, identity(path, attrs));
    }

    private static void verify(Path path, Snapshot before, long size) throws IOException {
        var after = snapshot(path, size);
        if (size != before.attributes.size() || size != after.attributes.size() || !before.key.equals(after.key)
                || !before.attributes.lastModifiedTime().equals(after.attributes.lastModifiedTime())) {
            throw new IOException("读取期间文件或文件身份发生变化");
        }
    }
}
