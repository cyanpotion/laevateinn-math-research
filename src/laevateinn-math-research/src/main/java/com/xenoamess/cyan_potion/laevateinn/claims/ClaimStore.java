package com.xenoamess.cyan_potion.laevateinn.claims;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Edition isolation and optimistic edits on top of the game's private profile storage. */
final class ClaimStore {
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private final Path profile;

    ClaimStore(Path profile) {
        this.profile = profile.toAbsolutePath();
    }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static String name(String paperId, int edition) throws IOException {
        if (edition < 1 || paperId == null || !paperId.matches("[A-Za-z0-9_-]{1,96}")) {
            throw new IOException("请核对结论清单的论文编号和版本");
        }
        // Keep IDs distinct on case-insensitive systems and avoid Windows device names.
        return digest(paperId) + "-" + edition + ".txt";
    }

    private static String decode(Optional<byte[]> data) throws IOException {
        if (data.isEmpty()) return "";
        byte[] bytes = data.orElseThrow();
        if (bytes.length == 0 || bytes.length > MAX_BYTES) throw new IOException("结论清单已损坏或过大");
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    String read(String paperId, int edition) throws IOException {
        return decode(ProfileFiles.read(profile, "claims", name(paperId, edition), MAX_BYTES));
    }

    void write(String paperId, int edition, String expected, String updated) throws IOException {
        if (updated == null || updated.isEmpty() || updated.length() > MAX_BYTES) {
            throw new IOException("请检查结论清单的长度");
        }
        ByteBuffer bytes = UTF_8.newEncoder().encode(CharBuffer.wrap(updated));
        if (bytes.remaining() > MAX_BYTES) throw new IOException("结论清单过大");
        byte[] next = new byte[bytes.remaining()];
        bytes.get(next);
        ProfileFiles.update(profile, "claims", name(paperId, edition), current -> {
            if (!decode(current).equals(expected)) throw new IOException("结论清单已更新，请重新打开核对");
            return next;
        });
    }
}
