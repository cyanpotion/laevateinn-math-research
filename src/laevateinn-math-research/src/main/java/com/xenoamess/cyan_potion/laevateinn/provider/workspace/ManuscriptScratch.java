package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Unfinished body text for one authorized coordinator workspace. Loading never publishes an
 * edition, changes the working paper or grants permission to share text with another request.
 */
public final class ManuscriptScratch {
    private static final String CATEGORY = "manuscript-scratch";
    private static final String FORMAT = "manuscript-scratch-v1";
    private static final String DAMAGED = "无法核对本步正文草稿，请检查本机档案。";
    private static final Pattern UNSAFE = Pattern.compile("(?!\\t|\\n|\\r\\n)[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");
    private final Path profile;
    private final String key;
    // Null before the first read, empty when this workspace started without a saved body.
    private String observed;

    public ManuscriptScratch(Path profile, String paperId, String revision, String accountId, String harness,
                             int step) throws IOException {
        if (profile == null || !profile.equals(profile.normalize())
                || step != 1 && step != 3 && step != 5 && step != 6)
            throw new IOException("请核对档案目录和正文编辑步骤。");
        for (String field : new String[]{paperId, revision, accountId, harness}) {
            if (field == null || field.isBlank() || field.codePoints().anyMatch(Character::isISOControl)
                    || !UTF_8.newEncoder().canEncode(field)) throw new IOException("正文草稿缺少有效的身份或版本标识。");
        }
        if (revision.startsWith("opening-") && (step != 1 || !revision.equals("opening-" + paperId)))
            throw new IOException("开题草稿与本篇或当前步骤不符。");
        this.profile = profile.toAbsolutePath();
        key = digest(String.join("\0", FORMAT, this.profile.toString(), paperId, revision, accountId, harness,
                Integer.toString(step)));
    }

    public synchronized Optional<String> load() throws IOException {
        var bytes = ProfileFiles.readFormalization(profile, CATEGORY, key + ".bin");
        if (bytes.isEmpty()) {
            observed = "";
            return Optional.empty();
        }
        var saved = decode(bytes.get());
        observed = saved.header;
        return Optional.of(saved.body);
    }

    /** The coordinator may explicitly restore the original body, even after several draft edits. */
    public synchronized void save(String body) throws IOException {
        check(body);
        String next = header(body);
        ProfileFiles.updateFormalization(profile, CATEGORY, key + ".bin", current -> {
            String prior = current.isPresent() ? decode(current.get()).header : "";
            if (observed != null && !observed.equals(prior) && !next.equals(prior))
                throw new IOException("本步正文草稿已被其他窗口修改，请重新载入后核对。");
            return (next + body).getBytes(UTF_8);
        });
        observed = next;
    }

    private record Saved(String header, String body) {
        @Override public String toString() { return "Unpublished manuscript draft"; }
    }

    private Saved decode(byte[] bytes) throws IOException {
        String text = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        int start = text.indexOf('\n') + 1;
        if (start == 0) throw new IOException(DAMAGED);
        String body = text.substring(start);
        String header = header(body);
        if (start != header.length() || !text.startsWith(header)) throw new IOException(DAMAGED);
        check(body);
        return new Saved(header, body);
    }

    // Syntax and completeness are checked only when proposing a finished edition.
    private static void check(String body) throws IOException {
        if (body == null || body.isBlank() || UNSAFE.matcher(body).find())
            throw new IOException("请检查正文草稿是否为空或含不可见字符。");
        OutboundMaterial.check(body, true);
    }

    private String header(String body) {
        return FORMAT + "\t" + key + "\t" + digest(key + "\n" + body) + "\n";
    }

    private static String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
