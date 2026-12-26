package com.xenoamess.cyan_potion.laevateinn.preprints;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.SYNC;
import static java.nio.file.StandardOpenOption.WRITE;

/** Profile-only storage for validated public metadata, never for credentials or release authority. */
final class ReleaseDraft {
    private static final int MAX_BYTES = 512 * 1024;

    private ReleaseDraft() {}

    static String read(Path profile, String paperId, int edition, String pdfSha) throws IOException {
        Path file = location(profile, paperId, edition, pdfSha);
        if (Files.notExists(file, NOFOLLOW_LINKS)) return "";
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.equals(file.toRealPath())) {
            throw new IOException("请核对预印本草稿文件。");
        }
        try (var in = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) throw new IOException("预印本草稿过大。");
            String data = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            int end = data.indexOf('\n');
            if (end > 0) {
                String form = data.substring(end + 1);
                if (!form.isBlank() && data.equals(encode(file, pdfSha, form))) return form;
            }
            throw new IOException("草稿损坏或与本版 PDF 不符，请核对本地档案。");
        }
    }

    // JVM serialization prevents overlapping lock exceptions. The file lock also covers other windows.
    static synchronized void save(Path profile, String paperId, int edition, String pdfSha,
                                  String expected, String value) throws IOException {
        Path file = location(profile, paperId, edition, pdfSha);
        if (value == null || value.isBlank() || value.length() > MAX_BYTES || !UTF_8.newEncoder().canEncode(value)) {
            throw new IOException("请核对预印本草稿内容。");
        }
        byte[] data = encode(file, pdfSha, value).getBytes(UTF_8);
        if (data.length > MAX_BYTES) throw new IOException("预印本草稿过大。");
        Path directory = file.getParent();
        Files.createDirectories(directory.getParent());
        try {
            restrict(Files.createDirectory(directory), true);
        } catch (FileAlreadyExistsException existing) {
            // The directory may already be in use by a different process.
        }
        location(profile, paperId, edition, pdfSha);
        try (var channel = FileChannel.open(directory.resolve("drafts.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
             var _ = channel.lock()) {
            if (!read(profile, paperId, edition, pdfSha).equals(expected)) {
                throw new IOException("预印本草稿已变更，请重新打开后核对。");
            }
            Path temp = Files.createTempFile(directory, "edit-", ".tmp");
            try {
                restrict(temp, false);
                Files.write(temp, data, WRITE, SYNC, NOFOLLOW_LINKS);
                Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        }
    }

    private static Path location(Path profile, String id, int edition, String sha) throws IOException {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,96}") || edition < 1
                || sha == null || !sha.matches("[0-9a-f]{64}")) {
            throw new IOException("请核对论文编号、版号与 PDF 摘要。");
        }
        Path dir = profile.toAbsolutePath().normalize().resolve("preprint-drafts");
        for (Path path = dir; path != null; path = path.getParent()) {
            if (Files.notExists(path, NOFOLLOW_LINKS)) continue;
            if (!Files.isDirectory(path, NOFOLLOW_LINKS) || !path.equals(path.toRealPath())
                    || Files.exists(path.resolve("paper.json"), NOFOLLOW_LINKS)) {
                throw new IOException("请选择独立于论文的本机档案目录。");
            }
        }
        return dir.resolve(hash(id + ":" + edition) + ".draft");
    }

    // The digest covers the complete form and its binding, including whitespace and line endings.
    private static String encode(Path file, String sha, String value) {
        return "v1 " + hash(file.getFileName() + ":" + sha + ":" + value) + "\n" + value;
    }

    private static String hash(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    // As for the identity book, only change permissions on entries we just created.
    private static void restrict(Path path, boolean directory) throws IOException {
        if (Files.getFileAttributeView(path, PosixFileAttributeView.class, NOFOLLOW_LINKS) != null) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(directory ? "rwx------" : "rw-------"));
            return;
        }
        var acl = Files.getFileAttributeView(path, AclFileAttributeView.class, NOFOLLOW_LINKS);
        if (acl == null) throw new IOException("本机档案目录不支持私有文件权限。");
        acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
    }
}
