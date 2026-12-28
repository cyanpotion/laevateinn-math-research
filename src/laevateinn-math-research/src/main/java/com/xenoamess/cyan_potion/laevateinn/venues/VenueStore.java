package com.xenoamess.cyan_potion.laevateinn.venues;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** Edition-specific policy forms. Even an empty editor is bound to one profile and revision. */
final class VenueStore {
    private static final int HASH_LINE = 65; // SHA-256 hex plus LF
    private final Path directory;
    private final Path file;
    private final String key;

    record Snapshot(String form, String token) {
        @Override public String toString() { return "Snapshot[选刊表单]"; }
    }

    VenueStore(Path profile, String paperId, String revision) throws IOException {
        if (paperId == null || !paperId.matches("[A-Za-z0-9_-]{1,96}")
                || revision == null || revision.isBlank() || revision.length() > 256
                || !UTF_8.newEncoder().canEncode(revision)) throw new IOException("选刊稿件或版本无效");
        directory = profile.toAbsolutePath().normalize().resolve("venues");
        key = digest(paperId + "\0" + revision);
        file = directory.resolve(key + ".txt");
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static String digest(String text) {
        return HexFormat.of().formatHex(sha256().digest(text.getBytes(UTF_8)));
    }

    private MessageDigest payloadHash() {
        var hash = sha256();
        hash.update(key.getBytes(UTF_8));
        return hash;
    }

    private void checkDirectory() throws IOException {
        Path existing = directory;
        while (existing != null && Files.notExists(existing, NOFOLLOW_LINKS)) existing = existing.getParent();
        if (existing == null || !Files.isDirectory(existing, NOFOLLOW_LINKS) || !existing.toRealPath().equals(existing)) {
            throw new IOException("选刊档案目录不可用或已重定向");
        }
    }

    Snapshot read() throws IOException {
        checkDirectory();
        String binding = file + "\0";
        if (Files.notExists(file, NOFOLLOW_LINKS)) return new Snapshot("", digest(binding));
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw new IOException("选刊档案不是普通文件");
        try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] header = input.readNBytes(HASH_LINE);
            if (header.length != HASH_LINE || header[HASH_LINE - 1] != '\n') throw damaged();
            String expected = new String(header, 0, HASH_LINE - 1, UTF_8);
            if (!expected.matches("[0-9a-f]{64}")) throw damaged();
            var hash = payloadHash();
            var payload = new DigestInputStream(input, hash);
            byte[] generation = payload.readNBytes(37); // UUID plus LF
            if (generation.length != 37 || generation[36] != '\n'
                    || !new String(generation, 0, 36, UTF_8).matches("[0-9a-f-]{36}")) throw damaged();
            try (var reader = new InputStreamReader(payload, UTF_8.newDecoder())) {
                var form = new StringWriter();
                reader.transferTo(form);
                if (!expected.equals(HexFormat.of().formatHex(hash.digest()))) throw damaged();
                return new Snapshot(form.toString(), digest(binding + expected));
            }
        }
    }

    private static IOException damaged() {
        return new IOException("选刊档案损坏或与稿件版本不符，请核对原文件");
    }

    @FunctionalInterface
    interface Before {
        void check() throws IOException;
    }

    @FunctionalInterface
    interface After<T> {
        T run() throws IOException;
    }

    void save(String expectedToken, String form) throws IOException {
        save(expectedToken, form, () -> null);
    }

    <T> T save(String expectedToken, String form, After<T> after) throws IOException {
        return save(expectedToken, form, () -> {}, after);
    }

    static boolean validText(String form) {
        return form != null && form.codePoints().noneMatch(c -> c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE);
    }

    // Stream the original on-disk format, reserving the first line for the resulting digest.
    private void write(Path temp, String form) throws IOException {
        var hash = payloadHash();
        try (var output = FileChannel.open(temp, WRITE, NOFOLLOW_LINKS);
             var writer = new BufferedWriter(new OutputStreamWriter(
                     new DigestOutputStream(Channels.newOutputStream(output), hash), UTF_8.newEncoder()))) {
            output.position(HASH_LINE);
            writer.write(UUID.randomUUID().toString());
            writer.write('\n');
            writer.write(form);
            writer.flush();
            var header = ByteBuffer.wrap((HexFormat.of().formatHex(hash.digest()) + "\n").getBytes(UTF_8));
            output.position(0);
            while (header.hasRemaining()) output.write(header);
        }
    }

    // Check live inputs, replace the form and register the decision in one writer order.
    <T> T save(String expectedToken, String form, Before before, After<T> after) throws IOException {
        if (!validText(form)) throw new IOException("选刊表单文字编码无效");
        synchronized (VenueStore.class) {
            checkDirectory();
            Files.createDirectories(directory);
            checkDirectory();
            try (var channel = FileChannel.open(directory.resolve("write.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
                 var _ = channel.lock()) {
                if (!read().token().equals(expectedToken)) throw new IOException("选刊记录已变更，请重开表单");
                before.check();
                Path temp = Files.createTempFile(directory, "save-", ".tmp");
                try {
                    write(temp, form);
                    Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(temp);
                }
                return after.run();
            }
        }
    }
}
