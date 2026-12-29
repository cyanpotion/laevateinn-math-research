package com.xenoamess.cyan_potion.laevateinn.submission;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Change;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Timeline;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.require;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** Only registrations and manual events are authoritative. Derived statuses are never deserialized. */
final class SubmissionFile {
    private static final Object WRITER = new Object();
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE - 8).build())
            .build())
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
    private record Snapshot(List<Log> logs, List<Timeline> timelines, Set<UUID> impossibleDeadlines) {}

    SubmissionFile(Path profile) {
        folder = profile.toAbsolutePath().normalize().resolve("submissions");
        file = folder.resolve("ledger.json");
    }

    List<Timeline> read() throws IOException {
        return load().timelines();
    }

    Timeline record(UUID id, Registration opening, Change change) throws IOException {
        require(id != null);
        synchronized (WRITER) {
            Files.createDirectories(folder);
            checkFolder();
            try (var channel = FileChannel.open(folder.resolve("ledger.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
                 var lock = channel.lock()) {
                if (!lock.isValid()) throw new IOException("未能锁定投稿档案");
                Snapshot previous = load();
                List<Log> logs = new ArrayList<>(previous.logs());
                int index = 0;
                while (index < logs.size() && !logs.get(index).registration().id().equals(id)) index++;
                if (index == logs.size()) {
                    // Legacy placeholders can still be read and closed, but cannot reserve new slots.
                    require(opening != null && !SubmissionLedger.journalKey(opening.journal()).isEmpty());
                    logs.add(new Log(opening, List.of(change)));
                } else {
                    Log old = logs.get(index);
                    if (opening != null) {
                        require(opening.equals(old.registration()) && old.changes().getFirst().equals(change));
                        return previous.timelines().get(index);
                    }
                    if (old.changes().contains(change)) return previous.timelines().get(index);
                    var changes = new ArrayList<>(old.changes());
                    changes.add(change);
                    logs.set(index, new Log(old.registration(), changes));
                }
                validateNewChange(change);
                var archive = new Archive(1, logs);
                Snapshot updated = validate(archive);
                // Old conflicts can be repaired one at a time. Edits must never create a new one.
                require(previous.impossibleDeadlines().containsAll(updated.impossibleDeadlines()));
                save(archive);
                return updated.timelines().get(index);
            }
        }
    }

    // Check only new entries so old ones remain available for correction.
    private static void validateNewChange(Change change) {
        if (change.corrects() != null) requireVisible(change.reason());
        var evidence = change.event().evidence();
        if (evidence != null) requireVisible(evidence.reference());
        var article = change.event().article();
        if (article == null) return;
        require(!article.conflictingReference());
        var rank = article.ranking();
        if (rank != null) {
            requireVisible(rank.system());
            requireVisible(rank.subject());
            requireVisible(rank.source().reference());
        }
    }

    private static void requireVisible(String text) {
        require(text.codePoints().anyMatch(cp -> !Character.isWhitespace(cp)
                && !Character.isSpaceChar(cp) && Character.getType(cp) != Character.FORMAT));
    }

    private void checkFolder() throws IOException {
        if (!Files.isDirectory(folder, NOFOLLOW_LINKS) || !folder.toRealPath().equals(folder)) {
            throw new IOException("请核对本机投稿档案目录");
        }
    }

    private Snapshot load() throws IOException {
        if (Files.notExists(folder, NOFOLLOW_LINKS)) return new Snapshot(List.of(), List.of(), Set.of());
        checkFolder();
        if (Files.notExists(file, NOFOLLOW_LINKS)) return new Snapshot(List.of(), List.of(), Set.of());
        try {
            byte[] bytes = RecoveryFiles.read(file, Formalization.readBudget());
            return validate(JSON.readValue(bytes, Archive.class));
        } catch (IOException | RuntimeException invalid) {
            // A parsing diagnostic may include reviewer or author details.
            throw new IOException("无法读取投稿档案，已保留原件");
        }
    }

    private static Snapshot validate(Archive archive) {
        require(archive.schema() == 1);
        var attempts = new HashSet<UUID>();
        var events = new HashSet<UUID>();
        var blocked = new HashSet<String>();
        var lastKnown = new HashMap<String, ZonedDateTime>();
        var impossible = new HashSet<UUID>();
        var timelines = new ArrayList<Timeline>();
        for (Log log : archive.logs()) {
            Registration registration = log.registration();
            require(attempts.add(registration.id()) && !blocked.contains(registration.paperId()));
            for (Change change : log.changes()) require(events.add(change.event().id()));
            Timeline t = SubmissionLedger.replay(registration, log.changes());
            // Transferring an undated submission does not erase the earlier journal's decision time.
            // An old revision deadline, however, is not itself an event and sets no such lower bound.
            var prior = lastKnown.get(registration.paperId());
            for (var event : t.events()) {
                if (prior != null && event.deadline() != null && event.deadline().isBefore(prior))
                    impossible.add(event.id());
                if (event.at() == null) continue;
                var earlier = lastKnown.put(registration.paperId(), event.at());
                require(earlier == null || !event.at().isBefore(earlier));
            }
            if (t.occupiesSlot() || t.status() == Type.ACCEPTED || t.status() == Type.PUBLISHED) {
                blocked.add(registration.paperId());
            }
            timelines.add(t.checkedDeadline(prior));
        }
        return new Snapshot(archive.logs(), List.copyOf(timelines), impossible);
    }

    private void save(Archive archive) throws IOException {
        Path temporary = Files.createTempFile(folder, "save-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temporary, NOFOLLOW_LINKS, WRITE)) {
                JSON.writeValue(output, archive);
            }
            if (Files.size(temporary) > Formalization.readBudget())
                throw new IOException("当前可用内存不足以回读投稿档案，未保存。");
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
