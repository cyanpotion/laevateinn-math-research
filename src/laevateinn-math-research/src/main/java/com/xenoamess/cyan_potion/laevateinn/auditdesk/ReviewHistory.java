package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.SYNC;
import static java.nio.file.StandardOpenOption.WRITE;

/** Profile-local review snapshots. A checksum detects damage, not independent review or authenticity. */
final class ReviewHistory {
    // On some systems, closing a second channel can release the first channel's process-wide lock.
    private static final Set<Path> WRITING = ConcurrentHashMap.newKeySet();
    private static final int LIMIT = 16 * 1024 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    record Entry(int edition, ReviewScorer.Result result, String comments) {}
    record Snapshot(List<Entry> entries, String digest) {}
    private record Archive(int schema, List<Entry> entries) {}

    private final String paperId;
    private final Path folder, file, lockFile;

    ReviewHistory(Path profile, String paperId) {
        if (paperId == null || !paperId.matches("[A-Za-z0-9_-]{1,96}")) {
            throw new IllegalArgumentException("无效论文编号");
        }
        this.paperId = paperId;
        folder = profile.toAbsolutePath().normalize().resolve("reviews");
        // Hex keeps differently cased IDs separate on Windows and avoids reserved device names.
        var stem = HexFormat.of().formatHex(paperId.getBytes(US_ASCII));
        file = folder.resolve(stem + ".history");
        lockFile = folder.resolve(stem + ".lock");
    }

    List<Entry> read() throws IOException {
        return snapshot().entries();
    }

    // Pair the checksum with the entries from the same read. Re-serializing may reorder score sets.
    Snapshot snapshot() throws IOException {
        checkFolder();
        if (Files.notExists(file, NOFOLLOW_LINKS)) return new Snapshot(List.of(), "");
        checkFile(file);
        try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] expected = input.readNBytes(32);
            byte[] bytes = input.readNBytes(LIMIT + 1);
            if (bytes.length > LIMIT || !MessageDigest.isEqual(expected, checksum(bytes))) throw new IOException();
            Archive archive = JSON.readValue(bytes, Archive.class);
            if (archive.schema != 1 || archive.entries.isEmpty()) throw new IOException();
            validate(archive.entries);
            return new Snapshot(List.copyOf(archive.entries), HexFormat.of().formatHex(expected));
        } catch (IOException | RuntimeException invalid) {
            // Parser diagnostics can include private review text.
            throw new IOException("审稿记录损坏或不属于本篇，已保留原件。");
        }
    }

    void append(int expectedSize, Entry entry) throws IOException {
        append(expectedSize, null, entry);
    }

    void append(Snapshot expected, Entry entry) throws IOException {
        append(expected.entries.size(), expected.digest, entry);
    }

    private void append(int expectedSize, String expectedDigest, Entry entry) throws IOException {
        checkFolder();
        Files.createDirectories(folder);
        checkFolder();
        checkFile(lockFile);
        if (!WRITING.add(lockFile)) throw busy();
        try (var channel = FileChannel.open(lockFile, CREATE, WRITE, NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            if (lock == null) throw busy();
            var current = snapshot();
            if (current.entries.size() != expectedSize
                    || expectedDigest != null && !expectedDigest.equals(current.digest)) {
                throw new IOException("审稿记录已改变，请重新打开表单。");
            }
            var entries = new ArrayList<>(current.entries);
            entries.add(entry);
            validate(entries);
            byte[] data = JSON.writeValueAsBytes(new Archive(1, entries));
            if (data.length > LIMIT) throw new IOException("本篇审稿记录超过 16 MiB，未保存。");
            Path temp = Files.createTempFile(folder, "review-", ".tmp");
            try {
                try (var output = Files.newOutputStream(temp, WRITE, SYNC, NOFOLLOW_LINKS)) {
                    output.write(checksum(data));
                    output.write(data);
                }
                Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (OverlappingFileLockException overlap) {
            throw busy();
        } finally {
            WRITING.remove(lockFile);
        }
    }

    private static IOException busy() {
        return new IOException("本篇正在保存另一份审稿，请刷新后再试。");
    }

    private void validate(List<Entry> entries) throws IOException {
        var reviews = new HashSet<String>();
        int previousEdition = 0;
        for (Entry entry : entries) {
            if (entry == null || entry.edition < 1 || entry.edition < previousEdition
                    || entry.comments == null || entry.result == null
                    || entry.result.input() == null || !paperId.equals(entry.result.input().paperId())
                    || !reviews.add(entry.result.input().reviewId())) {
                throw new IOException("请检查稿件版本、审稿编号或重复记录。");
            }
            previousEdition = entry.edition;
        }
    }

    private void checkFolder() throws IOException {
        Path existing = folder;
        while (existing.getParent() != null && Files.notExists(existing, NOFOLLOW_LINKS)) {
            existing = existing.getParent();
        }
        if (!Files.isDirectory(existing, NOFOLLOW_LINKS) || !existing.toRealPath().equals(existing)) {
            throw new IOException("请核对审稿档案目录。");
        }
    }

    private static void checkFile(Path path) throws IOException {
        if (!Files.notExists(path, NOFOLLOW_LINKS)
                && (!Files.isRegularFile(path, NOFOLLOW_LINKS) || !path.toRealPath().equals(path))) {
            throw new IOException("请核对审稿档案文件。");
        }
    }

    private static byte[] checksum(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
