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
import java.nio.ByteBuffer;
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

/** Separate private logs for journal submissions and preprints, outside the manuscript and export packages. */
public final class SubmissionHistory {
    private enum Channel {
        JOURNAL("submissions", "投稿"), PREPRINT("preprints", "预印本");

        final String folder;
        final String label;

        Channel(String folder, String label) {
            this.folder = folder;
            this.label = label;
        }

        String binding(String key) {
            return this == JOURNAL ? key : key + "/" + folder;
        }

        IOException unavailable() {
            return new IOException("无法安全读写本篇" + label + "历史，请核对工作目录或关闭占用本篇的窗口。");
        }
    }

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

    private SubmissionHistory(PaperDirectory paper, Channel channel) throws IOException {
        this(paper.state(), channel, paper.id() == null ? paper.root().getFileName().toString()
                : identity(paper.id()), true);
    }

    // A manifest ID survives moving the collection. Keep its namespace distinct from all legacy
    // paper-<key> names, including an opaque ID which itself looks like an old workspace hash.
    private static String identity(String id) {
        return "paper-id/" + Objects.requireNonNull(id);
    }

    private SubmissionHistory(Path state, Channel channel, String key, boolean create) throws IOException {
        workspace = channel.binding(key);
        directory = state.resolve(channel.folder);
        if (create) {
            try {
                Files.createDirectory(directory);
            } catch (FileAlreadyExistsException existing) {
                // Verify the entire path, including the existing directory, before opening any files.
            }
        }
        var folder = RecoveryFiles.inspect(directory);
        if (!folder.attributes().isDirectory()) throw new IOException();
        directoryKey = folder.key();
        file = directory.resolve("history.json");
        original = Files.notExists(file, NOFOLLOW_LINKS) ? null : RecoveryFiles.inspect(file);
        if (original != null && !original.attributes().isRegularFile()) throw new IOException();
    }

    /** Only on an unpublished migration copy. Authenticate both old channel keys before replacing either file. */
    static void rebind(Path state, String legacyName, String id) throws IOException {
        if (Files.notExists(state, NOFOLLOW_LINKS)) return;
        record Change(SubmissionHistory history, Log log) {}
        var changes = new ArrayList<Change>();
        try {
            if (!RecoveryFiles.inspect(state).attributes().isDirectory()) throw new IOException();
            for (var channel : Channel.values()) {
                if (Files.notExists(state.resolve(channel.folder), NOFOLLOW_LINKS)) continue;
                var history = new SubmissionHistory(state, channel, identity(id), false);
                if (history.original == null) continue;
                var saved = history.archive(channel.binding(legacyName));
                if (!history.workspace.equals(saved.workspace())) {
                    changes.add(new Change(history, new Log(history.directory, saved.entries())));
                }
            }
            for (var change : changes) change.history().save(change.log());
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("无法核对本篇原有的投稿或预印本记录，未迁入工作目录。");
        }
    }

    public static Log read(Path installation, Path collection, String paper) throws IOException {
        return read(Channel.JOURNAL, installation, collection, paper);
    }

    public static Log readPreprints(Path installation, Path collection, String paper) throws IOException {
        return read(Channel.PREPRINT, installation, collection, paper);
    }

    private static Log read(Channel channel, Path installation, Path collection, String paper) throws IOException {
        try (var lock = PaperDirectory.acquire(installation, collection, paper)) {
            return new SubmissionHistory(lock, channel).load();
        } catch (IOException | RuntimeException unavailable) {
            throw channel.unavailable();
        }
    }

    /** A null expected head is valid only when no previous entry exists. */
    public static Log append(Path installation, Path collection, String paper, UUID expectedHead,
                             int edition, String kind, String text) throws IOException {
        return append(Channel.JOURNAL, installation, collection, paper, expectedHead, edition, kind, text, null);
    }

