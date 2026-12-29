package com.xenoamess.cyan_potion.laevateinn.refdesk;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Player-entered evidence stays with the exact paper, edition and source digest. */
final class ReferenceLedger {
    private ReferenceLedger() {}

    static String read(Path profile, String paperId, int edition, String digest) throws IOException {
        String file = filename(paperId, edition, digest);
        return decode(file, ProfileFiles.readReferenceDesk(profile, file));
    }

    static void save(Path profile, String paperId, int edition, String digest,
                     String previous, String updated) throws IOException {
        String file = filename(paperId, edition, digest);
        if (updated == null) throw new IOException("请提供 UTF-8 引用记录。");
        var body = UTF_8.newEncoder().encode(CharBuffer.wrap(updated));
        byte[] header = header(file, body);
        if (body.remaining() > Integer.MAX_VALUE - header.length) throw new IOException("本机无法完整保存引用记录。");
        ProfileFiles.updateReferenceDesk(profile, file, current -> {
            if (!decode(file, current).equals(previous)) {
                throw new IOException("引用记录已更新，请重新打开后核对。");
            }
            return ByteBuffer.allocate(header.length + body.remaining()).put(header).put(body).array();
        });
    }

    private static String filename(String paperId, int edition, String digest) throws IOException {
        if (paperId == null || !paperId.matches("[A-Za-z0-9_-]{1,96}") || edition < 1
                || digest == null || !digest.matches("[0-9a-fA-F]{64}")) {
            throw new IOException("引用记录缺少论文、版本或稿件摘要。");
        }
        String key = paperId + "\n" + edition + "\n" + digest.toLowerCase(Locale.ROOT);
        return HexFormat.of().formatHex(sha256().digest(key.getBytes(UTF_8))) + ".txt";
    }

    private static String decode(String file, Optional<byte[]> record) throws IOException {
        if (record.isEmpty()) return "";
        // The original format binds the filename and text checksum in one ASCII header.
        int offset = file.length() + 1 + 64 + 1;
        byte[] bytes = record.orElseThrow();
        if (bytes.length >= offset) {
            var body = ByteBuffer.wrap(bytes, offset, bytes.length - offset);
            byte[] header = header(file, body);
            if (Arrays.equals(bytes, 0, offset, header, 0, header.length)) {
                return UTF_8.newDecoder().decode(body).toString();
            }
        }
        throw new IOException("引用记录损坏或与本版不符，已保留原件。");
    }

    private static byte[] header(String file, ByteBuffer body) {
        var sha = sha256();
        sha.update(body.asReadOnlyBuffer());
        return (file + "\t" + HexFormat.of().formatHex(sha.digest()) + "\n").getBytes(UTF_8);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
