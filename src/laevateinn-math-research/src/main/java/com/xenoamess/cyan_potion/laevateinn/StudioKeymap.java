package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Immutable navigation bindings. The editor never accepts arbitrary command names. */
final class StudioKeymap {
    private static final String CATEGORY = "studio", FILE = "keymap.txt";
    private static final List<String> KEYS = List.of(
            "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12",
            "ALT+1", "ALT+2", "ALT+3", "ALT+4", "ALT+5", "ALT+6", "ALT+7", "ALT+8", "ALT+9");
    private record Page(String id, String label) {}
    // Keep the v1 file layout readable by older clients. The editor presents just one More page.
    private static final List<Page> STORED_PAGES = List.of(
            new Page("room", "研究室"), new Page("pool", "思维池"),
            new Page("library", "论文书架"), new Page("settings", "研究设置"),
            new Page("more", "更多功能"), new Page("daily", "窗边日常"),
            new Page("career", "研究成就"), new Page("resources", "研究状态"),
            new Page("guide", "操作手册"));
    private static final List<Page> PAGES = STORED_PAGES.stream().filter(page -> !page.id.equals("daily")).toList();
    private static final Map<String, String> DEFAULTS = Map.of(
            "F1", "room", "ALT+1", "room", "F2", "pool", "ALT+2", "pool",
            "F3", "library", "ALT+3", "library", "F4", "settings", "ALT+4", "settings");

    private final Path owner;
    private final Map<String, String> actions;
    private final byte[] snapshot;

    private StudioKeymap(Path owner, Map<String, String> actions, byte[] snapshot) {
        this.owner = owner;
        this.actions = Map.copyOf(actions);
        this.snapshot = snapshot;
    }

    static StudioKeymap defaults() { return new StudioKeymap(null, DEFAULTS, null); }

    static List<String> choices() { return KEYS; }

    String action(String key) {
        return key == null || key.length() > 5 ? "" : actions.getOrDefault(key.toUpperCase(Locale.ROOT), "");
    }

    String keys(String action) {
        return labels(actions, action);
    }

    private static String labels(Map<String, String> bindings, String action) {
        if (action == null) return "无";
        String text = KEYS.stream().filter(key -> action.equals(bindings.get(key)))
                .map(key -> key.replace("ALT+", "Alt+")).collect(Collectors.joining("、"));
        return text.isEmpty() ? "无" : text;
    }

    String template() {
        return """
                # 每行在等号后填 F1 到 F12 或 Alt+1 到 Alt+9。多个键用顿号或逗号分隔。
                # 一个键只能绑定一个页面。换绑前请从原页面移除这个键。
                # 某页不设快捷键就填「无」。其他按键保持原用途。
                # 要重置所有页面，请全选后只填「恢复默认」或「清空全部」。
                """ + rows(actions, false);
    }

    private static String rows(Map<String, String> bindings, boolean stored) {
        var text = new StringBuilder();
        for (var page : stored ? STORED_PAGES : PAGES) {
            text.append(stored ? page.id : page.label).append('=').append(labels(bindings, page.id)).append('\n');
        }
        return text.toString();
    }

    static StudioKeymap load(Path profile) throws IOException {
        try {
            var bytes = ProfileFiles.read(profile, CATEGORY, FILE, 2048);
            if (bytes.isEmpty()) return new StudioKeymap(profile, DEFAULTS, null);
            // Accept Windows text formatting while retaining the exact bytes for stale editor checks.
            String text = new String(bytes.get(), UTF_8).replaceFirst("^\uFEFF", "").replace("\r\n", "\n");
            int split = text.indexOf('\n');
            if (split != 39 || !text.startsWith("v1 ")) throw new IOException();
            String version = text.substring(3, split);
            if (!UUID.fromString(version).toString().equals(version)) throw new IOException();
            String body = text.substring(split + 1);
            var bindings = parse(body, true);
            if (!rows(bindings, true).equals(body)) throw new IOException();
            bindings.replaceAll((key, page) -> page.equals("daily") ? "more" : page);
            return new StudioKeymap(profile, bindings, bytes.get());
        } catch (IOException | IllegalArgumentException | SecurityException failure) {
            throw new IOException("无法读取快捷键，请检查本机偏好档案。");
        }
    }

    StudioKeymap save(Path profile, String form) throws IOException {
        if (owner != null && !owner.equals(profile)) throw new IOException("已切换本机档案，请重新打开快捷键设置。");
        if (form == null || form.length() > 4096) throw new IOException("请使用快捷键表单。");
        var bindings = switch (form.strip()) {
            case "恢复默认" -> DEFAULTS;
            case "清空全部" -> Map.<String, String>of();
            default -> parse(form, false);
        };
        // A fresh revision also detects another window changing and then restoring the same bindings.
        byte[] next = ("v1 " + UUID.randomUUID() + "\n" + rows(bindings, true)).getBytes(UTF_8);
        try {
            ProfileFiles.update(profile, CATEGORY, FILE, current -> {
                if (!Arrays.equals(snapshot, current.orElse(null))) throw new IOException();
                return next;
            });
        } catch (IOException | SecurityException failed) {
            throw new IOException("快捷键已更新或无法写入，请重新打开设置核对。");
        }
        return new StudioKeymap(profile, bindings, next);
    }

    private static Map<String, String> parse(String form, boolean stored) throws IOException {
        var pages = stored ? STORED_PAGES : PAGES;
        var seen = new HashSet<Page>();
        var bindings = new HashMap<String, String>();
        for (var row : form.lines().map(String::strip).toList()) {
            if (row.isEmpty() || row.startsWith("#")) continue;
            int split = row.indexOf('=');
            if (split < 1) throw new IOException("请保留每行的页面名和等号。");
            String name = row.substring(0, split).strip();
            var page = pages.stream().filter(p -> name.equals(stored ? p.id : p.label)).findFirst()
                    .orElseThrow(() -> new IOException("请保留表单中的页面名称。"));
            if (!seen.add(page)) throw new IOException("「" + page.label + "」只能填写一行。");
            String value = row.substring(split + 1).strip();
            if (value.equals("无")) continue;
            for (String part : value.split("[、,，]", -1)) {
                String key = part.strip().toUpperCase(Locale.ROOT);
                if (!KEYS.contains(key)) throw new IOException("「" + page.label + "」只支持 F1 到 F12 或 Alt+1 到 Alt+9。");
                String previous = bindings.putIfAbsent(key, page.id);
                if (previous != null) {
                    String label = pages.stream().filter(p -> p.id.equals(previous)).findFirst().orElseThrow().label;
                    if (page.id.equals(previous)) throw new IOException("「" + label + "」重复填写了 " + key + "。");
                    throw new IOException(key + " 同时分配给「" + label + "」和「" + page.label + "」，请只保留一处。");
                }
            }
        }
        if (seen.size() != pages.size()) throw new IOException("请填齐每个页面，解除绑定请填「无」。");
        return bindings;
    }
}
