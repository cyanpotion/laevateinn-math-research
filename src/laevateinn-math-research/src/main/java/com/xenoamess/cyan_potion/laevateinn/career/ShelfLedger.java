package com.xenoamess.cyan_potion.laevateinn.career;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.type.LogicalType;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** A separate profile ledger keeps first completions even when papers go offline. */
final class ShelfLedger {
    private static final Object WRITER = new Object();
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            // A partial restore must not reinterpret a newer schema, edition, skip or identifier.
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .withCoercionConfig(LogicalType.Textual, config -> config
                    .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Float, CoercionAction.Fail))
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();
    private final Path directory;
    private final Path file;

    private record Entries(int schema, List<Career.Completion> completions) {
        private Entries {
            completions = List.copyOf(completions);
            if (schema != 1 || completions.stream().map(Career.Completion::paperId).distinct().count() != completions.size()) {
                throw new IllegalArgumentException("首次上架记录有误");
            }
        }
    }

    ShelfLedger(Path profile) {
        directory = profile.toAbsolutePath().normalize().resolve("career");
        file = directory.resolve("shelf.json");
    }

    List<Career.Completion> read() throws IOException {
        if (Files.notExists(file, NOFOLLOW_LINKS)) {
            return List.of();
        }
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.toRealPath().equals(file)) {
            throw new IOException("请核对生涯档案位置");
        }
        try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            var entries = JSON.readValue(input, Entries.class);
            if (entries == null) {
                throw new IOException("首次上架记录有误，已保留原档案");
            }
            return entries.completions();
        }
    }

    List<Career.Completion> merge(Collection<Career.Completion> observed) throws IOException {
        if (observed.isEmpty()) return read();
        synchronized (WRITER) {
            Files.createDirectories(directory);
            if (!directory.toRealPath().equals(directory)) {
                throw new IOException("请使用本地生涯档案目录");
            }
            try (var channel = FileChannel.open(directory.resolve("shelf.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
                 var lock = channel.lock()) {
                if (!lock.isValid()) throw new IOException("未能锁定首次上架档案");
                var all = new LinkedHashMap<String, Career.Completion>();
                var existing = read();
                existing.forEach(entry -> all.put(entry.paperId(), entry));
                observed.forEach(entry -> all.putIfAbsent(entry.paperId(), entry));
                if (all.size() == existing.size()) return existing;
                var entries = new Entries(1, List.copyOf(all.values()));
                var temporary = Files.createTempFile(directory, "shelf-", ".tmp");
                try {
                    JSON.writeValue(temporary.toFile(), entries);
                    Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(temporary);
                }
                return entries.completions();
            }
        }
    }
}
