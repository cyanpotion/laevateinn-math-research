package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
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
    // Each archived comments field contains an entire review, including all dispositions.
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE - 8).build())
            .build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .withCoercionConfig(LogicalType.Textual, config -> {
                for (var type : List.of(CoercionInputShape.Boolean, CoercionInputShape.Float, CoercionInputShape.Integer)) {
                    config.setCoercion(type, CoercionAction.Fail);
                }
            })
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    record Entry(int edition, ReviewScorer.Result result, String comments) {}
    record Reassessment(int previousRound, int currentRound, ReviewScorer.Result result, String form) {}

    record Snapshot(List<Entry> entries, String digest, List<Reassessment> reassessments) {
        Snapshot(List<Entry> entries, String digest) {
            this(entries, digest, List.of());
        }

        Snapshot {
            entries = List.copyOf(entries);
            reassessments = List.copyOf(reassessments);
        }
    }

    private record Header(int schema) {}
    private record LegacyArchive(int schema, List<Entry> entries) {}
    private record Archive(int schema, List<Entry> entries, List<Reassessment> reassessments) {}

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
            byte[] bytes = input.readNBytes(Formalization.readBudget());
            if (input.read() != -1 || !MessageDigest.isEqual(expected, checksum(bytes))) throw new IOException();
            // Select a strict schema before decoding from the original bytes to preserve exact decimals.
            Header header = JSON.readerFor(Header.class).without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readValue(bytes);
            Archive archive = switch (header.schema) {
                case 1 -> new Archive(1, JSON.readValue(bytes, LegacyArchive.class).entries, List.of());
                case 2 -> JSON.readValue(bytes, Archive.class);
                default -> throw new IOException();
            };
            if (archive.entries.isEmpty()) throw new IOException();
            validate(archive.entries, archive.reassessments);
            return new Snapshot(archive.entries, HexFormat.of().formatHex(expected), archive.reassessments);
        } catch (IOException | RuntimeException invalid) {
            // Parser diagnostics can include private review text.
            throw new IOException("审稿记录损坏或不属于本篇，已保留原件。");
        }
    }

    void append(int expectedSize, Entry entry) throws IOException {
        update(expectedSize, null, (entries, _) -> entries.add(entry));
    }

    void append(Snapshot expected, Entry entry) throws IOException {
        update(expected.entries.size(), expected, (entries, _) -> entries.add(entry));
    }

    void reassess(Snapshot expected, Reassessment value) throws IOException {
        update(expected.entries.size(), expected, (entries, reassessments) -> {
            if (value == null || value.currentRound != entries.size()) {
                throw new IOException("请按最新审稿轮次复评前版。");
            }
            if (value.form == null || value.form.length() > ReviewDesk.Sheet.REASSESSMENT_CHARS)
                throw new IOException("请核对前版重评表。");
            reassessments.add(value);
        });
    }

    @FunctionalInterface
    private interface Change {
        void apply(List<Entry> entries, List<Reassessment> reassessments) throws IOException;
    }

    private void update(int expectedSize, Snapshot expected, Change change) throws IOException {
        checkFolder();
        Files.createDirectories(folder);
        checkFolder();
        checkFile(lockFile);
        if (!WRITING.add(lockFile)) throw busy();
        try (var channel = FileChannel.open(lockFile, CREATE, WRITE, NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            if (lock == null) throw busy();
            var current = snapshot();
            if (current.entries.size() != expectedSize || expected != null && !current.equals(expected)) {
                throw new IOException("审稿记录已改变，请重新打开表单。");
            }
            var entries = new ArrayList<>(current.entries);
            var reassessments = new ArrayList<>(current.reassessments);
            change.apply(entries, reassessments);
            validate(entries, reassessments);
            byte[] data = JSON.writeValueAsBytes(new Archive(2, entries, reassessments));
            if (data.length > Formalization.readBudget()) throw new IOException("当前可用内存不足以回读本篇审稿记录，未保存。");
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

    private void validate(List<Entry> entries, List<Reassessment> reassessments) throws IOException {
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
        int lastRound = 0;
        for (var value : reassessments) {
            // Only one last round of the previous edition can pair with a given current round.
            if (value == null || value.previousRound < 1 || value.currentRound <= value.previousRound
                    || value.currentRound > entries.size() || value.currentRound <= lastRound
                    || value.form == null || value.form.isBlank() || value.result == null || value.result.input() == null) {
                throw new IOException("请检查前版复评轮次、原表或重复记录。");
            }
            var previous = entries.get(value.previousRound - 1);
            var current = entries.get(value.currentRound - 1);
            var result = value.result;
            var input = result.input();
            if (previous.edition != current.edition - 1 || entries.get(value.previousRound).edition != current.edition
                    || !paperId.equals(input.paperId()) || !reviews.add(input.reviewId())
                    || !previous.result.input().revision().equals(input.revision())
                    || !matches(result.rulesDigest(), current.result.rulesDigest())
                    || !matches(result.policyDigest(), current.result.policyDigest())
                    || !matches(result.toolDigest(), current.result.toolDigest())
                    || !matches(input.evidenceBasis(), current.result.input().evidenceBasis())) {
                throw new IOException("请检查前版冻结稿、复评编号及本轮评分口径。");
            }
            lastRound = value.currentRound;
        }
    }

    private static boolean matches(String value, String expected) {
        return value != null && !value.isBlank() && value.equals(expected);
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
