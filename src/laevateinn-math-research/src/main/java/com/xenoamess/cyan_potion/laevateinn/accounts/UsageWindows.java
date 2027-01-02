package com.xenoamess.cyan_potion.laevateinn.accounts;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/** A passive, short-lived Codex meter. This does not measure the game's subscription balance. */
public final class UsageWindows {
    private static final Duration MAX_AGE = Duration.ofMinutes(5);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("MM-dd HH:mm")
            .withZone(ZoneId.systemDefault());
    private final Instant observed;
    private final Window primary;
    private final Window secondary;

    private record Window(String name, int minutes, int remaining, Instant reset, Instant observed, String source) {
        String period() {
            if (minutes % 1440 == 0) return minutes / 1440 + "天";
            if (minutes % 60 == 0) return minutes / 60 + "小时";
            return minutes + "分钟";
        }

        String label() {
            return period() + "余约" + remaining + "%";
        }

        String resetLabel() {
            return reset == null ? "未提供重置时间" : STAMP.format(reset) + " 重置";
        }

        String detail() {
            return "Codex " + name + "    ·    " + label() + "    ·    " + resetLabel();
        }

        String receipt() {
            return "\n    来源与接收时间    " + source + " " + STAMP.format(observed);
        }

        Instant expiresAt() {
            Instant deadline = observed.plus(MAX_AGE);
            return reset != null && reset.isBefore(deadline) ? reset : deadline;
        }
    }

    private UsageWindows(Window primary, Window secondary) {
        this.primary = primary;
        this.secondary = secondary;
        this.observed = primary == null || secondary != null && secondary.observed.isAfter(primary.observed)
                ? secondary.observed : primary.observed;
    }

    // account/rateLimits/updated is sparse. Each window keeps its own source,
    // receipt time and expiration, even when a concurrent response arrives late.
    UsageWindows merge(UsageWindows update, Instant now) {
        Window first = newer(primary, update.primary, now);
        Window second = newer(secondary, update.secondary, now);
        if (first == primary && second == secondary) return this;
        if (first == update.primary && second == update.secondary) return update;
        return new UsageWindows(first, second);
    }

    private static Window newer(Window previous, Window update, Instant now) {
        // A clock correction must not let a future sample block fresh readings.
        if (previous == null || previous.observed.isAfter(now)) return update;
        return update != null && update.observed.isAfter(previous.observed) ? update : previous;
    }

    /** Only read the primary and secondary windows explicitly identified as Codex. */
    public static Optional<UsageWindows> fromHeaders(HttpHeaders headers, Instant now) {
        return read(now, "OpenAI 响应头", (name, field) -> {
            var values = headers.allValues("x-codex-" + name + "-" + field);
            if (values.isEmpty()) return "";
            return values.size() == 1 && !values.getFirst().isBlank() ? values.getFirst().strip() : "invalid";
        });
    }

    /** Decode only an update received on the registration's private Codex connection. */
    public static Optional<UsageWindows> fromNotification(JsonNode params, Instant now) {
        var meter = params.path("rateLimits");
        if (!"codex".equals(meter.path("limitId").textValue())) return Optional.empty();
        return read(now, "Codex 通知", (name, field) -> {
            var value = meter.path(name).path(switch (field) {
                case "used-percent" -> "usedPercent";
                case "window-minutes" -> "windowDurationMins";
                default -> "resetsAt";
            });
            if (value.isMissingNode() || value.isNull()) return "";
            return value.isNumber() ? value.asText() : "invalid";
        });
    }

    @FunctionalInterface private interface Value {
        String get(String name, String field);
    }

    private static Optional<UsageWindows> read(Instant now, String source, Value data) {
        var primary = window(now, source, "primary", data).orElse(null);
        var secondary = window(now, source, "secondary", data).orElse(null);
        return primary == null && secondary == null ? Optional.empty()
                : Optional.of(new UsageWindows(primary, secondary));
    }