    /** Publish the selection only after its private, immutable PDF has been saved and read back. */
    public static Log selectCopy(Path installation, Path collection, String paper, UUID expectedHead,
                                 int edition, String text, byte[] pdf) throws IOException {
        return append(Channel.JOURNAL, installation, collection, paper, expectedHead, edition,
                "COPY_SELECTED", text, Objects.requireNonNull(pdf));
    }

    public static Path selectedFile(Log history, Entry selection) {
        return history.directory.resolve(selection.id.toString()).resolve("submission.pdf");
    }

    /** The expected head belongs to this paper's preprint log, independent of its journal activity. */
    public static Log appendPreprint(Path installation, Path collection, String paper, UUID expectedHead,
                                     int edition, String kind, String text) throws IOException {
        return append(Channel.PREPRINT, installation, collection, paper, expectedHead, edition, kind, text, null);
    }

    private static Log append(Channel channel, Path installation, Path collection, String paper, UUID expectedHead,
                              int edition, String kind, String text, byte[] pdf) throws IOException {
        try (var lock = PaperDirectory.acquire(installation, collection, paper)) {
            var history = new SubmissionHistory(lock, channel);
            var previous = history.load();
            if (Objects.equals(expectedHead, previous.head())) {
                var entries = new ArrayList<>(previous.entries());
                var entry = new Entry(UUID.randomUUID(), Instant.now(), edition, kind, text);
                entries.add(entry);
                var next = new Log(history.directory, entries);
                if (pdf == null) history.save(next);
                else history.saveCopy(next, entry, pdf);
                return next;
            }
        } catch (IOException | RuntimeException unavailable) {
            throw channel.unavailable();
        }
        throw new IOException("本篇" + channel.label + "历史已变化，请重新打开后再操作。");
    }

    private void saveCopy(Log next, Entry entry, byte[] pdf) throws IOException {
        verifyOriginal();
        Path target = selectedFile(next, entry);
        Path folder = Files.createDirectory(target.getParent());
        Object parent = RecoveryFiles.fileKey(folder);
        Object key = null;
        try {
            try (var channel = FileChannel.open(target, CREATE_NEW, WRITE, NOFOLLOW_LINKS)) {
                key = RecoveryFiles.fileKey(target);
                var bytes = ByteBuffer.wrap(pdf);
                while (bytes.hasRemaining()) channel.write(bytes);
                channel.force(true);
            }
            if (!parent.equals(RecoveryFiles.fileKey(folder)) || !key.equals(RecoveryFiles.fileKey(target))
                    || !RecoveryFiles.matches(target, pdf)) throw new IOException();
            save(next);
        } catch (IOException | RuntimeException failure) {
            // Never delete a published attachment, or a replacement owned by another process.
            // A changed/ambiguous history after the atomic move must retain the file.
            verifyOriginal();
            if (parent.equals(RecoveryFiles.fileKey(folder))) {
                if (key != null && key.equals(RecoveryFiles.fileKey(target))) Files.delete(target);
                Files.delete(folder);
            }
            throw failure;
        }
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
        return new Log(directory, archive(null).entries());
    }

    private Archive archive(String legacyBinding) throws IOException {
        Archive saved;
        try (var reader = new InputStreamReader(Files.newInputStream(file, NOFOLLOW_LINKS), UTF_8.newDecoder())) {
            saved = JSON.readValue(reader, Archive.class);
        }
        verifyOriginal();
        if (saved.version() != 1 || saved.workspace() == null
                || !(workspace.equals(saved.workspace()) || saved.workspace().equals(legacyBinding))
                || saved.entries().isEmpty()
                || !checksum(saved.workspace(), saved.entries()).equals(saved.checksum())) throw new IOException();
        var ids = new HashSet<UUID>();
        for (var entry : saved.entries()) if (!ids.add(entry.id())) throw new IOException();
        return saved;
    }

    // Stream the ordered entries into the checksum without allocating another copy of the conversation.
    private static String checksum(String workspace, List<Entry> entries) throws IOException {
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
        var archive = new Archive(1, workspace, next.entries(), checksum(workspace, next.entries()));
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
