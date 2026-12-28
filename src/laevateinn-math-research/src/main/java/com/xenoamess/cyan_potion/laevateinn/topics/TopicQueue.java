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
    private static final int BODY = 64 + 1; // v1 SHA-256 hex digest and LF
    private static final int MAX_LINE = 96 + 1 + 64 + 1 + 3; // ID, fingerprint, percentage and two tabs
    private static final Pattern ID = Pattern.compile("[a-zA-Z0-9_-]{1,96}");
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern HEADER = Pattern.compile("v1\t[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final Pattern GOAL = Pattern.compile("0|[1-9][0-9]?|100");

    private final Path profile;
    private final String scope;

    /** The paper collection need not exist yet. Only the profile is used for storage. */
    public TopicQueue(Path profile, Path collection) {
        this.profile = profile.toAbsolutePath().normalize();
        scope = hash(pathKey(this.profile), pathKey(collection.toAbsolutePath().normalize()));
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
        return decode(ProfileFiles.readTopicQueue(profile, scope));
    }

    /** Atomically replace the selection shown to the player, refusing stale or conflicting edits. */
    public Snapshot replace(Snapshot before, List<Entry> entries) throws IOException {
        try {
            return save(before, entries);
        } catch (ArithmeticException | OutOfMemoryError unavailable) {
            throw new IOException("本机内存不足，无法保存完整研究队列。", unavailable);
        }
    }

    private Snapshot save(Snapshot before, List<Entry> entries) throws IOException {
        var unique = new LinkedHashMap<String, Entry>();
        for (Entry entry : entries) {
            Entry prior = unique.putIfAbsent(entry.cardId(), entry);
            if (prior != null && !prior.equals(entry)) throw new IOException("同一张卡存在不同版本或目标，请重新核对");
        }
        // A fresh revision even for clearing avoids accepting an old empty window after changes.
        var header = ("v1\t" + UUID.randomUUID() + "\n").getBytes(US_ASCII);
        long size = BODY + header.length;
        for (Entry entry : unique.values()) {
            size += entry.cardId().length() + entry.fingerprint().length() + Integer.toString(entry.goal()).length() + 3;
        }
        var data = ByteBuffer.allocate(Math.toIntExact(size));
        data.position(BODY).put(header);
        for (Entry entry : unique.values()) {
            data.put((entry.cardId() + "\t" + entry.fingerprint() + "\t" + entry.goal() + "\n").getBytes(US_ASCII));
        }
        String version = queueVersion(data.array());
        data.position(0).put(version.getBytes(US_ASCII)).put((byte) '\n');
        var result = new Snapshot(version, List.copyOf(unique.values()));
        ProfileFiles.updateTopicQueue(profile, scope, current -> {
            if (!decode(current).equals(before)) throw new IOException("研究队列已更新，请刷新后重新核对");
            return data.array();
        });
        return result;
    }

    private Snapshot decode(Optional<byte[]> current) throws IOException {
        if (current.isEmpty()) return new Snapshot(hash(scope, "empty"), List.of());
        try {
            return parse(current.get());
        } catch (OutOfMemoryError unavailable) {
            throw new IOException("本机内存不足，无法读取完整研究队列。", unavailable);
        }
    }

    private Snapshot parse(byte[] bytes) throws IOException {
        if (bytes.length <= BODY || bytes[BODY - 1] != '\n' || bytes[bytes.length - 1] != '\n') throw damaged();
        String version = new String(bytes, 0, BODY - 1, US_ASCII);
        if (!HASH.matcher(version).matches() || !version.equals(queueVersion(bytes))) throw damaged();
        var input = ByteBuffer.wrap(bytes).position(BODY);
        if (!HEADER.matcher(line(input)).matches()) throw damaged();
        var ids = new HashSet<String>();
        var entries = new ArrayList<Entry>();
        while (input.hasRemaining()) {
            String[] fields = line(input).split("\t", 4);
            if (fields.length != 3 || !GOAL.matcher(fields[2]).matches() || !ids.add(fields[0])) throw damaged();
            try {
                entries.add(new Entry(fields[0], fields[1], Integer.parseInt(fields[2])));
            } catch (IllegalArgumentException invalid) {
                throw damaged();
            }
        }
        return new Snapshot(version, entries);
    }

    // Bound each line before allocating its text. Never split an untrusted file into one large array.
    private static String line(ByteBuffer input) throws IOException {
        int start = input.position();
        while (input.hasRemaining() && input.position() - start <= MAX_LINE) {
            byte b = input.get();
            if (b < 0) throw damaged();
            if (b == '\n') return new String(input.array(), start, input.position() - start - 1, US_ASCII);
        }
        throw damaged();
    }

    private static IOException damaged() {
        return new IOException("研究队列损坏或与当前档案、论文集合不符，请核对本地记录");
    }

    // Preserve the v1 length-prefixed hash without allocating a second copy of the ASCII body.
    private String queueVersion(byte[] data) {
        var digest = digest(scope);
        int length = data.length - BODY;
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(length).array());
        digest.update(data, BODY, length);
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String hash(String... fields) {
        return HexFormat.of().formatHex(digest(fields).digest());
    }

    private static MessageDigest digest(String... fields) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            ByteBuffer size = ByteBuffer.allocate(Integer.BYTES);
            for (String field : fields) {
                byte[] bytes = field.getBytes(UTF_8);
                digest.update(size.putInt(0, bytes.length).array());
                digest.update(bytes);
            }
            return digest;
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
