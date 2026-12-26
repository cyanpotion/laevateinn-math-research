package com.xenoamess.cyan_potion.laevateinn.prior;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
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
import static java.nio.file.StandardOpenOption.WRITE;

/** A local evidence sheet bound to the exact paper revision. Readers never create profile entries. */
final class PriorLedger {
    private static final int LIMIT = 2 * 1024 * 1024;
    private static final int HEADER = 65; // SHA-256 in ASCII hex and one LF

    private PriorLedger() { }

    static String read(Path profile, String paperId, int edition, String digest) throws IOException {
        return load(location(profile, paperId, edition, digest));
    }

    // The monitor serializes JVM writers. The lock file also covers independent game processes.
    static synchronized void write(Path profile, String paperId, int edition, String digest,
                                   String previous, String replacement) throws IOException {
        var file = location(profile, paperId, edition, digest);
        if (replacement == null || replacement.length() > LIMIT || replacement.getBytes(UTF_8).length > LIMIT) {
            throw new IOException("前作证据表缺失或超过 2 MiB");
        }
        var folder = Files.createDirectories(file.getParent());
        checkDirectory(folder);
        try (var channel = FileChannel.open(folder.resolve("save.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
             var lock = channel.lock()) {
            if (!lock.isValid() || !load(file).equals(previous)) {
                throw new IOException("前作证据表已变化，请重新打开并核对");
            }
            if (replacement.equals(previous)) return;
            var temp = Files.createTempFile(folder, "save-", ".tmp");
            try {
                restrict(temp);
                Files.writeString(temp, encode(file, replacement), UTF_8, WRITE, NOFOLLOW_LINKS);
                Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        }
    }

    private static String load(Path file) throws IOException {
        if (Files.notExists(file, NOFOLLOW_LINKS)) return "";
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.equals(file.toRealPath())) {
            throw new IOException("请核对前作证据表文件");
        }
        try (var in = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes(HEADER + LIMIT + 1);
            if (bytes.length > HEADER + LIMIT) throw new IOException("前作证据表过大");
            String data = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            if (data.length() < HEADER) throw new IOException("前作证据表不完整");
            String body = data.substring(HEADER);
            if (!data.equals(encode(file, body))) throw new IOException("前作证据表损坏或版本不符");
            return body;
        }
    }

    private static String encode(Path file, String body) {
        return sha256(file.getFileName() + "\n" + body) + "\n" + body;
    }

    private static Path location(Path profile, String paperId, int edition, String digest) throws IOException {
        if (paperId == null || !paperId.matches("[A-Za-z0-9_-]{1,96}") || edition < 1
                || digest == null || !digest.matches("[a-f0-9]{64}")) {
            throw new IOException("请核对论文编号、版本和稿件摘要");
        }
        var folder = profile.toAbsolutePath().normalize().resolve("prior");
        var ancestor = folder;
        while (Files.notExists(ancestor, NOFOLLOW_LINKS) && ancestor.getParent() != null) {
            ancestor = ancestor.getParent();
        }
        checkDirectory(ancestor);
        return folder.resolve(sha256(paperId + "\n" + edition + "\n" + digest) + ".txt");
    }

    private static void checkDirectory(Path path) throws IOException {
        if (!Files.isDirectory(path, NOFOLLOW_LINKS) || !path.equals(path.toRealPath())) {
            throw new IOException("请使用本地前作证据目录");
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException missing) {
            throw new AssertionError(missing);
        }
    }

    // Modify only the new, empty temporary file. The existing player directory retains its permissions.
    private static void restrict(Path file) throws IOException {
        if (Files.getFileAttributeView(file, PosixFileAttributeView.class, NOFOLLOW_LINKS) != null) {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            return;
        }
        var acl = Files.getFileAttributeView(file, AclFileAttributeView.class, NOFOLLOW_LINKS);
        if (acl == null) throw new IOException("档案目录不支持私有文件权限");
        acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
    }
}
