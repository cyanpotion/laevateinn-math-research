package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Per-player room controls. They have no effect on research permissions or account settings. */
record StudioRoomOptions(boolean touch, boolean lighting, boolean greetingsEnabled, LocalTime quietFrom,
                         LocalTime quietUntil, int volume, boolean muted) {
    private static final String CATEGORY = "studio";
    private static final String FILE = "room.txt";
    private static final int DEFAULT_VOLUME = 28;
    private static final Set<String> SWITCHES = Set.of("触碰", "动态光照", "按时问候");
    private static final Set<String> OPTIONAL = Set.of("安静时段", "音乐音量", "静音");

    StudioRoomOptions {
        if (volume < 0 || volume > 100) throw new IllegalArgumentException("音乐音量应在 0 到 100 之间。");
    }

    StudioRoomOptions() {
        this(true, true, true);
    }

    StudioRoomOptions(boolean touch, boolean lighting, boolean greetings) {
        this(touch, lighting, greetings, null, null);
    }

    StudioRoomOptions(boolean touch, boolean lighting, boolean greetings, LocalTime from, LocalTime until) {
        this(touch, lighting, greetings, from, until, DEFAULT_VOLUME, false);
    }

    public boolean greetings() {
        return greetingsAt(LocalTime.now());
    }

    boolean greetingsAt(LocalTime now) {
        return greetingsEnabled && outsideQuietHours(now);
    }

    boolean audibleAt(LocalTime now) {
        return !muted && volume > 0 && outsideQuietHours(now);
    }

    private boolean outsideQuietHours(LocalTime now) {
        if (quietFrom == null) return true;
        boolean beforeStart = now.isBefore(quietFrom);
        boolean afterEnd = !now.isBefore(quietUntil);
        return quietFrom.isBefore(quietUntil) ? beforeStart || afterEnd : beforeStart && afterEnd;
    }

    static StudioRoomOptions load(Path profile) throws IOException {
        var stored = ProfileFiles.read(profile, CATEGORY, FILE, 256);
        return stored.isEmpty() ? new StudioRoomOptions() : decode(stored.get());
    }

    String template() {
        return """
                # 开关填「开」或「关」。只更改本机研究室的表现。
                # 触碰控制点按博士时的互动回应。
                # 动态光照让室内光线随本机时段变化。
                # 按时问候让博士按当前时段向你打招呼。
                # 安静时段填「关」或本机起止时间，例如 22:00-05:00。
                # 这段时间暂停问候和音乐，研究照常进行。关闭问候不影响音乐。
                # 音乐音量填 0 到 100 的整数，默认 28。填 0 无声。
                # 静音填「开」可暂时关闭声音并保留音量。
                """ + settings();
    }

    static StudioRoomOptions save(Path profile, String form) throws IOException {
        var input = fields(form);
        var saved = new StudioRoomOptions[1];
        ProfileFiles.update(profile, CATEGORY, FILE, current -> {
            // Merge old forms with the latest audio settings while holding the profile lock.
            var previous = current.isPresent() ? decode(current.get()) : new StudioRoomOptions();
            saved[0] = previous.apply(input);
            return saved[0].settings().getBytes(UTF_8);
        });
        return saved[0];
    }

    private String switches() {
        return "触碰=" + (touch ? "开" : "关") + "\n动态光照=" + (lighting ? "开" : "关")
                + "\n按时问候=" + (greetingsEnabled ? "开" : "关") + "\n";
    }

    private String schedule() {
        return "安静时段=" + (quietFrom == null ? "关" : quietFrom + "-" + quietUntil) + "\n";
    }

    private String settings() {
        return switches() + schedule() + "音乐音量=" + volume + "\n静音=" + (muted ? "开" : "关") + "\n";
    }

    private static StudioRoomOptions decode(byte[] bytes) throws IOException {
        if (bytes.length > 256) throw new IOException("请核对研究室偏好文件。");
        String text = new String(bytes, UTF_8).replaceFirst("^\uFEFF", "").replace("\r\n", "\n");
        var options = new StudioRoomOptions().apply(fields(text));
        // Accept complete records only, including both legacy layouts. Do not repair a partial audio record.
        String complete = text.endsWith("\n") ? text : text + "\n";
        if (!complete.equals(options.settings()) && !complete.equals(options.switches() + options.schedule())
                && !complete.equals(options.switches())) {
            throw new IOException("研究室偏好文件内容异常，已保留原件。");
        }
        return options;
    }

    private static Map<String, String> fields(String form) throws IOException {
        if (form == null || form.length() > 4096) throw new IOException("请使用研究室偏好表单。");
        var fields = new HashMap<String, String>();
        for (String row : form.lines().map(String::strip).toList()) {
            if (row.isBlank() || row.startsWith("#")) continue;
            String[] parts = row.split("=", 2);
            String key = parts[0].strip();
            if (parts.length != 2 || !SWITCHES.contains(key) && !OPTIONAL.contains(key) || fields.containsKey(key)) {
                throw new IOException("请保留表单中的设置名称，每项只填一次。");
            }
            fields.put(key, parts[1].strip());
        }
        if (!fields.keySet().containsAll(SWITCHES)) throw new IOException("请填齐触碰、动态光照和按时问候。");
        return fields;
    }

    private static boolean enabled(Map<String, String> fields, String key) throws IOException {
        return switch (fields.get(key)) {
            case "开", "开启" -> true;
            case "关", "关闭" -> false;
            default -> throw new IOException("请在「" + key + "」等号后填开或关。");
        };
    }

    private StudioRoomOptions apply(Map<String, String> fields) throws IOException {
        if (quietFrom != null && !fields.containsKey("安静时段")) {
            throw new IOException("请保留安静时段一行，若要取消请填「关」。");
        }
        LocalTime from = null, until = null;
        String period = fields.getOrDefault("安静时段", "关");
        if (!period.equals("关") && !period.equals("关闭")) {
            if (!period.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]-(?:[01][0-9]|2[0-3]):[0-5][0-9]")) {
                throw new IOException("安静时段应填「关」或起止时间，例如 22:00-05:00。");
            }
            from = LocalTime.parse(period.substring(0, 5));
            until = LocalTime.parse(period.substring(6));
            if (from.equals(until)) throw new IOException("起止时间不能相同。全天无声可开启静音。");
        }
        int level = volume;
        if (fields.containsKey("音乐音量")) {
            String value = fields.get("音乐音量");
            if (!value.matches("[0-9]{1,3}") || Integer.parseInt(value) > 100) {
                throw new IOException("音乐音量应填 0 到 100 的整数。");
            }
            level = Integer.parseInt(value);
        }
        return new StudioRoomOptions(enabled(fields, "触碰"), enabled(fields, "动态光照"), enabled(fields, "按时问候"),
                from, until, level, fields.containsKey("静音") ? enabled(fields, "静音") : muted);
    }
}
