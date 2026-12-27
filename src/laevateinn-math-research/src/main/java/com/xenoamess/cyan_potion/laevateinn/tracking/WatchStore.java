package com.xenoamess.cyan_potion.laevateinn.tracking;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/** Local subscriptions and their monitoring history share one atomic profile record. */
final class WatchStore {
    private static final String CATEGORY = "tracking";
    private static final String FILE = "watch.json";
    private static final int LIMIT = 16 * 1024 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .withCoercionConfig(LogicalType.Textual, config -> config
                    .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Float, CoercionAction.Fail))
            .build();

    record State(long revision, WatchSettings settings, List<WatchStatus> items) {
        State {
            if (revision < 0) throw new IllegalArgumentException("订阅版本无效。");
            Objects.requireNonNull(settings);
            items = List.copyOf(items);
            record Key(WatchTarget target, String source) {}
            var seen = new HashSet<Key>();
            for (var item : items) {
                if (!seen.add(new Key(item.target(), item.source()))) {
                    throw new IllegalArgumentException("同一目标的跟踪来源重复。");
                }
            }
        }
    }

    private record Saved(int schema, long revision, WatchSettings settings, List<WatchStatus> items) {}

    @FunctionalInterface
    interface Change {
        State apply(State current) throws IOException;
    }

    private final Path profile;

    WatchStore(Path profile) {
        this.profile = profile.toAbsolutePath().normalize();
    }

    State read() throws IOException {
        return decode(ProfileFiles.read(profile, CATEGORY, FILE, LIMIT));
    }

    private static State decode(Optional<byte[]> bytes) throws IOException {
        if (bytes.isEmpty()) return new State(0, WatchSettings.disabled(), List.of());
        try {
            var tree = JSON.readTree(bytes.get());
            var saved = JSON.treeToValue(tree, Saved.class);
            var settings = saved.settings();
            var raw = tree.path("settings");
            // Do not let deserializing a Set silently collapse duplicate permissions.
            if (saved.schema() == 1 && raw.path("selected").size() == settings.selected().size()
                    && raw.path("paused").size() == settings.paused().size()
                    && raw.path("sources").size() == settings.sources().size()) {
                return new State(saved.revision(), settings, saved.items());
            }
        } catch (IOException | RuntimeException malformed) {
            // Parser diagnostics and record constructors may quote private search terms.
        }
        throw new IOException("无法读取本机文献跟踪记录，请核对原档案。");
    }

    // ProfileFiles.update aborts without replacing a record when its edit throws.
    private static final class Unchanged extends IOException {
        private static final long serialVersionUID = 1L;
    }

    /** Only a short local edit belongs here. Run queries and other I/O before calling update. */
    State update(Change change) throws IOException {
        var result = new AtomicReference<State>();
        try {
            ProfileFiles.update(profile, CATEGORY, FILE, bytes -> {
                var current = decode(bytes);
                State next;
                try {
                    next = change.apply(current);
                } catch (IllegalArgumentException | ArithmeticException invalid) {
                    throw new IOException("文献跟踪变更无效。");
                }
                result.set(next);
                if (next == current) throw new Unchanged();
                if (next == null || next.revision() < current.revision()
                        || next.revision() - current.revision() > 1
                        || next.revision() == current.revision() && !next.settings().equals(current.settings())) {
                    throw new IOException("订阅版本不符，请重新打开文献跟踪设置。");
                }
                try {
                    return JSON.writeValueAsBytes(new Saved(1, next.revision(), next.settings(), next.items()));
                } catch (IOException | RuntimeException invalid) {
                    throw new IOException("无法保存本机文献跟踪记录。");
                }
            });
        } catch (Unchanged unchanged) {
            if (unchanged.getSuppressed().length != 0) throw new IOException("文献跟踪档案锁无法关闭。");
        }
        return result.get();
    }
}
