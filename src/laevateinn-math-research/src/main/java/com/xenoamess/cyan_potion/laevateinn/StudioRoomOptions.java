package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Per-player room controls. They have no effect on research permissions or account settings. */
record StudioRoomOptions(boolean touch, boolean lighting, boolean greetingsEnabled, LocalTime quietFrom,
                         LocalTime quietUntil, int volume, boolean muted, Season season, boolean motion) {
    private static final String CATEGORY = "studio";
    private static final String FILE = "room.txt";
    private static final int DEFAULT_VOLUME = 28;
    private static final Set<String> SWITCHES = Set.of("触碰", "动态光照", "按时问候");
    private static final Set<String> OPTIONAL = Set.of("安静时段", "音乐音量", "静音", "季节窗景", "窗景动态");

    enum Season {
        AUTO("自动"), SOUTH("南半球"), SPRING("春"), SUMMER("夏"), AUTUMN("秋"), WINTER("冬"), OFF("关");

        private final String label;

        Season(String label) { this.label = label; }

        static Season parse(String value) throws IOException {
            for (var season : values()) if (season.label.equals(value)) return season;
            if (value.equals("关闭")) return OFF;
            throw new IOException("季节窗景请填自动、南半球、春、夏、秋、冬或关。");
        }
    }

    StudioRoomOptions {
        if (season == null) throw new IllegalArgumentException("请指定季节窗景。");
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

    StudioRoomOptions(boolean touch, boolean lighting, boolean greetings, LocalTime from, LocalTime until,
                      int volume, boolean muted) {
        this(touch, lighting, greetings, from, until, volume, muted, Season.AUTO, false);
    }

    Season seasonFor(LocalDate date) {
        if (season != Season.AUTO && season != Season.SOUTH) return season;
        int month = date.getMonthValue();
        if (season == Season.SOUTH) month = month > 6 ? month - 6 : month + 6;
        return switch (month) {
            case 3, 4, 5 -> Season.SPRING;
            case 6, 7, 8 -> Season.SUMMER;
            case 9, 10, 11 -> Season.AUTUMN;
            default -> Season.WINTER;
        };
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
                # 季节窗景填「自动」随本机日期按北半球变换，填「南半球」则相反。
                # 填「春」「夏」「秋」「冬」固定季节，填「关」关闭季节窗景。
                # 窗景动态默认关，保留静态窗景。填「开」启用轻微动态。
                """ + settings();
    }

    static StudioRoomOptions save(Path profile, String form) throws IOException {
        var input = fields(form);
        var saved = new StudioRoomOptions[1];
        ProfileFiles.update(profile, CATEGORY, FILE, current -> {
            // Old forms keep the latest audio and window preferences under the profile lock.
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

    private String audioSettings() {
        return switches() + schedule() + "音乐音量=" + volume + "\n静音=" + (muted ? "开" : "关") + "\n";
    }

    private String settings() {
        return audioSettings() + "季节窗景=" + season.label + "\n窗景动态=" + (motion ? "开" : "关") + "\n";
    }

    private static StudioRoomOptions decode(byte[] bytes) throws IOException {
        if (bytes.length > 256) throw new IOException("请核对研究室偏好文件。");
        String text = new String(bytes, UTF_8).replaceFirst("^\uFEFF", "").replace("\r\n", "\n");
        var options = new StudioRoomOptions().apply(fields(text));
        // Only complete layouts are valid, including pre-window, pre-audio and pre-schedule files.
        String complete = text.endsWith("\n") ? text : text + "\n";
        if (!complete.equals(options.settings()) && !complete.equals(options.audioSettings())
                && !complete.equals(options.switches() + options.schedule())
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
                from, until, level, fields.containsKey("静音") ? enabled(fields, "静音") : muted,
                fields.containsKey("季节窗景") ? Season.parse(fields.get("季节窗景")) : season,
                fields.containsKey("窗景动态") ? enabled(fields, "窗景动态") : motion);
    }
}
