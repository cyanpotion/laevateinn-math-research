package com.xenoamess.cyan_potion.laevateinn.refdesk;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Player-entered evidence stays with the exact paper, edition and source digest. */
final class ReferenceLedger {
    private static final int LIMIT = 512 * 1024;
    private static final String DIRECTORY = "reference-desk";

    private ReferenceLedger() {}

    static String read(Path profile, String paperId, int edition, String digest) throws IOException {
        String file = filename(paperId, edition, digest);
        return decode(file, ProfileFiles.read(profile, DIRECTORY, file, LIMIT + header(file, "").length()));
    }

    static void save(Path profile, String paperId, int edition, String digest,
                     String previous, String updated) throws IOException {
        String file = filename(paperId, edition, digest);
        if (updated == null || updated.length() > LIMIT || !UTF_8.newEncoder().canEncode(updated)
                || updated.getBytes(UTF_8).length > LIMIT) {
            throw new IOException("请提供不超过 512 KiB 的 UTF-8 引用记录。");
        }
        ProfileFiles.update(profile, DIRECTORY, file, current -> {
            if (!decode(file, current).equals(previous)) {
                throw new IOException("引用记录已更新，请重新打开后核对。");
            }
            return (header(file, updated) + updated).getBytes(UTF_8);
        });
    }

    private static String filename(String paperId, int edition, String digest) throws IOException {
        if (paperId == null || !paperId.matches("[A-Za-z0-9_-]{1,96}") || edition < 1
                || digest == null || !digest.matches("[0-9a-fA-F]{64}")) {
            throw new IOException("引用记录缺少论文、版本或稿件摘要。");
        }
        String key = paperId + "\n" + edition + "\n" + digest.toLowerCase(Locale.ROOT);
        return sha256(key) + ".txt";
    }

    private static String decode(String file, Optional<byte[]> record) throws IOException {
        if (record.isEmpty()) return "";
        // The original format binds the filename and text checksum in one ASCII header.
        int offset = header(file, "").length();
        byte[] bytes = record.orElseThrow();
        if (bytes.length >= offset && bytes.length <= LIMIT + offset) {
            String data = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            if (data.length() >= offset && data.startsWith(header(file, data.substring(offset)))) {
                return data.substring(offset);
            }
        }
        throw new IOException("引用记录损坏或与本版不符，已保留原件。");
    }

    private static String header(String file, String text) {
        return file + "\t" + sha256(text) + "\n";
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
