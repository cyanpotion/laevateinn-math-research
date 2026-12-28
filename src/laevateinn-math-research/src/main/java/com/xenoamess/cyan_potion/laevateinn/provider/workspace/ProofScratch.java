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
    private static final String DAMAGED = "无法核对本版 Lean 源码或结论清单草稿，请检查本机档案。";
    private static final Pattern UNSAFE = Pattern.compile("(?!\\n|\\r\\n)[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");
    private static final Pattern UNSAFE_CLAIMS = Pattern.compile("(?![\\t\\r\\n])[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");
    private final Path profile;
    private final String key;

    /** An empty string represents a file the workspace has yet to produce. */
    public record Draft(String challenge, String solution, String claims) {
        public Draft(String challenge, String solution) { this(challenge, solution, ""); }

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
        var bytes = ProfileFiles.readFormalization(profile, CATEGORY, key + ".bin");
        return bytes.isEmpty() ? Optional.empty() : Optional.of(decode(bytes.get()));
    }

    public void save(Draft draft) throws IOException {
        save(draft, null);
    }

    /** Compare and write within the same profile lock. A null previous draft expects an empty slot. */
    public void saveIfUnchanged(Draft previous, Draft draft) throws IOException {
        save(draft, Optional.ofNullable(previous));
    }

    private void save(Draft draft, Optional<Draft> expected) throws IOException {
        check(draft);
        // Preserve the v1 binding and exact two-file encoding when no inventory was written.
        // NUL is forbidden inside every field, so a second separator unambiguously adds the file.
        String body = draft.claims.isEmpty() ? draft.challenge + '\0' + draft.solution
                : draft.challenge + '\0' + draft.solution + '\0' + draft.claims;
        byte[] bytes = (header(body) + body).getBytes(UTF_8);
        ProfileFiles.updateFormalization(profile, CATEGORY, key + ".bin", current -> {
            // Preserve a damaged or misplaced draft for local recovery.
            var existing = current.isPresent() ? Optional.of(decode(current.get())) : Optional.<Draft>empty();
            if (expected != null && !expected.equals(existing))
                throw new IOException("另一窗口已保存本版证明草稿，未覆盖。");
            return bytes;
        });
    }

    // The fixed, opaque header also lets migration recognize renamed records and old Git blobs.
    private String header(String body) {
        return FORMAT + "\t" + key + "\t" + digest(key + "\n" + body) + "\n";
    }

    private Draft decode(byte[] bytes) throws IOException {
        String text = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        int start = text.indexOf('\n') + 1;
        int split = text.indexOf('\0', start);
        if (start == 0 || split < 0 || !text.substring(0, start).equals(header(text.substring(start))))
            throw new IOException(DAMAGED);
        int claims = text.indexOf('\0', split + 1);
        var draft = claims < 0 ? new Draft(text.substring(start, split), text.substring(split + 1))
                : new Draft(text.substring(start, split), text.substring(split + 1, claims), text.substring(claims + 1));
        check(draft);
        return draft;
    }

    private static void check(Draft draft) throws IOException {
        if (draft == null || draft.challenge == null || draft.solution == null || draft.claims == null
                || draft.challenge.isBlank() && draft.solution.isBlank() && draft.claims.isBlank())
            throw new IOException(DAMAGED);
        checkModule(draft.challenge);
        checkModule(draft.solution);
        checkClaims(draft.claims);
    }

    // Inventory edits may be incomplete. Preserve JSON whitespace and defer parsing to submission.
    static void checkClaims(String text) throws IOException {
        if (text == null || UNSAFE_CLAIMS.matcher(text).find())
            throw new IOException("结论清单草稿含无法安全恢复的字符。");
        if (!text.isEmpty()) OutboundMaterial.check(text, true);
    }

    // Report only a position. Never include an untrusted line from a proposed proof in a tool result.
    static int unsafeLine(String source) {
        var match = UNSAFE.matcher(source);
        if (!match.find()) return 0;
        int line = 1;
        for (int i = 0; i < match.start(); i++) if (source.charAt(i) == '\n') line++;
        return line;
    }

    private static void checkModule(String source) throws IOException {
        if (unsafeLine(source) != 0)
            throw new IOException("Lean 源码草稿含无法安全恢复的字符。");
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
