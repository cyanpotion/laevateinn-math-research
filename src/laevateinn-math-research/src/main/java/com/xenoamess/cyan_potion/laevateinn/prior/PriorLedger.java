package com.xenoamess.cyan_potion.laevateinn.prior;

import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.DigestOutputStream;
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
    private static final int HEADER = 65; // SHA-256 in ASCII hex and one LF

    private PriorLedger() { }

    static String read(Path profile, String paperId, int edition, String digest) throws IOException {
        return load(location(profile, paperId, edition, digest));
    }

    // The monitor serializes JVM writers. The lock file also covers independent game processes.
    static synchronized void write(Path profile, String paperId, int edition, String digest,
                                   String previous, String replacement) throws IOException {
        var file = location(profile, paperId, edition, digest);
        if (replacement == null) throw new IOException("缺少前作证据表。");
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
                encode(temp, file, replacement);
                if (Files.size(temp) > Formalization.readBudget())
                    throw new IOException("当前可用内存不足以回读前作证据表，未保存。");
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
        byte[] bytes;
        try {
            bytes = RecoveryFiles.read(file, Formalization.readBudget());
        } catch (IOException unavailable) {
            throw new IOException("无法完整读取前作证据表，请检查文件和本机可用内存。", unavailable);
        }
        if (bytes.length < HEADER) throw new IOException("前作证据表不完整");
        var digest = checksum(file);
        digest.update(bytes, HEADER, bytes.length - HEADER);
        if (!new String(bytes, 0, HEADER, UTF_8).equals(header(digest)))
            throw new IOException("前作证据表损坏或版本不符");
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, HEADER, bytes.length - HEADER)).toString();
    }

    // Preserve the original header while hashing exactly the UTF-8 bytes written to the private temp file.
    private static void encode(Path temp, Path file, String body) throws IOException {
        var digest = checksum(file);
        try (var out = FileChannel.open(temp, WRITE, NOFOLLOW_LINKS);
             var writer = new BufferedWriter(new OutputStreamWriter(
                     new DigestOutputStream(Channels.newOutputStream(out), digest), UTF_8.newEncoder()))) {
            out.position(HEADER);
            writer.write(body);
            writer.flush();
            out.position(0);
            var prefix = UTF_8.encode(header(digest));
            while (prefix.hasRemaining()) out.write(prefix);
        }
    }

    private static MessageDigest checksum(Path file) {
        var digest = sha256();
        digest.update((file.getFileName() + "\n").getBytes(UTF_8));
        return digest;
    }

    private static String header(MessageDigest digest) {
        return HexFormat.of().formatHex(digest.digest()) + "\n";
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
        String key = paperId + "\n" + edition + "\n" + digest;
        return folder.resolve(HexFormat.of().formatHex(sha256().digest(key.getBytes(UTF_8))) + ".txt");
    }

    private static void checkDirectory(Path path) throws IOException {
        if (!Files.isDirectory(path, NOFOLLOW_LINKS) || !path.equals(path.toRealPath())) {
            throw new IOException("请使用本地前作证据目录");
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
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
