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
    private static final int WRITE_BLOCK = 64 * 1024;
    private static final Set<String> NAMES = Set.of("main.tex", "main.pdf", "SHA256SUMS");

    private SignedFiles() {}

    /** Publish a complete directory once. A duplicate save must match both original files. */
    public static Path save(Path profile, String paperId, int edition, String source, byte[] pdf) throws IOException {
        try {
            require(pdf != null && pdf.length > 0);
            var tex = encode(source);
            Path target = destination(profile, paperId, edition, tex.sha256());
            var copy = new Original(pdf.clone());
            if (!present(target)) publish(profile, target, tex, copy);
            return verify(target, tex, copy);
        } catch (OutOfMemoryError unavailable) {
            throw new IOException("本机内存不足，无法保存完整的署名副本。");
        } catch (IOException | RuntimeException unsafe) {
            // File system exceptions may contain the full profile path, including the player's name.
            throw new IOException("无法安全保存署名副本，请核对原件、目录权限和磁盘空间。已有文件不会被覆盖。");
        }
    }

    /** Read-only. Absence is distinct from a partial, changed, redirected or non-private copy. */
    public static Path locate(Path profile, String paperId, int edition, String source) throws IOException {
        try {
            var tex = encode(source);
            Path target = destination(profile, paperId, edition, tex.sha256());
            if (present(target)) return verify(target, tex, null);
        } catch (OutOfMemoryError unavailable) {
            throw new IOException("本机内存不足，无法核对完整的署名副本。");
        } catch (IOException | RuntimeException unsafe) {
            throw new IOException("署名副本的文件、校验清单或私有权限无法核实，请检查原件。");
        }
        throw new NoSuchFileException("未找到本版署名副本");
    }

    private record Original(byte[] bytes, String sha256) {
        Original(byte[] bytes) { this(bytes, hash(bytes)); }
    }

    private static Original encode(String source) throws IOException {
        // Reject unpaired surrogates without encoding the entire manuscript twice.
        require(source != null && !source.isBlank()
                && source.codePoints().noneMatch(c -> Character.getType(c) == Character.SURROGATE));
        return new Original(source.getBytes(UTF_8));
    }

    private static Path destination(Path profile, String id, int edition, String sourceHash) throws IOException {
        require(profile != null && profile.isAbsolute() && profile.getParent() != null
                && profile.equals(profile.normalize()) && edition > 0
                && id != null && id.matches("[A-Za-z0-9_-]{1,96}")
                && !id.matches("(?i)con|prn|aux|nul|com[0-9]|lpt[0-9]"));
        return profile.resolve("signed-copies").resolve(id).resolve("v" + edition + "-" + sourceHash);
    }

    private static String hash(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static byte[] manifest(String texHash, String pdfHash) {
        return (texHash + "  main.tex\n" + pdfHash + "  main.pdf\n").getBytes(UTF_8);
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

    private static void publish(Path profile, Path target, Original tex, Original pdf) throws IOException {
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
            write(staging.resolve("main.tex"), tex.bytes(), key, owned);
            write(staging.resolve("main.pdf"), pdf.bytes(), key, owned);
            write(staging.resolve("SHA256SUMS"), manifest(tex.sha256(), pdf.sha256()), key, owned);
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
            // Limit the temporary direct buffer used by the channel, not the file size.
            while (buffer.position() < bytes.length) {
                buffer.limit(buffer.position() + Math.min(WRITE_BLOCK, bytes.length - buffer.position()));
                while (buffer.hasRemaining()) channel.write(buffer);
            }
            channel.force(true);
        }
    }

    private static Path verify(Path folder, Original source, Original expectedPdf) throws IOException {
        Object key = directory(folder);
        var before = snapshot(folder);
        require(RecoveryFiles.matches(folder.resolve("main.tex"), source.bytes()));
        Path pdf = folder.resolve("main.pdf");
        require(before.get("main.pdf").size() > 0);
        if (expectedPdf != null) require(RecoveryFiles.matches(pdf, expectedPdf.bytes()));
        String pdfHash = expectedPdf == null ? RecoveryFiles.digest(pdf) : expectedPdf.sha256();
        require(RecoveryFiles.matches(folder.resolve("SHA256SUMS"), manifest(source.sha256(), pdfHash)));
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
