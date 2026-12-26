package com.xenoamess.cyan_potion.laevateinn.journal;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.Slot;
import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.Target;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** Serialize capacity checks and reservations between planners and processes in the same profile. */
final class JournalLedger {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    private final Path directory;
    private final Path file;

    JournalLedger(Path profile) throws IOException {
        directory = Files.createDirectories(profile).toRealPath().resolve("journal");
        Files.createDirectories(directory);
        if (!directory.toRealPath().equals(directory)) throw new IOException("投稿计划目录被重定向");
        file = directory.resolve("plans.json");
    }

    record State(Map<String, Slot> slots, Map<String, Target> choices, Map<String, UUID> preceding) {
        State {
            slots.forEach((id, value) -> {
                if (!id.equals(value.paperId())) throw new IllegalArgumentException("稿件记录不一致");
            });
            if (preceding.containsValue(null) || choices.containsValue(null)) throw new IllegalArgumentException("首投选择损坏");
        }
    }

    interface Action<T> {
        T apply(State state) throws IOException;
    }

    <T> T update(boolean write, Action<T> action) throws IOException {
        synchronized (JournalLedger.class) {
            if (!directory.toRealPath().equals(directory)) throw new IOException("投稿计划目录被重定向");
            try (var channel = FileChannel.open(directory.resolve("lock"), CREATE, WRITE, NOFOLLOW_LINKS);
                 var lock = channel.lock()) {
                if (!lock.isValid()) throw new IOException("投稿计划锁不可用");
                State state = read();
                T result = action.apply(state);
                if (write) save(state);
                return result;
            }
        }
    }

    private State read() throws IOException {
        if (Files.notExists(file, NOFOLLOW_LINKS)) return new State(new HashMap<>(), new HashMap<>(), new HashMap<>());
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw new IOException("请检查投稿计划文件");
        try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            var state = JSON.readValue(input, State.class);
            if (state == null) throw new IOException("投稿计划为空");
            return state;
        }
    }

    private void save(State state) throws IOException {
        Path temporary = Files.createTempFile(directory, "plans-", ".tmp");
        try {
            Files.write(temporary, JSON.writeValueAsBytes(state));
            Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
