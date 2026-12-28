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
 * Private step-four recovery for an already authorized workspace. The caller must check the
 * current delegation before restoring a draft. This store never installs modules or sends data.
 */
public final class ProofScratch {
    private static final String CATEGORY = "proof-scratch";
    private static final String FORMAT = "proof-scratch-v1";
    private static final String DAMAGED = "无法核对本版 Lean 源码草稿，请检查本机档案。";
    private static final int CHALLENGE = 100 * 1024;
    private static final int SOLUTION = 1024 * 1024;
    private static final int LIMIT = CHALLENGE + SOLUTION + 256;
    private static final Pattern UNSAFE = Pattern.compile("(?!\\n|\\r\\n)[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");
    private final Path profile;
    private final String key;

    /** An empty string represents a module the workspace has yet to produce. */
    public record Draft(String challenge, String solution) {
        @Override public String toString() { return "Unverified Lean draft"; }
    }

    public ProofScratch(Path profile, String paperId, String revision, String accountId, String harness)
            throws IOException {
        if (profile == null || !profile.equals(profile.normalize())) throw new IOException(DAMAGED);
        this.profile = profile.toAbsolutePath();
        for (String field : new String[]{paperId, revision, accountId, harness}) {
            if (field == null || field.isBlank() || field.indexOf('\0') >= 0 || !UTF_8.newEncoder().canEncode(field))
                throw new IOException("缺少有效的论文、版本、账号或研究通道。");
        }
        key = digest(String.join("\0", FORMAT, this.profile.toString(), paperId, revision, accountId, harness));
    }

    public Optional<Draft> load() throws IOException {
        var bytes = ProfileFiles.read(profile, CATEGORY, key + ".bin", LIMIT);
        return bytes.isEmpty() ? Optional.empty() : Optional.of(decode(bytes.get()));
    }

    public void save(Draft draft) throws IOException {
        check(draft);
        String body = draft.challenge + '\0' + draft.solution;
        byte[] bytes = (header(body) + body).getBytes(UTF_8);
        ProfileFiles.update(profile, CATEGORY, key + ".bin", current -> {
            // Preserve a damaged or misplaced draft for local recovery.
            if (current.isPresent()) decode(current.get());
            return bytes;
        });
    }

    // The fixed, opaque header also lets migration recognize renamed records and old Git blobs.
    private String header(String body) {
        return FORMAT + "\t" + key + "\t" + digest(key + "\n" + body) + "\n";
    }

    private Draft decode(byte[] bytes) throws IOException {
        if (bytes.length > LIMIT) throw new IOException(DAMAGED);
        String text = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        int start = text.indexOf('\n') + 1;
        int split = text.indexOf('\0', start);
        if (start == 0 || split < 0 || !text.substring(0, start).equals(header(text.substring(start))))
            throw new IOException(DAMAGED);
        var draft = new Draft(text.substring(start, split), text.substring(split + 1));
        check(draft);
        return draft;
    }

    private static void check(Draft draft) throws IOException {
        if (draft == null || draft.challenge == null || draft.solution == null
                || draft.challenge.isBlank() && draft.solution.isBlank()) throw new IOException(DAMAGED);
        check(draft.challenge, CHALLENGE);
        check(draft.solution, SOLUTION);
    }

    private static void check(String source, int limit) throws IOException {
        if (source.length() > limit || source.getBytes(UTF_8).length > limit || UNSAFE.matcher(source).find())
            throw new IOException("Lean 源码草稿过长或含无法安全恢复的字符。");
        OutboundMaterial.check(source, true);
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
