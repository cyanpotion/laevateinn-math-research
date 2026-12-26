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
final class RecoveryFiles {
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';

    private RecoveryFiles() {}

    static final class UnsafePath extends IOException {
        private static final long serialVersionUID = 1L;
    }

    static final class TooLarge extends IOException {
        private static final long serialVersionUID = 1L;
    }

    static BasicFileAttributes attributes(Path path) throws IOException {
        if (!path.isAbsolute() || !path.normalize().equals(path) || WINDOWS && path.toString().startsWith("\\\\")) {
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

    static byte[] read(Path path, int limit) throws IOException {
        var before = ordinary(path, limit);
        try (InputStream in = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes(limit + 1);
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

    private static BasicFileAttributes ordinary(Path path, long limit) throws IOException {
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