    private static Optional<Window> window(Instant now, String source, String name, Value data) {
        String used = data.get(name, "used-percent");
        String length = data.get(name, "window-minutes");
        String epoch = data.get(name, "reset-at");
        // A decimal rendering of a double can need 17 significant digits (e.g. 100.0 / 3).
        if (!used.matches("[0-9]{1,3}([.][0-9]{1,17})?") || !length.matches("[1-9][0-9]{0,6}")
                || !epoch.isEmpty() && !epoch.matches("[0-9]{1,11}")) return Optional.empty();
        BigDecimal percent = new BigDecimal(used);
        if (percent.compareTo(BigDecimal.valueOf(100)) > 0) return Optional.empty();
        int remaining = BigDecimal.valueOf(100).subtract(percent).setScale(0, RoundingMode.HALF_UP).intValueExact();
        Instant reset = epoch.isEmpty() ? null : Instant.ofEpochSecond(Long.parseLong(epoch));
        if (reset != null && !reset.isAfter(now)) return Optional.empty();
        return Optional.of(new Window(name.equals("primary") ? "主窗口" : "副窗口",
                Integer.parseInt(length), remaining, reset, now, source));
    }

    /** Most recent receipt time on this machine, not a promise of continued availability. */
    public Instant observedAt() { return observed; }

    /** Earliest time the visible windows or the reason for a missing reading will change. */
    public Optional<Instant> nextChangeAfter(Instant now) {
        if (now.isBefore(observed)) return Optional.of(observed);
        Instant deadline = observed.plus(MAX_AGE);
        if (!now.isBefore(deadline)) return Optional.empty();
        // Even after all windows reset, the hint changes once the last reading expires.
        return current(now).map(Window::expiresAt).min(Instant::compareTo).or(() -> Optional.of(deadline));
    }

    private Stream<Window> current(Instant now) {
        if (now.isBefore(observed)) return Stream.empty();
        return Stream.of(primary, secondary).filter(Objects::nonNull).filter(w -> now.isBefore(w.expiresAt()));
    }

    /** Compact label for a single account row. Never use this hint for scheduling decisions. */
    public Optional<String> summary(Instant now) {
        return current(now).findFirst().map(window -> "Codex " + window.label());
    }

    /** A reading belongs to its registration, regardless of the sender for the next task. */
    public static String hint(Optional<UsageWindows> sample, Instant now) {
        if (sample.isEmpty()) return "服务未返回用量";
        var reading = sample.flatMap(meter -> meter.summary(now));
        if (reading.isPresent()) return reading.get();
        Instant received = sample.get().observed;
        if (now.isBefore(received)) return "本机时间早于读数接收时间";
        return Duration.between(received, now).compareTo(MAX_AGE) >= 0
                ? "用量读数已过期" : "窗口已重置，等待新读数";
    }

    /** Compatibility for callers that still pass the active sender flag. */
    public static String hint(Optional<UsageWindows> sample, boolean selected, Instant now) {
        return hint(sample, now);
    }

    /** Compact rows under the Codex heading on the local account card. */
    public List<String> rows(Instant now) {
        return current(now).map(w -> w.label() + "  " + w.resetLabel()).toList();
    }

    /** The native picker supplies localized labels without parsing the canonical report text. */
    @FunctionalInterface public interface RowFormatter {
        String format(int minutes, int remaining, String localReset);
    }

    public List<String> rows(Instant now, RowFormatter formatter) {
        return current(now).map(w -> formatter.format(w.minutes(), w.remaining(),
                w.reset() == null ? "" : STAMP.format(w.reset()))).toList();
    }

    /** Reset times are local. Omit expired samples instead of estimating the new window. */
    public List<String> details(Instant now) {
        return current(now).map(w -> w.detail() + w.receipt()).toList();
    }

    /** Share one receipt line only when both live windows came from the same source at the same instant. */
    public String report(Instant now) {
        if (primary != null && secondary != null && primary.observed.equals(secondary.observed)
                && primary.source.equals(secondary.source) && current(now).count() == 2) {
            return primary.detail() + "\n" + secondary.detail() + primary.receipt();
        }
        return String.join("\n", details(now));
    }
}
