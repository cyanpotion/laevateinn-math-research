package com.xenoamess.cyan_potion.laevateinn.submission;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Change;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Timeline;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.require;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** Only registrations and manual events are authoritative. Derived statuses are never deserialized. */
final class SubmissionFile {
    private static final int LIMIT = 16 * 1024 * 1024;
    private static final Object WRITER = new Object();
    private static final JsonMapper JSON = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(DeserializationFeature.ADJUST_DATES_TO_CONTEXT_TIME_ZONE)
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(SerializationFeature.WRITE_DATES_WITH_ZONE_ID)
            .build();
    private final Path folder;
    private final Path file;

    private record Log(Registration registration, List<Change> changes) {}
    private record Archive(int schema, List<Log> logs) {}

    SubmissionFile(Path profile) {
        folder = profile.toAbsolutePath().normalize().resolve("submissions");
        file = folder.resolve("ledger.json");
    }

    List<Timeline> read() throws IOException {
        return load().logs().stream().map(log -> SubmissionLedger.replay(log.registration(), log.changes())).toList();
    }

    Timeline record(UUID id, Registration opening, Change change) throws IOException {
        require(id != null);
        synchronized (WRITER) {
            Files.createDirectories(folder);
            checkFolder();
            try (var channel = FileChannel.open(folder.resolve("ledger.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
                 var lock = channel.lock()) {
                if (!lock.isValid()) throw new IOException("未能锁定投稿档案");
                List<Log> logs = new ArrayList<>(load().logs());
                int index = 0;
                while (index < logs.size() && !logs.get(index).registration().id().equals(id)) index++;
                Log log;
                if (index == logs.size()) {
                    require(opening != null);
                    log = new Log(opening, List.of(change));
                    logs.add(log);
                } else {
                    Log old = logs.get(index);
                    if (opening != null) {
                        require(opening.equals(old.registration()) && old.changes().getFirst().equals(change));
                        return SubmissionLedger.replay(opening, old.changes());
                    }
                    if (old.changes().contains(change)) return SubmissionLedger.replay(old.registration(), old.changes());
                    var article = change.event().article();
                    require(article == null || !article.conflictingReference());
                    var changes = new ArrayList<>(old.changes());
                    changes.add(change);
                    log = new Log(old.registration(), changes);
                    logs.set(index, log);
                }
                var archive = new Archive(1, logs);
                validate(archive);
                save(archive);
                return SubmissionLedger.replay(log.registration(), log.changes());
            }
        }
    }

    private void checkFolder() throws IOException {
        if (!Files.isDirectory(folder, NOFOLLOW_LINKS) || !folder.toRealPath().equals(folder)) {
            throw new IOException("请核对本机投稿档案目录");
        }
    }

    private Archive load() throws IOException {
        if (Files.notExists(folder, NOFOLLOW_LINKS)) return new Archive(1, List.of());
        checkFolder();
        if (Files.notExists(file, NOFOLLOW_LINKS)) return new Archive(1, List.of());
        try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            require(Files.isRegularFile(file, NOFOLLOW_LINKS) && file.toRealPath().equals(file));
            byte[] bytes = input.readNBytes(LIMIT + 1);
            require(bytes.length <= LIMIT);
            var archive = JSON.readValue(bytes, Archive.class);
            validate(archive);
            return archive;
        } catch (IOException | RuntimeException invalid) {
            // A parsing diagnostic may include reviewer or author details.
            throw new IOException("无法读取投稿档案，已保留原件");
        }
    }

    private static void validate(Archive archive) {
        require(archive.schema() == 1);
        var attempts = new HashSet<UUID>();
        var events = new HashSet<UUID>();
        var blocked = new HashSet<String>();
        var lastKnown = new java.util.HashMap<String, java.time.ZonedDateTime>();
        for (Log log : archive.logs()) {
            Registration registration = log.registration();
            require(attempts.add(registration.id()) && !blocked.contains(registration.paperId()));
            for (Change change : log.changes()) require(events.add(change.event().id()));
            Timeline t = SubmissionLedger.replay(registration, log.changes());
            for (var event : t.events()) {
                if (event.at() == null) continue;
                var earlier = lastKnown.put(registration.paperId(), event.at());
                require(earlier == null || !event.at().isBefore(earlier));
            }
            if (t.occupiesSlot() || t.status() == Type.ACCEPTED || t.status() == Type.PUBLISHED) {
                blocked.add(registration.paperId());
            }
        }
    }

    private void save(Archive archive) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(archive);
        if (bytes.length > LIMIT) throw new IOException("投稿档案超出大小限制");
        Path temporary = Files.createTempFile(folder, "save-", ".tmp");
        try {
            Files.write(temporary, bytes, NOFOLLOW_LINKS, WRITE);
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
