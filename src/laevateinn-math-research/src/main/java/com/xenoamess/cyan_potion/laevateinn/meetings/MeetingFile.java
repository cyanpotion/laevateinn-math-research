package com.xenoamess.cyan_potion.laevateinn.meetings;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.roundtable.Roundtable.Revision;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** One local file per paper edition. The edition and the form must both still match at save time. */
record MeetingFile(Path path, Revision revision, String binding, List<MeetingDesk.Topic> topics) {
    private static final int LIMIT = 2 * 1024 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
            .build();
    private record Minutes(Revision revision, List<MeetingDesk.Topic> topics) {}

    static MeetingFile read(Notebook notebook, String paperId, int edition, Path profile) throws IOException {
        try {
            String source = notebook.store().readVersion(paperId, edition);
            var digest = sha256();
            digest.update((paperId + "\0" + edition + "\0").getBytes(UTF_8));
            digest.update(sha256().digest(source.getBytes(UTF_8)));
            var pdf = notebook.store().pdf(paperId, edition);
            if (pdf.isPresent()) {
                try (var stream = new DigestInputStream(Files.newInputStream(pdf.get(), NOFOLLOW_LINKS), digest)) {
                    stream.transferTo(OutputStream.nullOutputStream());
                }
            } else if (source.startsWith("% Read-only PDF import.")) {
                throw new IOException();
            }
            var revision = new Revision(paperId, HexFormat.of().formatHex(digest.digest()));
            Path root = profile.toRealPath().resolve("meetings");
            String key = HexFormat.of().formatHex(sha256().digest(paperId.getBytes(UTF_8)));
            Path path = root.resolve(key + "-" + edition + ".json");
            byte[] data = readBytes(path);
            List<MeetingDesk.Topic> topics = List.of();
            if (data.length != 0) {
                var minutes = JSON.readValue(data, Minutes.class);
                if (!revision.equals(minutes.revision())) throw new IOException();
                topics = List.copyOf(minutes.topics());
                for (var topic : topics) topic.validate();
            }
            return new MeetingFile(path, revision, binding(revision, data), topics);
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("圆桌记录或稿件无法核对，请检查选中版本、文件和本机档案。");
        }
    }

    private static byte[] readBytes(Path path) throws IOException {
        Path root = path.getParent();
        if (Files.notExists(root, NOFOLLOW_LINKS)) return new byte[0];
        if (!Files.isDirectory(root, NOFOLLOW_LINKS) || !root.toRealPath().equals(root)) throw new IOException();
        if (Files.notExists(path, NOFOLLOW_LINKS)) return new byte[0];
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || !path.toRealPath().equals(path)) throw new IOException();
        try (var in = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            byte[] data = in.readNBytes(LIMIT + 1);
            if (data.length == 0 || data.length > LIMIT) throw new IOException();
            return data;
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static String binding(Revision revision, byte[] data) {
        var digest = sha256();
        digest.update(revision.revision().getBytes(UTF_8));
        return HexFormat.of().formatHex(digest.digest(data), 0, 12);
    }

    void write(List<MeetingDesk.Topic> next) throws IOException {
        Path root = path.getParent();
        try {
            Files.createDirectories(root);
            if (!root.toRealPath().equals(root)) throw new IOException();
            try (var channel = FileChannel.open(root.resolve("write.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
                 var lock = channel.tryLock()) {
                if (lock == null || !binding.equals(binding(revision, readBytes(path)))) throw new IOException();
                byte[] data = JSON.writeValueAsBytes(new Minutes(revision, next));
                if (data.length > LIMIT) throw new IOException();
                Path temp = Files.createTempFile(root, "minutes-", ".tmp");
                try {
                    Files.write(temp, data, WRITE);
                    Files.move(temp, path, ATOMIC_MOVE, REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(temp);
                }
            }
        } catch (IOException | RuntimeException failure) {
            throw new IOException("圆桌记录未能保存，请检查档案权限或重新打开表单。");
        }
    }
}
