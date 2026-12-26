package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Per-player room controls. They have no effect on research permissions or account settings. */
record StudioRoomOptions(boolean touch, boolean lighting, boolean greetingsEnabled, LocalTime quietFrom, LocalTime quietUntil) {
    private static final String CATEGORY = "studio";
    private static final String FILE = "room.txt";
    private static final Set<String> KEYS = Set.of("触碰", "动态光照", "按时问候");

    StudioRoomOptions() {
        this(true, true, true);
    }

    StudioRoomOptions(boolean touch, boolean lighting, boolean greetings) {
        this(touch, lighting, greetings, null, null);
    }

    public boolean greetings() {
        return greetingsAt(LocalTime.now());
    }

    boolean greetingsAt(LocalTime now) {
        if (!greetingsEnabled || quietFrom == null) return greetingsEnabled;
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
                # 三个开关填「开」或「关」。只更改本机研究室的表现。
                # 触碰控制点按博士时的互动回应。
                # 动态光照让室内光线随本机时段变化。
                # 按时问候让博士按当前时段向你打招呼。
                # 安静时段填「关」或本机起止时间，例如 22:00-05:00。
                # 在此期间进入研究室会略过问候，结束时恢复原设置，研究照常进行。
                """ + settings() + (quietFrom == null ? "安静时段=关\n" : "");
    }

    static StudioRoomOptions save(Path profile, String form) throws IOException {
        var options = parse(form);
        ProfileFiles.update(profile, CATEGORY, FILE, current -> {
            if (current.isPresent() && decode(current.get()).quietFrom != null
                    && form.lines().noneMatch(row -> row.strip().startsWith("安静时段"))) {
                throw new IOException("请保留安静时段一行，若要取消请填「关」。");
            }
            return options.settings().getBytes(UTF_8);
        });
        return options;
    }

    private String settings() {
        return "触碰=" + (touch ? "开" : "关") + "\n动态光照=" + (lighting ? "开" : "关")
                + "\n按时问候=" + (greetingsEnabled ? "开" : "关") + "\n"
                + (quietFrom == null ? "" : "安静时段=" + quietFrom + "-" + quietUntil + "\n");
    }

    private static StudioRoomOptions decode(byte[] bytes) throws IOException {
        if (bytes.length > 256) throw new IOException("请核对研究室偏好文件。");
        String text = new String(bytes, UTF_8).replaceFirst("^\uFEFF", "").replace("\r\n", "\n");
        var options = parse(text);
        // A three-switch record omits quiet hours. Current forms can also spell out
        // the disabled state. Accept either complete layout, with or without a final LF.
        String canonical = options.settings();
        String complete = text.endsWith("\n") ? text : text + "\n";
        if (!complete.equals(canonical)
                && !(options.quietFrom == null && complete.equals(canonical + "安静时段=关\n"))) {
            throw new IOException("研究室偏好文件内容异常，已保留原件。");
        }
        return options;
    }

    private static StudioRoomOptions parse(String form) throws IOException {
        if (form == null || form.length() > 4096) throw new IOException("请使用研究室偏好表单。");
        var values = new HashMap<String, Boolean>();
        LocalTime from = null, until = null;
        boolean quietSpecified = false;
        for (String row : form.lines().map(String::strip).toList()) {
            if (row.isBlank() || row.startsWith("#")) continue;
            String[] parts = row.split("=", 2);
            String key = parts[0].strip();
            if (parts.length == 2 && key.equals("安静时段")) {
                if (quietSpecified) throw new IOException("安静时段只能填一次。");
                quietSpecified = true;
                String value = parts[1].strip();
                if (value.equals("关") || value.equals("关闭")) continue;
                if (!value.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]-(?:[01][0-9]|2[0-3]):[0-5][0-9]")) {
                    throw new IOException("安静时段应填「关」或起止时间，例如 22:00-05:00。");
                }
                from = LocalTime.parse(value.substring(0, 5));
                until = LocalTime.parse(value.substring(6));
                if (from.equals(until)) throw new IOException("起止时间不能相同。全天不问候可关闭按时问候。");
                continue;
            }
            if (parts.length != 2 || !KEYS.contains(key) || values.containsKey(key))
                throw new IOException("请保留原有三个开关，每项只填一次。");
            values.put(key, switch (parts[1].strip()) {
                case "开", "开启" -> true;
                case "关", "关闭" -> false;
                default -> throw new IOException("请在「" + key + "」等号后填开或关。");
            });
        }
        if (!values.keySet().equals(KEYS)) throw new IOException("请填齐触碰、动态光照和按时问候。");
        return new StudioRoomOptions(values.get("触碰"), values.get("动态光照"), values.get("按时问候"), from, until);
    }
}
