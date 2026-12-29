package com.xenoamess.cyan_potion.laevateinn.topics;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collection;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** Local-only exact matches for collections left by the player. Never save paths or send these digests. */
final class PastShelves {
    private static final int ROW_BYTES = 65;
    private static final HexFormat HEX = HexFormat.of();
    private static final Pattern ENTRY = Pattern.compile("[0-9a-f]{64}");
    private final Set<byte[]> entries;

    private PastShelves(Set<byte[]> entries) {
        this.entries = entries;
    }

    static PastShelves read(Path profile) throws IOException {
        try {
            return new PastShelves(decode(ProfileFiles.readPastShelves(profile)));
        } catch (OutOfMemoryError unavailable) {
            throw new IOException("本机内存不足，无法读取完整跨集合查重记录。", unavailable);
        }
    }

    private static TreeSet<byte[]> decode(Optional<byte[]> saved) throws IOException {
        // Unsigned digest order is the same as the lowercase hexadecimal order used by v1.
        var keys = new TreeSet<byte[]>(Arrays::compareUnsigned);
        if (saved.isEmpty()) return keys;
        byte[] bytes = saved.get();
        if (bytes.length == 0 || bytes.length % ROW_BYTES != 0) throw damaged();
        for (int i = 0; i < bytes.length; i += ROW_BYTES) {
            String entry = new String(bytes, i, ROW_BYTES - 1, StandardCharsets.US_ASCII);
            if (bytes[i + ROW_BYTES - 1] != '\n' || !ENTRY.matcher(entry).matches()
                    || !keys.add(HEX.parseHex(entry))) throw damaged();
        }
        return keys;
    }

    private static byte[] encode(Set<byte[]> entries) {
        byte[] result = new byte[Math.multiplyExact(entries.size(), ROW_BYTES)];
        int index = 0;
        for (byte[] digest : entries) {
            for (byte b : digest) {
                result[index++] = (byte) HEX.toHighHexDigit(b);
                result[index++] = (byte) HEX.toLowHexDigit(b);
            }
            result[index++] = '\n';
        }
        return result;
    }

    private static IOException damaged() {
        return new IOException("跨集合查重记录无法核对。请检查本机档案并从备份恢复。");
    }

    private static byte[] fingerprint(String key) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    boolean matches(String key) {
        return !entries.isEmpty() && !key.isEmpty() && entries.contains(fingerprint(key));
    }

    static void remember(Path profile, Collection<String> keys) throws IOException {
        try {
            var additions = new TreeSet<byte[]>(Arrays::compareUnsigned);
            for (String key : keys) if (!key.isEmpty()) additions.add(fingerprint(key));
            if (additions.isEmpty()) return;
            ProfileFiles.updatePastShelves(profile, saved -> {
                var previous = decode(saved);
                previous.addAll(additions);
                return encode(previous);
            });
        } catch (ArithmeticException | OutOfMemoryError unavailable) {
            throw new IOException("本机内存不足，无法保存完整跨集合查重记录。", unavailable);
        }
    }
}
