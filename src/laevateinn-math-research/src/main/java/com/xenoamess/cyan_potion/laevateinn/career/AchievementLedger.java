package com.xenoamess.cyan_potion.laevateinn.career;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** The first observation belongs to the profile, even if the underlying evidence later goes offline. */
final class AchievementLedger {
    private static final String FILE = "achievements.json";
    private static final Pattern ID = Pattern.compile("[a-zA-Z0-9_-]++(?:\\.[a-zA-Z0-9_-]++)*+");
    private final Path profile;

    AchievementLedger(Path profile) {
        this.profile = profile.toAbsolutePath().normalize();
    }

    record Unlock(Instant unlockedAt, boolean backfilled) {}
    private record Entry(String id, String unlockedAt, boolean backfilled) {}
    private record Saved(int schema, List<Entry> achievements) {}

    Map<String, Unlock> read() throws IOException {
        return decode(ProfileFiles.read(profile, "career", FILE, 16 << 20));
    }

    private static Map<String, Unlock> decode(Optional<byte[]> bytes) throws IOException {
        if (bytes.isEmpty()) return Map.of();
        try {
            var saved = ShelfLedger.JSON.readValue(bytes.get(), Saved.class);
            if (saved.schema() != 1) throw new IOException();
            var result = new TreeMap<String, Unlock>();
            for (var entry : saved.achievements()) {
                // Keep IDs from newer versions even when this build cannot display their achievements.
                String time = entry.unlockedAt();
                if (!ID.matcher(entry.id()).matches() || !(time.endsWith("Z") || time.endsWith("+00:00"))) {
                    throw new IOException();
                }
                var unlock = new Unlock(Instant.parse(time), entry.backfilled());
                if (result.putIfAbsent(entry.id(), unlock) != null) throw new IOException();
            }
            return Collections.unmodifiableMap(result);
        } catch (IOException | RuntimeException damaged) {
            throw new IOException("请核对生涯档案中的成就记录，已保留原档案。");
        }
    }

    Map<String, Unlock> unlock(Set<String> ids, Instant observedAt) throws IOException {
        return unlock(ids, observedAt, false);
    }

    Map<String, Unlock> unlock(Set<String> ids, Instant observedAt, boolean backfilled) throws IOException {
        var observed = new Unlock(Objects.requireNonNull(observedAt), backfilled);
        var requested = Set.copyOf(ids);
        for (var id : requested) {
            if (!ID.matcher(id).matches()) throw new IllegalArgumentException("成就编号无效。");
        }
        var existing = read();
        if (existing.keySet().containsAll(requested)) return existing;

        var merged = new TreeMap<String, Unlock>();
        try {
            ProfileFiles.update(profile, "career", FILE, bytes -> {
                // Another window may have registered some or all of these while we waited for the lock.
                merged.putAll(decode(bytes));
                int size = merged.size();
                requested.forEach(id -> merged.putIfAbsent(id, observed));
                if (merged.size() == size) throw new Unchanged();
                var entries = merged.entrySet().stream().map(e -> new Entry(e.getKey(),
                        e.getValue().unlockedAt().toString(), e.getValue().backfilled())).toList();
                return ShelfLedger.JSON.writeValueAsBytes(new Saved(1, entries));
            });
        } catch (Unchanged unchanged) {
            if (unchanged.getSuppressed().length != 0) throw new IOException("成就档案锁无法关闭。");
        }
        return Collections.unmodifiableMap(merged);
    }

    // Returning even identical bytes to ProfileFiles.update would replace the file.
    private static final class Unchanged extends IOException {
        private static final long serialVersionUID = 1L;
    }
}
