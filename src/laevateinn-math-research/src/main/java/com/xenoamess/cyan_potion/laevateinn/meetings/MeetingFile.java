package com.xenoamess.cyan_potion.laevateinn.meetings;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.roundtable.Roundtable.Revision;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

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
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build()).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
            .build();
    private record Minutes(Revision revision, List<MeetingDesk.Topic> topics) {}

    // Pausing or restarting leaves the discussion intact. A changed objective or a new
    // instruction must not make earlier opinions look like replies to the new question.
    record Context(int step, String digest) {
        static Context read(Notebook notebook, String paperId) throws IOException {
            var run = notebook.run(paperId);
            var digest = sha256();
            if (run.isPresent()) {
                for (var event : run.get().history()) {
                    if (event.action() == ResearchRun.Action.DERIVE || event.instruction() != null) {
                        digest.update(JSON.writeValueAsBytes(List.of(event.action(), event.step(),
                                event.instruction() == null ? "" : event.instruction())));
                    }
                }
            }
            return new Context(run.map(ResearchRun::step).orElse(5), HexFormat.of().formatHex(digest.digest()));
        }

        String bind(MeetingFile file) {
            var value = file.binding + "/" + step + "/" + digest;
            return HexFormat.of().formatHex(sha256().digest(value.getBytes(UTF_8)), 0, 12);
        }
    }

    static MeetingFile read(Notebook notebook, String paperId, int edition, Path profile) throws IOException {
        try {
            var store = notebook.store();
            String source = store.readVersion(paperId, edition);
            var digest = sha256();
            digest.update((paperId + "\0" + edition + "\0").getBytes(UTF_8));
            digest.update(sha256().digest(source.getBytes(UTF_8)));
            // Source-only notes are valid. Imported papers must still have their original PDF.
            var version = store.open(paperId).versions().get(edition - 1);
            if (version.pdf().isPresent() || source.startsWith("% Read-only PDF import.")) {
                digest.update(store.readPdf(paperId, edition));
            } else {
                // An incomplete restore can hide a registered PDF from the version list.
                store.verifyArchivedPdf(paperId, edition);
            }
            var revision = new Revision(paperId, HexFormat.of().formatHex(digest.digest()));
            Path root = profile.toRealPath().resolve("meetings");
            String key = HexFormat.of().formatHex(sha256().digest(paperId.getBytes(UTF_8)));
            Path path = root.resolve(key + "-" + edition + ".json");
            var binding = bindingDigest(path, revision);
            var topics = readTopics(path, revision, binding);
            return new MeetingFile(path, revision, HexFormat.of().formatHex(binding.digest(), 0, 12), topics);
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("圆桌记录或稿件无法核对，请检查选中版本、文件和本机档案。");
        }
    }

    private static List<MeetingDesk.Topic> readTopics(Path path, Revision revision, MessageDigest binding)
            throws IOException {
        if (!hasArchive(path)) return List.of();
        try (var in = new DigestInputStream(Files.newInputStream(path, NOFOLLOW_LINKS), binding)) {
            var rootNode = JSON.readTree(in);
            if (!rootNode.isObject()) throw new IOException();
            // Older minutes have no instruction stamp. Keep them readable as history.
            for (var item : rootNode.path("topics")) {
                if (item instanceof ObjectNode topic && !topic.has("context")) topic.put("context", "");
            }
            var minutes = JSON.treeToValue(rootNode, Minutes.class);
            if (!revision.equals(minutes.revision())) throw new IOException();
            var topics = List.copyOf(minutes.topics());
            for (int i = 0; i < topics.size(); i++) {
                var topic = topics.get(i);
                if (i < topics.size() - 1 && !topic.closed()) throw new IOException();
                topic.validate();
            }
            return topics;
        }
    }

    private static boolean hasArchive(Path path) throws IOException {
        Path root = path.getParent();
        if (Files.notExists(root, NOFOLLOW_LINKS)) return false;
        if (!Files.isDirectory(root, NOFOLLOW_LINKS) || !root.toRealPath().equals(root)) throw new IOException();
        if (Files.notExists(path, NOFOLLOW_LINKS)) return false;
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || !path.toRealPath().equals(path)) throw new IOException();
        return true;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    // Only the transient form belongs to this profile. A restored archive must remain readable elsewhere.
    private static MessageDigest bindingDigest(Path path, Revision revision) {
        var digest = sha256();
        digest.update(path.toString().getBytes(UTF_8));
        digest.update((byte) 0);
        digest.update(revision.revision().getBytes(UTF_8));
        return digest;
    }

    private void verifyBinding() throws IOException {
        var digest = bindingDigest(path, revision);
        if (hasArchive(path)) {
            try (var in = new DigestInputStream(Files.newInputStream(path, NOFOLLOW_LINKS), digest)) {
                if (in.transferTo(OutputStream.nullOutputStream()) == 0) throw new IOException();
            }
        }
        if (!binding.equals(HexFormat.of().formatHex(digest.digest(), 0, 12))) throw new IOException();
    }

    void write(List<MeetingDesk.Topic> next) throws IOException {
        Path root = path.getParent();
        try {
            Files.createDirectories(root);
            if (!root.toRealPath().equals(root)) throw new IOException();
            try (var channel = FileChannel.open(root.resolve("write.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
                 var lock = channel.tryLock()) {
                if (lock == null) throw new IOException();
                verifyBinding();
                Path temp = Files.createTempFile(root, "minutes-", ".tmp");
                try {
                    try (var out = Files.newOutputStream(temp, WRITE, NOFOLLOW_LINKS)) {
                        JSON.writeValue(out, new Minutes(revision, next));
                    }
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
