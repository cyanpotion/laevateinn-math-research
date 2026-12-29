package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Local editor recovery for an uncommitted revision. Nothing here advances the workflow. */
public final class RevisionRecovery {
    private static final String CATEGORY = "revision-recovery";
    private static final int MAGIC = 0x52564301;
    private static final int HEADER = Integer.BYTES + 32;
    private static final String DAMAGED = "本机修订候选无法核对，请检查玩家档案。";
    private static final String STALE = "底稿已变化，请重新打开本篇最新稿。";

    private RevisionRecovery() {}

    /**
     * Keep the latest candidate for this exact paper, edition and underlying source.
     * Only a later candidate for the same base replaces it. The paper and its Git history stay untouched.
     */
    public static void save(Notebook book, String id, int edition, Path profile, Notebook.Draft draft) throws IOException {
        byte[] payload = checked(draft).getBytes(UTF_8);
        byte[] base = binding(book, id, edition, profile);
        if (base == null) throw new IOException(STALE);
        var record = ByteBuffer.allocate(HEADER + payload.length).putInt(MAGIC)
                .put(checksum(base, ByteBuffer.wrap(payload))).put(payload);
        ProfileFiles.updateRevisionCandidate(profile, name(base), ignored -> record.array());
        if (!MessageDigest.isEqual(base, binding(book, id, edition, profile))) throw new IOException(STALE);
    }

    /** Read a candidate only while the original edition is still current. Recheck all editor input locally. */
    public static Optional<Notebook.Draft> load(Notebook book, String id, int edition, Path profile) throws IOException {
        byte[] base = binding(book, id, edition, profile);
        if (base == null) return Optional.empty();
        var data = ProfileFiles.readRevisionCandidate(profile, name(base));
        if (data.isEmpty()) return Optional.empty();
        var record = ByteBuffer.wrap(data.get());
        if (record.remaining() <= HEADER || record.getInt() != MAGIC) throw new IOException(DAMAGED);
        byte[] expected = new byte[32];
        record.get(expected);
        if (!MessageDigest.isEqual(expected, checksum(base, record.asReadOnlyBuffer()))) throw new IOException(DAMAGED);
        var draft = decode(record);
        checked(draft);
        return MessageDigest.isEqual(base, binding(book, id, edition, profile)) ? Optional.of(draft) : Optional.empty();
    }

    private static Notebook.Draft decode(ByteBuffer payload) throws IOException {
        try {
            String text = UTF_8.newDecoder().decode(payload).toString();
            int split = text.indexOf('\n');
            if (split <= 0) throw new IOException(DAMAGED);
            return new Notebook.Draft(text.substring(0, split), text.substring(split + 1));
        } catch (OutOfMemoryError unavailable) {
            throw new IOException("本机内存不足以完整载入修订候选，请释放内存后重试。", unavailable);
        }
    }

    // ArticleSource requires a single-line title. The first LF therefore preserves the entire body,
    // including its own line endings, without storing a model reply, byline, file path or service metadata.
    private static String checked(Notebook.Draft draft) throws IOException {
        if (draft == null) throw new IOException(DAMAGED);
        ArticleSource.write(draft.title(), draft.body());
        String text = draft.title() + "\n" + draft.body();
        OutboundMaterial.check(text, true);
        return text;
    }

    private static byte[] binding(Notebook book, String id, int edition, Path profile) throws IOException {
        if (profile == null || profile.startsWith(book.collection()) || book.collection().startsWith(profile.resolve(CATEGORY))) {
            throw new IOException("请将修订候选保存在独立的玩家档案中。");
        }
        var store = book.store();
        if (edition < 1 || store.open(id).versions().size() != edition) return null;
        String source = store.readVersion(id, edition);
        if (!source.equals(store.readDraft(id)) || store.open(id).versions().size() != edition
                || book.kind(id) == Notebook.Kind.IMPORTED || DraftSource.read(source).isEmpty()) return null;
        return checksum((id + "\n" + edition + "\n").getBytes(UTF_8), ByteBuffer.wrap(source.getBytes(UTF_8)));
    }

    private static String name(byte[] base) {
        return HexFormat.of().formatHex(base) + ".bin";
    }

    private static byte[] checksum(byte[] prefix, ByteBuffer content) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(prefix);
            digest.update(content);
            return digest.digest();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
