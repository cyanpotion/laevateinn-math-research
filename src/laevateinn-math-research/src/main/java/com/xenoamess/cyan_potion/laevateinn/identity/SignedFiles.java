package com.xenoamess.cyan_potion.laevateinn.identity;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

/** An immutable, private copy of already compiled material. No paper workspace or external tools. */
public final class SignedFiles {
    private static final int MAX_SOURCE = 4 * 1024 * 1024;
    private static final int MAX_PDF = 32 * 1024 * 1024;
    private static final Set<String> NAMES = Set.of("main.tex", "main.pdf", "SHA256SUMS");

    private SignedFiles() {}

    /** Publish a complete directory once. A duplicate save must match both original files. */
    public static Path save(Path profile, String paperId, int edition, String source, byte[] pdf) throws IOException {
        try {
            byte[] tex = encode(source);
            Path target = destination(profile, paperId, edition, tex);
            require(pdf != null && pdf.length > 0 && pdf.length <= MAX_PDF);
            byte[] copy = pdf.clone();
            if (!present(target)) publish(profile, target, tex, copy);
            return verify(target, tex, copy);
        } catch (IOException | RuntimeException unsafe) {
            // File system exceptions may contain the full profile path, including the player's name.
            throw new IOException("无法安全保存署名副本，请核对原件、目录权限和磁盘空间。已有文件不会被覆盖。");
        }
    }

    /** Read-only. Absence is distinct from a partial, changed, redirected or non-private copy. */
    public static Path locate(Path profile, String paperId, int edition, String source) throws IOException {
        try {
            byte[] tex = encode(source);
            Path target = destination(profile, paperId, edition, tex);
            if (present(target)) return verify(target, tex, null);
        } catch (IOException | RuntimeException unsafe) {
            throw new IOException("署名副本的文件、校验清单或私有权限无法核实，请检查原件。");
        }
        throw new NoSuchFileException("未找到本版署名副本");
    }

    private static byte[] encode(String source) throws IOException {
        require(source != null && source.length() <= MAX_SOURCE && !source.isBlank()
                && UTF_8.newEncoder().canEncode(source));
        byte[] bytes = source.getBytes(UTF_8);
        require(bytes.length <= MAX_SOURCE);
        return bytes;
    }

    private static Path destination(Path profile, String id, int edition, byte[] source) throws IOException {
        require(profile != null && profile.isAbsolute() && profile.getParent() != null
                && profile.equals(profile.normalize()) && edition > 0
                && id != null && id.matches("[A-Za-z0-9_-]{1,96}")
                && !id.matches("(?i)con|prn|aux|nul|com[0-9]|lpt[0-9]"));
        return profile.resolve("signed-copies").resolve(id).resolve("v" + edition + "-" + hash(source));
    }

