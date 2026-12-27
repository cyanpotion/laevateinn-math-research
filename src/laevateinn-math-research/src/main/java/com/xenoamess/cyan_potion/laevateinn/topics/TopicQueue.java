package com.xenoamess.cyan_potion.laevateinn.topics;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** An ordered local selection only. Restoring it grants no permission to start work. */
public final class TopicQueue {
    private static final String CATEGORY = "topic-queues";
    private static final int LIMIT = 1000;
    private static final int MAX_BYTES = 192 * 1024;
    private static final Pattern ID = Pattern.compile("[a-zA-Z0-9_-]{1,96}");
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern HEADER = Pattern.compile("v1\t[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final Pattern GOAL = Pattern.compile("0|[1-9][0-9]?|100");

    private final Path profile;
    private final String scope;
    private final String filename;

    /** The paper collection need not exist yet. Only the profile is used for storage. */
    public TopicQueue(Path profile, Path collection) {
        this.profile = profile.toAbsolutePath().normalize();
        scope = hash(pathKey(this.profile), pathKey(collection.toAbsolutePath().normalize()));
        filename = "queue-" + scope + ".txt";
    }

    private static String pathKey(Path path) {
        String value = path.toString();
        if (!path.getFileSystem().getSeparator().equals("\\")) return value;
        // Use the same one-character case folding as WindowsPath.equals.
        var key = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) key.append(Character.toUpperCase(value.charAt(i)));
        return key.toString();
    }

    /** Goals have the same inclusive percentage range as the single-paper editor. */
    public record Entry(String cardId, String fingerprint, int goal) {
        public Entry {
            if (cardId == null || !ID.matcher(cardId).matches() || fingerprint == null
                    || !HASH.matcher(fingerprint).matches() || goal < 0 || goal > 100) {
                throw new IllegalArgumentException("研究队列卡片、指纹或目标无效");
            }
        }

        /** Pin both the question and its assessment, including reappraisal within a new batch. */
        public static Entry of(Card card, int goal) {
            return new Entry(card.id(), hashCard(card), goal);
        }

        /** The caller checks trash and paper linkage separately against the live pool. */
        public boolean matches(Card card) {
            return card != null && cardId.equals(card.id()) && fingerprint.equals(hashCard(card));
        }

        private static String hashCard(Card card) {
            return hash(card.id(), card.title(), card.question(), card.field(), card.source(), card.grade(),
                    Boolean.toString(card.manual()), card.evidence(), card.reason(), card.condition(), card.batchId());
        }
    }

    /** Opaque version bound to this profile, collection and exact ordered selection. */
    public record Snapshot(String version, List<Entry> entries) {
        public Snapshot {
            Objects.requireNonNull(version);
            entries = List.copyOf(entries);
        }
    }

    /** Read without creating a profile, a collection or any papers. */
    public Snapshot read() throws IOException {
        return decode(ProfileFiles.read(profile, CATEGORY, filename, MAX_BYTES));
    }

    /** Atomically replace the selection shown to the player, refusing stale or conflicting edits. */
    public Snapshot replace(Snapshot before, List<Entry> entries) throws IOException {
        var unique = new LinkedHashMap<String, Entry>();
        for (Entry entry : entries) {
            Entry prior = unique.putIfAbsent(entry.cardId(), entry);
            if (prior != null && !prior.equals(entry)) throw new IOException("同一张卡存在不同版本或目标，请重新核对");
            if (unique.size() > LIMIT) throw new IOException("研究队列最多保存 1000 张卡");
        }
        // A fresh revision even for clearing avoids accepting an old empty window after changes.
        var body = new StringBuilder("v1\t").append(UUID.randomUUID()).append('\n');
        for (Entry entry : unique.values()) {
            body.append(entry.cardId()).append('\t').append(entry.fingerprint()).append('\t')
                    .append(entry.goal()).append('\n');
        }
        String version = hash(scope, body.toString());
        byte[] data = (version + "\n" + body).getBytes(US_ASCII);
        ProfileFiles.update(profile, CATEGORY, filename, current -> {
            if (!decode(current).equals(before)) throw new IOException("研究队列已更新，请刷新后重新核对");
            return data;
        });
        return new Snapshot(version, List.copyOf(unique.values()));
    }

    private Snapshot decode(Optional<byte[]> current) throws IOException {
        if (current.isEmpty()) return new Snapshot(hash(scope, "empty"), List.of());
        byte[] bytes = current.get();
        if (bytes.length > MAX_BYTES) throw damaged();
        String text = new String(bytes, US_ASCII);
        if (text.indexOf('\n') != 64 || !text.endsWith("\n")) throw damaged();
        String version = text.substring(0, 64);
        String body = text.substring(65);
        if (!version.equals(hash(scope, body))) throw damaged();
        String[] lines = body.split("\n", LIMIT + 3);
        if (lines.length < 2 || lines.length > LIMIT + 2 || !HEADER.matcher(lines[0]).matches()) throw damaged();
        var ids = new HashSet<String>();
        var entries = new ArrayList<Entry>();
        for (int i = 1; i < lines.length - 1; i++) {
            String[] fields = lines[i].split("\t", 4);
            if (fields.length != 3 || !GOAL.matcher(fields[2]).matches() || !ids.add(fields[0])) throw damaged();
            try {
                entries.add(new Entry(fields[0], fields[1], Integer.parseInt(fields[2])));
            } catch (IllegalArgumentException invalid) {
                throw damaged();
            }
        }
        return new Snapshot(version, entries);
    }

    private static IOException damaged() {
        return new IOException("研究队列损坏或与当前档案、论文集合不符，请核对本地记录");
    }

    private static String hash(String... fields) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            ByteBuffer size = ByteBuffer.allocate(Integer.BYTES);
            for (String field : fields) {
                byte[] bytes = field.getBytes(UTF_8);
                digest.update(size.putInt(0, bytes.length).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
