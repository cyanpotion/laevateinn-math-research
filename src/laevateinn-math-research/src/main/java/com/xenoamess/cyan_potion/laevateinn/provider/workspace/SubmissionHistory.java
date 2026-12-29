package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.StreamWriteFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

/** Private local submission dialogue and actions, separate from manuscripts and submission packages. */
public final class SubmissionHistory {
    private static final String UNAVAILABLE = "无法安全读写本篇投稿历史，请核对工作目录或关闭占用本篇的窗口。";
    private static final Pattern KIND = Pattern.compile("[A-Z_]+");
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(StreamWriteFeature.AUTO_CLOSE_TARGET)
            .build())
            .addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    public record Entry(UUID id, Instant time, int edition, String kind, String text) {
        public Entry {
            if (id == null || time == null || edition < 1 || kind == null || !KIND.matcher(kind).matches()
                    || text == null || text.codePoints().anyMatch(c -> c >= 0xd800 && c <= 0xdfff))
                throw new IllegalArgumentException("请核对投稿记录的版次、类型与文本。");
        }

        @Override public String toString() { return "Entry[submission]"; }
    }

    public record Log(Path directory, List<Entry> entries) {
        public Log {
            Objects.requireNonNull(directory);
            entries = List.copyOf(entries);
        }

        public int size() { return entries.size(); }
        public UUID head() { return entries.isEmpty() ? null : entries.getLast().id(); }
        @Override public String toString() { return "Log[entries=" + size() + "]"; }
    }

    private record Archive(int version, String workspace, List<Entry> entries, String checksum) {}

    private final Path directory;
    private final Object directoryKey;
    private final String workspace;
    private final Path file;
    private final RecoveryFiles.Entry original;

    private SubmissionHistory(PaperDirectory paper) throws IOException {
        workspace = paper.root().getFileName().toString();
        directory = paper.state().resolve("submissions");
        try {
            Files.createDirectory(directory);
        } catch (FileAlreadyExistsException existing) {
            // Verify the entire path, including the existing directory, before opening any files.
        }
        var folder = RecoveryFiles.inspect(directory);
        if (!folder.attributes().isDirectory()) throw new IOException();
        directoryKey = folder.key();
        file = directory.resolve("history.json");
        original = Files.notExists(file, NOFOLLOW_LINKS) ? null : RecoveryFiles.inspect(file);
        if (original != null && !original.attributes().isRegularFile()) throw new IOException();
    }

    public static Log read(Path installation, Path collection, String paper) throws IOException {
        try (var lock = PaperDirectory.acquire(installation, collection, paper)) {
            return new SubmissionHistory(lock).load();
        } catch (IOException | RuntimeException unavailable) {
            throw new IOException(UNAVAILABLE);
        }
    }

    /** A null expected head is valid only when no previous entry exists. */
    public static Log append(Path installation, Path collection, String paper, UUID expectedHead,
                             int edition, String kind, String text) throws IOException {
        try (var lock = PaperDirectory.acquire(installation, collection, paper)) {
            var history = new SubmissionHistory(lock);
            var previous = history.load();
            if (Objects.equals(expectedHead, previous.head())) {
                var entries = new ArrayList<>(previous.entries());
                entries.add(new Entry(UUID.randomUUID(), Instant.now(), edition, kind, text));
                var next = new Log(history.directory, entries);
                history.save(next);
                return next;
            }
        } catch (IOException | RuntimeException unavailable) {
            throw new IOException(UNAVAILABLE);
        }
        throw new IOException("本篇投稿历史已变化，请重新打开后再操作。");
    }

    private void verifyOriginal() throws IOException {
        if (!directoryKey.equals(RecoveryFiles.fileKey(directory))) throw new IOException();
        if (original == null) {
            if (!Files.notExists(file, NOFOLLOW_LINKS)) throw new IOException();
        } else {
            var now = RecoveryFiles.inspect(file);
            if (!original.key().equals(now.key()) || original.attributes().size() != now.attributes().size()
                    || !original.attributes().lastModifiedTime().equals(now.attributes().lastModifiedTime()))
                throw new IOException();
        }
    }

    private Log load() throws IOException {
        if (original == null) {
            verifyOriginal();
            return new Log(directory, List.of());
        }
        Archive saved;
        try (var reader = new InputStreamReader(Files.newInputStream(file, NOFOLLOW_LINKS), UTF_8.newDecoder())) {
            saved = JSON.readValue(reader, Archive.class);
        }
        verifyOriginal();
        if (saved.version() != 1 || !workspace.equals(saved.workspace()) || saved.entries().isEmpty()
                || !checksum(saved.entries()).equals(saved.checksum())) throw new IOException();
        var ids = new HashSet<UUID>();
        for (var entry : saved.entries()) if (!ids.add(entry.id())) throw new IOException();
        return new Log(directory, saved.entries());
    }

    // Stream the ordered entries into the checksum without allocating another copy of the conversation.
    private String checksum(List<Entry> entries) throws IOException {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            hash.update(workspace.getBytes(UTF_8));
            JSON.writeValue(new DigestOutputStream(OutputStream.nullOutputStream(), hash), entries);
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private void save(Log next) throws IOException {
        var archive = new Archive(1, workspace, next.entries(), checksum(next.entries()));
        verifyOriginal();
        Path temp = directory.resolve(UUID.randomUUID() + ".tmp");
        Object key = null;
        try {
            long length;
            try (var channel = FileChannel.open(temp, CREATE_NEW, WRITE, NOFOLLOW_LINKS)) {
                key = RecoveryFiles.fileKey(temp);
                JSON.writeValue(Channels.newOutputStream(channel), archive);
                channel.force(true);
                length = channel.position();
            }
            verifyOriginal();
            var staged = RecoveryFiles.inspect(temp);
            if (Thread.currentThread().isInterrupted() || !key.equals(staged.key())
                    || length != staged.attributes().size()) throw new IOException();
            Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING);
            key = null;
        } finally {
            if (key != null && key.equals(RecoveryFiles.fileKey(temp))) Files.delete(temp);
        }
    }
}
