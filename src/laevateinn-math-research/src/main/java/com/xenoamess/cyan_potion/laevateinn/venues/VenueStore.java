package com.xenoamess.cyan_potion.laevateinn.venues;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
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
    private static final int LIMIT = 2 * 1024 * 1024;
    private static final int HEADER = 65 + 37; // SHA-256 line, generation UUID line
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

    private static String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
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
            byte[] bytes = input.readNBytes(LIMIT + HEADER + 1);
            if (bytes.length >= HEADER && bytes.length <= LIMIT + HEADER) {
                String text = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                String[] fields = text.split("\n", 3);
                if (fields.length == 3 && fields[1].length() == 36
                        && fields[0].equals(digest(key + fields[1] + "\n" + fields[2]))) {
                    return new Snapshot(fields[2], digest(binding + fields[0]));
                }
            }
        }
        throw new IOException("选刊档案损坏或与稿件版本不符，请核对原文件");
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

    static boolean fits(String form) {
        return form != null && form.length() <= LIMIT && UTF_8.newEncoder().canEncode(form)
                && form.getBytes(UTF_8).length <= LIMIT;
    }

    // Check live inputs, replace the form and register the decision in one writer order.
    <T> T save(String expectedToken, String form, Before before, After<T> after) throws IOException {
        if (!fits(form)) throw new IOException("选刊表单内容无效或过长");
        // A fresh generation prevents a stale editor from succeeding after a change and a revert.
        String payload = UUID.randomUUID() + "\n" + form;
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
                    Files.writeString(temp, digest(key + payload) + "\n" + payload, UTF_8, WRITE, NOFOLLOW_LINKS);
                    Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(temp);
                }
                return after.run();
            }
        }
    }
}
