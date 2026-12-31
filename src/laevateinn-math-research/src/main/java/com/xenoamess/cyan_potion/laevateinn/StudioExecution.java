package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Inference preferences belong to the player profile, independently of network proxy settings. */
final class StudioExecution {
    enum Feature {
        CHAT, DRAW, ADVICE, DISCUSSION, RESEARCH, TEST;

        private Feature key() {
            return this == ADVICE || this == DISCUSSION ? RESEARCH : this;
        }

        String label() {
            return switch (this) {
                case CHAT -> "与莱雯婷聊天";
                case DRAW -> "抽卡";
                case ADVICE, DISCUSSION, RESEARCH -> "新论文";
                case TEST -> "方案测试";
            };
        }
    }

    enum Mode {
        DIRECT("直连"), CODEX("Codex");

        private final String label;
        Mode(String label) { this.label = label; }
        String label() { return label; }
    }

    private static final String CATEGORY = "execution";
    // An old playtest profile may contain modes.tsv with DIRECT selections. Never
    // migrate those choices into the public Codex-only client, or rewrite that file.
    private static final String FILE = "debug-modes.tsv";
    static final String LEGACY_CHANNEL_NOTICE = "本篇使用旧版研究通道。当前版本只支持 Codex，已保留原稿与绑定。";
    private static final List<Feature> KEYS = List.of(Feature.CHAT, Feature.DRAW, Feature.RESEARCH, Feature.TEST);
    private final Path profile;
    private final boolean damaged;
    private byte[] original;
    private volatile Map<Feature, Mode> modes = Map.of();

    StudioExecution(Path profile) {
        this.profile = profile;
        boolean invalid = false;
        try {
            original = read();
            if (original != null) modes = decode(original);
        } catch (IOException | IllegalArgumentException | SecurityException unavailable) {
            invalid = true;
        }
        damaged = invalid;
    }

    Mode mode(Feature feature) { return modes.getOrDefault(feature.key(), Mode.CODEX); }

    boolean codex(Feature feature) { return mode(feature) == Mode.CODEX; }

    boolean damaged() { return damaged; }

    boolean debugEnabled() { return !modes.isEmpty(); }

    boolean legacy(Mode mode) { return mode == Mode.DIRECT && !debugEnabled(); }

    Mode requireAvailable(Mode mode) throws StudioConsent.Unavailable {
        if (legacy(mode)) throw new StudioConsent.Unavailable(LEGACY_CHANNEL_NOTICE);
        if (mode == Mode.DIRECT && !current())
            throw new StudioConsent.Unavailable("调试配置已变更，请重新打开游戏。");
        return mode;
    }

    synchronized boolean current() {
        if (damaged) return false;
        try {
            return Arrays.equals(original, read());
        } catch (IOException | SecurityException unavailable) {
            return false;
        }
    }

    synchronized void save(Feature feature, Mode mode) throws IOException {
        if (feature == null) throw new IOException("请选择要设置的功能。");
        save(List.of(feature.key()), mode);
    }

    synchronized void saveAll(Mode mode) throws IOException {
        save(KEYS, mode);
    }

    private void save(List<Feature> keys, Mode mode) throws IOException {
        if (damaged) throw new IOException("无法核对推理路径设置，已保留原文件。");
        if (mode == null) throw new IOException("请选择推理路径。");
        var next = new EnumMap<Feature, Mode>(Feature.class);
        next.putAll(modes);
        for (var key : keys) next.put(key, mode);
        // A switch back to the same choices must still invalidate older approvals and editors.
        var text = new StringBuilder("v1\t").append(UUID.randomUUID()).append('\n');
        for (var key : KEYS) {
            text.append(key.name()).append('\t').append(next.getOrDefault(key, Mode.CODEX).name()).append('\n');
        }
        byte[] bytes = text.toString().getBytes(StandardCharsets.US_ASCII);
        ProfileFiles.update(profile, CATEGORY, FILE, existing -> {
            if (!Arrays.equals(original, existing.orElse(null))) {
                throw new IOException("推理路径设置已在其他窗口更改，请重新打开游戏后核对。");
            }
            return bytes;
        });
        original = bytes;
        modes = Map.copyOf(next);
    }

    private byte[] read() throws IOException {
        return ProfileFiles.read(profile, CATEGORY, FILE, 512).orElse(null);
    }

    private static Map<Feature, Mode> decode(byte[] bytes) throws IOException {
        var lines = new String(bytes, StandardCharsets.US_ASCII).split("\n", -1);
        if (lines.length != KEYS.size() + 2 || !lines[KEYS.size() + 1].isEmpty()
                || !lines[0].startsWith("v1\t") || !lines[0].equals("v1\t" + UUID.fromString(lines[0].substring(3)))) {
            throw new IOException("推理路径设置不完整。");
        }
        var loaded = new EnumMap<Feature, Mode>(Feature.class);
        for (int i = 0; i < KEYS.size(); i++) {
            var key = KEYS.get(i);
            String prefix = key.name() + "\t";
            if (!lines[i + 1].startsWith(prefix)) throw new IOException("推理路径设置条目不符。");
            loaded.put(key, Mode.valueOf(lines[i + 1].substring(prefix.length())));
        }
        return Map.copyOf(loaded);
    }
}
