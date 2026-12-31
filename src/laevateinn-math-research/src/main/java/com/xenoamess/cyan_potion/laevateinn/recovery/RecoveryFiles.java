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
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Open only ordinary single-link files. Never run Git, resolve Git references, or follow aliases. */
public final class RecoveryFiles {
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    static final int BLOCK = 64 * 1024;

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
        return walk(path, List.of());
    }

    /**
     * Reinspect a path in one walk. The nonempty list describes consecutive components from
     * the caller's approved directory through the leaf, in that order. Check aliases even in
     * the prefix above that directory. Call again after I/O, including after writing a copy.
     */
    public static void verifyPath(Path path, List<Entry> expected) throws IOException {
        if (expected == null || expected.isEmpty()) throw new UnsafePath();
        walk(path, expected);
    }

    private static BasicFileAttributes walk(Path path, List<Entry> expected) throws IOException {
        if (path == null || path.getFileSystem() != java.nio.file.FileSystems.getDefault()
                || !path.isAbsolute() || !path.normalize().equals(path) || WINDOWS && path.toString().startsWith("\\\\")) {
            throw new UnsafePath();
        }
        int index = expected.size() - path.getNameCount();
        if (index > 0) throw new UnsafePath();
        Path cursor = path.getRoot();
        for (Path part : path) {
            cursor = cursor.resolve(part);
            boolean leaf = cursor.equals(path);
            var attrs = component(cursor, leaf);
            if (index >= 0) {
                var before = expected.get(index);
                if (!identity(cursor, attrs).equals(before.key()) || attrs.size() != before.attributes().size()
                        || !attrs.lastModifiedTime().equals(before.attributes().lastModifiedTime())) {
                    throw new IOException("读取期间论文工程文件或目录发生变化。");
                }
            }
            index++;
            if (leaf) return attrs;
            if (!attrs.isDirectory()) throw new IOException();
        }
        throw new UnsafePath();
    }

    private static BasicFileAttributes component(Path path, boolean leaf) throws IOException {
        try {
            // Windows toRealPath enumerates every name from the volume root, including
            // the parent. Check each directory for reparse points before descending,
            // then do that full walk once, before accepting the leaf.
            var attrs = metadata(path);
            if (leaf || !WINDOWS || !attrs.isDirectory()) requireRealPath(path);
            return attrs;
        } catch (NoSuchFileException missing) {
            // Even a missing leaf must not hide an alias or an inaccessible directory
            // in the existing prefix. present() treats only a genuine absence as false.
            if (WINDOWS && path.getNameCount() > 1) requireRealPath(path.getParent());
            throw missing;
        }
    }

    private static void requireRealPath(Path path) throws IOException {
        if (!path.equals(path.toRealPath())) throw new UnsafePath();
    }

    private static BasicFileAttributes metadata(Path path) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (attrs.isSymbolicLink() || attrs.isOther()
                || WINDOWS && ((int) Files.getAttribute(path, "dos:attributes", NOFOLLOW_LINKS) & 0x400) != 0) {
            throw new UnsafePath();
        }
        return attrs;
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

    /**
     * A single batch of direct children copied into an unpublished staging area. Inspect each
     * source before and after copying, then verify the full directory path after joining all
     * workers. Discard the whole batch on failure. Never retain this across installations.
     */
    public static final class SourceDirectory {
        private final Path directory;
        private final Entry initial;
        private final Path[] ancestors;

        public SourceDirectory(Path directory) throws IOException {
            initial = inspect(directory);
            if (!initial.attributes().isDirectory()) throw new UnsafePath();
            this.directory = directory;
            ancestors = new Path[directory.getNameCount() - 1];
            Path path = directory;
            for (int i = ancestors.length - 1; i >= 0; i--) ancestors[i] = path = path.getParent();
        }

        public Entry inspectFile(Path file) throws IOException {
            if (file == null || file.getFileSystem() != directory.getFileSystem()
                    || !directory.equals(file.getParent()) || !file.normalize().equals(file)) {
                throw new UnsafePath();
            }
            // Check all reparse flags and the current directory identity on every call.
            // The leaf resolves all names, including its parent, before returning.
            if (WINDOWS) {
                for (var parent : ancestors) {
                    int flags = (int) Files.getAttribute(parent, "dos:attributes", NOFOLLOW_LINKS);
                    if ((flags & 0x410) != 0x10) throw new UnsafePath();
                }
                verify(component(directory, false));
            } else verify(attributes(directory));
            var attrs = component(file, true);
            if (!attrs.isRegularFile()) throw new UnsafePath();
            return new Entry(attrs, identity(file, attrs));
        }

        public void verifyUnchanged() throws IOException {
            verify(attributes(directory));
        }

        private void verify(BasicFileAttributes attrs) throws IOException {
            if (!attrs.isDirectory() || !initial.attributes().lastModifiedTime().equals(attrs.lastModifiedTime())
                    || !initial.key().equals(identity(directory, attrs))) throw new UnsafePath();
        }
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
        return read(path, snapshot(path, limit));
    }

    /** Read the complete verified file when the caller has no format-specific byte limit. */
    public static byte[] read(Path path) throws IOException {
        return read(path, snapshot(path, Long.MAX_VALUE));
    }

    // One array of exactly the checked size. The JVM may have insufficient heap or reject the array length.
    static byte[] allocate(long size) throws IOException {
        if (size < 0 || size > Runtime.getRuntime().maxMemory()) throw new IOException("本机无法分配完整文件所需的内存。");
        try {
            return new byte[Math.toIntExact(size)];
        } catch (ArithmeticException | OutOfMemoryError unavailable) {
            throw new IOException("本机无法分配完整文件所需的内存。", unavailable);
        }
    }

    private static byte[] read(Path path, Snapshot before) throws IOException {
        try (InputStream in = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            byte[] bytes = allocate(before.attributes().size());
            for (int offset = 0; offset < bytes.length;) {
                int n = in.read(bytes, offset, Math.min(BLOCK, bytes.length - offset));
                if (n < 0) throw new IOException("读取期间文件缩短");
                offset += n;
            }
            if (in.read() != -1) throw new IOException("读取期间文件增长");
            verify(path, before, bytes.length);
            return bytes;
        }
    }

    /** Compare an approved regular file with expected bytes, checking identity and size throughout the read. */
    public static boolean matches(Path path, byte[] expected) throws IOException {
        var before = snapshot(path, Long.MAX_VALUE);
        if (before.attributes().size() != expected.length) return false;
        try (InputStream in = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            byte[] block = new byte[Math.min(BLOCK, expected.length)];
            for (int offset = 0; offset < expected.length;) {
                int n = in.read(block, 0, Math.min(block.length, expected.length - offset));
                if (n < 0 || !Arrays.equals(expected, offset, offset + n, block, 0, n)) return false;
                offset += n;
            }
            if (in.read() != -1) return false;
            verify(path, before, expected.length);
            return true;
        }
    }

    /** Stream the complete SHA-256 digest of a local, single-link file and recheck its identity. */
    public static String digest(Path path) throws IOException {
        var before = snapshot(path, Long.MAX_VALUE);
        try (InputStream in = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[BLOCK];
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
