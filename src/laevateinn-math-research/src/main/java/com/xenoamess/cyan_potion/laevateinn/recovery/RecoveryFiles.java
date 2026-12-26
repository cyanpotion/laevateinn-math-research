package com.xenoamess.cyan_potion.laevateinn.recovery;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Open only ordinary single-link files. Never run Git, resolve Git references, or follow aliases. */
public final class RecoveryFiles {
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';

    private RecoveryFiles() {}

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
        var before = ordinary(path, limit);
        try (InputStream in = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes((int) before.size());
            if (in.read() != -1) throw new IOException("读取期间文件增长");
            verify(path, before, bytes.length);
            return bytes;
        }
    }

    static String digest(Path path) throws IOException {
        var before = ordinary(path, 128L * 1024 * 1024);
        try (InputStream in = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            for (int n; (n = in.read(buffer)) >= 0;) {
                total += n;
                if (total > before.size()) throw new IOException();
                sha.update(buffer, 0, n);
            }
            verify(path, before, total);
            return HexFormat.of().formatHex(sha.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static BasicFileAttributes ordinary(Path path, long limit) throws IOException {
        var attrs = attributes(path);
        if (!attrs.isRegularFile()) throw new UnsafePath();
        if (attrs.size() > limit) throw new TooLarge();
        if (WINDOWS) {
            WindowsLinks.requireSingleLink(path);
        } else if (!Integer.valueOf(1).equals(Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS))) {
            throw new UnsafePath();
        }
        return attrs;
    }

    private static void verify(Path path, BasicFileAttributes before, long size) throws IOException {
        var after = attributes(path);
        if (size != before.size() || size != after.size() || !Objects.equals(before.fileKey(), after.fileKey())
                || !before.lastModifiedTime().equals(after.lastModifiedTime())) throw new IOException();
    }
}
