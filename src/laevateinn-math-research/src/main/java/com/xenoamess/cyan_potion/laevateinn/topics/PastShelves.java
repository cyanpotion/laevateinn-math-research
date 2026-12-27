package com.xenoamess.cyan_potion.laevateinn.topics;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** Local-only exact matches for collections left by the player. Never save paths or send these digests. */
final class PastShelves {
    private static final String CATEGORY = "topic-history", FILE = "known-v1.sha256";
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final Pattern ENTRY = Pattern.compile("[0-9a-f]{64}");
    private final Set<String> entries;

    private PastShelves(Set<String> entries) {
        this.entries = entries;
    }

    static PastShelves read(Path profile) throws IOException {
        return new PastShelves(decode(ProfileFiles.read(profile, CATEGORY, FILE, MAX_BYTES)));
    }

    private static TreeSet<String> decode(Optional<byte[]> saved) throws IOException {
        var keys = new TreeSet<String>();
        if (saved.isEmpty()) return keys;
        byte[] bytes = saved.get();
        if (bytes.length == 0 || bytes.length % 65 != 0) throw damaged();
        for (int i = 0; i < bytes.length; i += 65) {
            String entry = new String(bytes, i, 64, StandardCharsets.US_ASCII);
            if (bytes[i + 64] != '\n' || !ENTRY.matcher(entry).matches() || !keys.add(entry)) throw damaged();
        }
        return keys;
    }

    private static IOException damaged() {
        return new IOException("跨集合查重记录无法核对。请检查本机档案并从备份恢复。");
    }

    private static String fingerprint(String key) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(key.getBytes(StandardCharsets.UTF_8)));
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
        var additions = new TreeSet<String>();
        for (String key : keys) if (!key.isEmpty()) additions.add(fingerprint(key));
        if (additions.isEmpty()) return;
        ProfileFiles.update(profile, CATEGORY, FILE, saved -> {
            var previous = decode(saved);
            previous.addAll(additions);
            if (previous.size() > MAX_BYTES / 65) throw new IOException("跨集合查重记录已满。");
            return (String.join("\n", previous) + "\n").getBytes(StandardCharsets.US_ASCII);
        });
    }
}