    private static String hash(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static byte[] manifest(byte[] tex, byte[] pdf) {
        return (hash(tex) + "  main.tex\n" + hash(pdf) + "  main.pdf\n").getBytes(UTF_8);
    }

    private static boolean present(Path path) throws IOException {
        try {
            RecoveryFiles.attributes(path);
            return true;
        } catch (NoSuchFileException absent) {
            return false;
        }
    }

    private static Object directory(Path path) throws IOException {
        require(RecoveryFiles.attributes(path).isDirectory());
        return RecoveryFiles.fileKey(path);
    }

    // Only create missing components after checking existing ancestors. Never change profile permissions.
    private static void create(Path path, Path profile) throws IOException {
        if (!present(path)) {
            if (path.getParent().getParent() != null) create(path.getParent(), profile);
            try {
                Files.createDirectory(path);
                directory(path);
                if (!path.equals(profile) && path.startsWith(profile)) permissions(path, true, true);
            } catch (FileAlreadyExistsException race) {
                // Another export created this component. Validate it like any other existing directory.
            }
        }
        directory(path);
    }

    private static void publish(Path profile, Path target, byte[] tex, byte[] pdf) throws IOException {
        Path parent = target.getParent();
        create(parent, profile);
        Object parentKey = directory(parent);
        if (present(target)) return;
        Path staging = Files.createTempDirectory(parent, ".signed-");
        Object key = directory(staging);
        var owned = new LinkedHashMap<Path, Object>();
        boolean moved = false;
        try {
            permissions(staging, true, true);
            write(staging.resolve("main.tex"), tex, key, owned);
            write(staging.resolve("main.pdf"), pdf, key, owned);
            write(staging.resolve("SHA256SUMS"), manifest(tex, pdf), key, owned);
            verify(staging, tex, pdf);
            require(parentKey.equals(directory(parent)) && key.equals(directory(staging)));
            if (present(target)) return;
            try {
                // Same-directory rename. Concurrent complete, nonempty directories cannot replace each other.
                Files.move(staging, target, ATOMIC_MOVE);
                moved = true;
            } catch (IOException raced) {
                if (!present(target)) throw raced;
                // The caller checks the winner's exact bytes before returning success.
            }
        } finally {
            if (!moved && key.equals(directory(staging))) {
                // Never recursively delete a directory or clean up a different writer's temporary files.
                for (var entry : owned.entrySet()) {
                    Path path = entry.getKey();
                    if (present(path) && key.equals(directory(staging))
                            && entry.getValue().equals(RecoveryFiles.fileKey(path))) Files.delete(path);
                }
                if (key.equals(directory(staging))) Files.delete(staging);
            }
        }
    }

    private static void write(Path file, byte[] bytes, Object key, Map<Path, Object> owned) throws IOException {
        require(key.equals(directory(file.getParent())));
        try (var channel = FileChannel.open(file, CREATE_NEW, WRITE, NOFOLLOW_LINKS)) {
            owned.put(file, RecoveryFiles.fileKey(file));
            permissions(file, false, true);
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
    }

    private static Path verify(Path folder, byte[] source, byte[] expectedPdf) throws IOException {
        Object key = directory(folder);
        var before = snapshot(folder);
        byte[] tex = RecoveryFiles.read(folder.resolve("main.tex"), source.length);
        require(Arrays.equals(tex, source));
        byte[] pdf = RecoveryFiles.read(folder.resolve("main.pdf"), expectedPdf == null ? MAX_PDF : expectedPdf.length);
        require(pdf.length > 0 && (expectedPdf == null || Arrays.equals(pdf, expectedPdf)));
        byte[] sums = manifest(tex, pdf);
        require(Arrays.equals(RecoveryFiles.read(folder.resolve("SHA256SUMS"), sums.length), sums));
        require(before.equals(snapshot(folder)) && key.equals(directory(folder)));
        return folder;
    }

    private record Entry(Object key, long size, FileTime modified) { }

    // A per-file read check alone cannot detect replacement of main.tex while a large PDF is being read.
    private static Map<String, Entry> snapshot(Path folder) throws IOException {
        permissions(folder, true, false);
        var entries = new LinkedHashMap<String, Entry>();
        try (var children = Files.newDirectoryStream(folder)) {
            for (Path file : children) {
                String name = file.getFileName().toString();
                require(NAMES.contains(name) && !entries.containsKey(name));
                var attributes = RecoveryFiles.attributes(file);
                require(attributes.isRegularFile());
                permissions(file, false, false);
                entries.put(name, new Entry(RecoveryFiles.fileKey(file), attributes.size(), attributes.lastModifiedTime()));
            }
        }
        require(entries.keySet().equals(NAMES));
        return entries;
    }

    // Restrict only a fresh empty entry. Reading an existing copy must never repair its permissions.
    private static void permissions(Path path, boolean folder, boolean fresh) throws IOException {
        var posix = Files.getFileAttributeView(path, PosixFileAttributeView.class, NOFOLLOW_LINKS);
        if (posix != null) {
            var expected = PosixFilePermissions.fromString(folder ? "rwx------" : "rw-------");
            if (fresh) posix.setPermissions(expected);
            require(expected.equals(posix.readAttributes().permissions()));
            return;
        }
        var acl = Files.getFileAttributeView(path, AclFileAttributeView.class, NOFOLLOW_LINKS);
        require(acl != null);
        var owner = acl.getOwner();
        if (fresh) acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
        var allowed = acl.getAcl().stream().filter(entry -> entry.type() == AclEntryType.ALLOW).toList();
        require(!allowed.isEmpty() && allowed.stream().allMatch(entry -> entry.principal().equals(owner)));
    }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException();
    }
}
