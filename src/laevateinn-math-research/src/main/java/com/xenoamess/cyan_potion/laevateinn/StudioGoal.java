package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.US_ASCII;

/** Profile-local optimization targets. A target is a preference, never an estimate. */
final class StudioGoal {
    private static final int DEFAULT = 70;
    private static final String CATEGORY = "goals";
    private static final int LIMIT = 128;
    // Chinese IMEs and copied percentages may leave non-breaking spaces around the value.
    // Keep the digits contiguous and allow line breaks only outside the complete field.
    private static final Pattern PERCENT = Pattern.compile(
            "[\\p{Zs}\\t\\r\\n]*+([0-9０-９]{1,3})[\\p{Zs}\\t]*+[%％]?[\\p{Zs}\\t\\r\\n]*+");

    private StudioGoal() { }

    static int target(Path profile, String paperId) throws IOException {
        Path root = profile.toAbsolutePath().normalize();
        return decode(root, paperId, ProfileFiles.read(root, CATEGORY, filename(paperId), LIMIT));
    }

    private static int decode(Path profile, String paperId, Optional<byte[]> current) throws IOException {
        byte[] bytes;
        if (current.isPresent()) {
            bytes = current.get();
        } else if (paperId.length() > 62) {
            // Older long IDs had 2*N+4 character filenames. Leave them untouched on migration.
            try {
                bytes = RecoveryFiles.read(profile.resolve(CATEGORY).resolve(legacyName(paperId)), LIMIT);
            } catch (NoSuchFileException absent) {
                return DEFAULT;
            }
        } else {
            return DEFAULT;
        }
        String data = new String(bytes, US_ASCII);
        String prefix = paperId + "\t";
        if (data.startsWith(prefix) && data.endsWith("%\n")) {
            String digits = data.substring(prefix.length(), data.length() - 2);
            if (digits.matches("0|[1-9][0-9]?|100")) return Integer.parseInt(digits);
        }
        throw new IOException("本篇优化目标记录损坏或论文编号不符，请核对本地档案");
    }

    static int save(Path profile, String paperId, String form) throws IOException {
        return save(profile, paperId, form, target(profile, paperId));
    }

    /** Compare the target displayed when the editor opened while holding the profile write lock. */
    static int save(Path profile, String paperId, String form, int expected) throws IOException {
        var match = PERCENT.matcher(form == null ? "" : form);
        int value = match.matches() ? Integer.parseInt(match.group(1)) : -1;
        if (value < 0 || value > 100) {
            throw new IOException("请输入 0 到 100 之间的整数百分比，例如 75%");
        }
        Path root = profile.toAbsolutePath().normalize();
        ProfileFiles.update(root, CATEGORY, filename(paperId), current -> {
            if (decode(root, paperId, current) != expected) {
                throw new IOException("本篇优化目标已更新，请重新核对。");
            }
            return (paperId + "\t" + value + "%\n").getBytes(US_ASCII);
        });
        return value;
    }

    private static String filename(String paperId) throws IOException {
        if (paperId == null || !paperId.matches("[A-Za-z0-9_-]{1,96}")) throw new IOException("无效论文 ID");
        if (paperId.length() <= 62) return legacyName(paperId);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(paperId.getBytes(US_ASCII));
            return "goal-" + HexFormat.of().formatHex(digest) + ".txt";
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static String legacyName(String paperId) {
        return HexFormat.of().formatHex(paperId.getBytes(US_ASCII)) + ".txt";
    }
}
