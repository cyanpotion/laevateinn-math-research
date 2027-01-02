package com.xenoamess.cyan_potion.laevateinn.accounts;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.net.http.HttpHeaders;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class UsageWindowsTest {
    private static final Instant NOW = Instant.parse("2026-03-15T10:00:00Z");
    private static final String USED = "x-codex-primary-used-percent";
    private static final String MINUTES = "x-codex-primary-window-minutes";
    private static final String RESET = "x-codex-primary-reset-at";

    private static Optional<UsageWindows> read(Map<String, List<String>> fields) {
        return UsageWindows.fromHeaders(HttpHeaders.of(fields, (name, value) -> true), NOW);
    }

    @Test void fullPrecisionPercentageSurvivesAnAlreadyResetSiblingWindow() {
        var sample = read(Map.of(
                USED, List.of("100"), MINUTES, List.of("300"), RESET, List.of(Long.toString(NOW.getEpochSecond())),
                "x-codex-secondary-used-percent", List.of("33.333333333333336"),
                "x-codex-secondary-window-minutes", List.of("10080"))).orElseThrow();
        assertEquals("Codex 7天余约67%", sample.summary(NOW).orElseThrow());
        assertEquals(1, sample.details(NOW).size());
        assertTrue(sample.details(NOW).getFirst().contains("副窗口"));
        assertTrue(read(Map.of(USED, List.of("100.00000000000001"), MINUTES, List.of("300"))).isEmpty());
    }

    @Test void summaryFallsBackToTheSecondaryWindowAtTheExactPrimaryReset() {
        var reset = NOW.plusSeconds(60);
        var sample = read(Map.of(
                "X-Codex-Primary-Used-Percent", List.of("37.5"),
                MINUTES, List.of("300"),
                RESET, List.of(Long.toString(reset.getEpochSecond())),
                "x-codex-secondary-used-percent", List.of("100"),
                "x-codex-secondary-window-minutes", List.of("10080"))).orElseThrow();

        assertEquals(NOW, sample.observedAt());
        assertEquals("Codex 5小时余约63%", sample.summary(reset.minusNanos(1)).orElseThrow());
        var local = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault());
        assertEquals(List.of("5小时余约63%  " + local.format(reset) + " 重置", "7天余约0%  未提供重置时间"),
                sample.rows(NOW));
        assertEquals(List.of("7天余约0%  未提供重置时间"), sample.rows(reset));
        var rows = sample.details(NOW);
        assertEquals(2, rows.size());
        assertTrue(rows.getFirst().contains("主窗口"));
        assertTrue(rows.getFirst().contains(local.format(reset) + " 重置"));
        assertTrue(rows.getFirst().contains("OpenAI 响应头 " + local.format(NOW)));
        assertTrue(rows.getLast().contains("副窗口"));
        assertTrue(rows.getLast().contains("未提供重置时间"));
        assertEquals(List.of(rows.getLast()), sample.details(reset));
        assertEquals(3, sample.report(NOW).lines().count());
        assertTrue(sample.report(NOW).contains(rows.getFirst().lines().findFirst().orElseThrow()));
        assertTrue(sample.report(NOW).contains(rows.getLast()));
        assertEquals(rows.getLast(), sample.report(reset));
        assertEquals("Codex 7天余约0%", sample.summary(reset).orElseThrow());
    }

    @Test void neitherSummaryNorDetailsOutliveFiveMinutesOrSurviveClockRollback() {
        var sample = read(Map.of(USED, List.of("0"), MINUTES, List.of("45"))).orElseThrow();
        var end = NOW.plusSeconds(300);
        assertEquals("Codex 45分钟余约100%", sample.summary(end.minusNanos(1)).orElseThrow());
        for (var time : List.of(NOW.minusNanos(1), end, end.plusSeconds(600))) {
            assertTrue(sample.summary(time).isEmpty());
            assertTrue(sample.rows(time).isEmpty());
            assertTrue(sample.details(time).isEmpty());
        }
    }

    @Test void delayedHeadersCanUpdateOnlyTheWindowWhoseReadingIsOlder() throws Exception {
        var initial = read(Map.of(USED, List.of("5"), MINUTES, List.of("300"),
                "x-codex-secondary-used-percent", List.of("10"),
                "x-codex-secondary-window-minutes", List.of("10080"))).orElseThrow();
        var now = NOW.plusSeconds(120);
        var primary = UsageWindows.fromNotification(new ObjectMapper().readTree("""
                {"rateLimits":{"limitId":"codex","primary":{"usedPercent":80,"windowDurationMins":300}}}
                """), now).orElseThrow();
        var sparse = initial.merge(primary, now);
        assertEquals(List.of(primary.details(now).getFirst(), initial.details(now).getLast()), sparse.details(now));
        assertEquals(String.join("\n", sparse.details(now)), sparse.report(now));
        assertEquals(NOW.plusSeconds(300), sparse.nextChangeAfter(now).orElseThrow());
        assertEquals(primary.details(now), sparse.details(NOW.plusSeconds(300)));

        var reset = NOW.plusSeconds(180);
        var delayed = UsageWindows.fromHeaders(HttpHeaders.of(Map.of(
                USED, List.of("40"), MINUTES, List.of("300"),
                "x-codex-secondary-used-percent", List.of("30"),
                "x-codex-secondary-window-minutes", List.of("10080"),
                "x-codex-secondary-reset-at", List.of(Long.toString(reset.getEpochSecond()))),
                (name, value) -> true), NOW.plusSeconds(60)).orElseThrow();
        var merged = sparse.merge(delayed, now);
        assertSame(merged, merged.merge(initial, now));
        assertEquals(now, merged.observedAt());
        assertEquals(List.of(primary.details(now).getFirst(), delayed.details(now).getLast()), merged.details(now));
        assertEquals(reset, merged.nextChangeAfter(now).orElseThrow());
        assertEquals(primary.details(now), merged.details(reset));
        assertEquals(now.plusSeconds(300), merged.nextChangeAfter(reset).orElseThrow());
        assertTrue(merged.rows(now.minusNanos(1)).isEmpty());
    }

    @Test void displayDeadlinesFollowBothResetsThenTheExpiredHint() {
        var primary = NOW.plusSeconds(88);
        var secondary = NOW.plusSeconds(12);
        var sample = read(Map.of(USED, List.of("50"), MINUTES, List.of("300"),
                RESET, List.of(Long.toString(primary.getEpochSecond())),
                "x-codex-secondary-used-percent", List.of("70"),
                "x-codex-secondary-window-minutes", List.of("10080"),
                "x-codex-secondary-reset-at", List.of(Long.toString(secondary.getEpochSecond())))).orElseThrow();
        assertEquals(NOW, sample.nextChangeAfter(NOW.minusNanos(1)).orElseThrow());
        assertEquals(secondary, sample.nextChangeAfter(NOW).orElseThrow());
        assertEquals(primary, sample.nextChangeAfter(secondary).orElseThrow());
        assertEquals(NOW.plusSeconds(300), sample.nextChangeAfter(primary).orElseThrow());
        assertTrue(sample.nextChangeAfter(NOW.plusSeconds(300)).isEmpty());
    }

    @Test void hintsExplainMissingAndInvalidReadingsIndependentlyOfSelection() {
        var sample = read(Map.of(USED, List.of("100"), MINUTES, List.of("300"),
                RESET, List.of(Long.toString(NOW.plusSeconds(90).getEpochSecond()))));
        for (boolean selected : List.of(false, true)) {
            assertEquals("服务未返回用量", UsageWindows.hint(Optional.empty(), selected, NOW));
            assertEquals("Codex 5小时余约0%", UsageWindows.hint(sample, selected, NOW));
            assertEquals("本机时间早于读数接收时间", UsageWindows.hint(sample, selected, NOW.minusSeconds(1)));
            assertEquals("窗口已重置，等待新读数", UsageWindows.hint(sample, selected, NOW.plusSeconds(90)));
            assertEquals("用量读数已过期", UsageWindows.hint(sample, selected, NOW.plusSeconds(300)));
        }
    }

    @Test void unrelatedIncompleteAndAmbiguousHeadersCannotCreateAnEstimate() {
        assertTrue(read(Map.of("x-ratelimit-remaining-tokens", List.of("1000"),
                "x-other-primary-used-percent", List.of("10"), MINUTES, List.of("30"))).isEmpty());
        assertTrue(read(Map.of(USED, List.of("50"))).isEmpty());
        var valid = Map.of(USED, List.of("25"), MINUTES, List.of("300"),
                RESET, List.of(Long.toString(NOW.plusSeconds(120).getEpochSecond())));
        for (var key : valid.keySet()) {
            var duplicate = new HashMap<>(valid);
            var value = valid.get(key).getFirst();
            duplicate.put(key, List.of(value, value));
            assertTrue(read(duplicate).isEmpty(), key);
        }
        for (var used : List.of("", "-1", "100.00001", "NaN", "Infinity", "1e1", "10,20", "42%")) {
            assertTrue(read(Map.of(USED, List.of(used), MINUTES, List.of("300"))).isEmpty(), used);
        }
        for (var minutes : List.of("0", "-30", "60.5", "9999999999999999")) {
            assertTrue(read(Map.of(USED, List.of("42"), MINUTES, List.of(minutes))).isEmpty(), minutes);
        }
        for (var reset : List.of("", " ", "0", "invalid", "9999999999999999", Long.toString(NOW.getEpochSecond()))) {
            assertTrue(read(Map.of(USED, List.of("42"), MINUTES, List.of("30"),
                    RESET, List.of(reset))).isEmpty(), reset);
        }
    }

    @Test void notificationsRequireACodexLimitAndNumericFieldsAndExpireEachWindowSeparately() throws Exception {
        var params = new ObjectMapper().readTree("""
                {"rateLimits":{"primary":{"usedPercent":0,"windowDurationMins":300,"resetsAt":null},
                               "secondary":{"usedPercent":66.51,"windowDurationMins":45}}}
                """);
        var meter = params.withObject("/rateLimits");
        assertTrue(UsageWindows.fromNotification(params, NOW).isEmpty());
        meter.put("limitId", "other");
        assertTrue(UsageWindows.fromNotification(params, NOW).isEmpty());
        meter.put("limitId", "codex");
        assertEquals(2, UsageWindows.fromNotification(params, NOW).orElseThrow().details(NOW).size());
        meter.withObject("/primary").put("usedPercent", "0");
        var reset = NOW.plusSeconds(20);
        meter.withObject("/secondary").put("resetsAt", reset.getEpochSecond());
        var sample = UsageWindows.fromNotification(params, NOW).orElseThrow();
        assertEquals("Codex 45分钟余约33%", sample.summary(NOW).orElseThrow());
        assertTrue(sample.rows(NOW).getFirst().startsWith("45分钟余约33%"));
        assertEquals(1, sample.details(NOW).size());
        assertTrue(sample.details(NOW).getFirst().contains("Codex 通知"));
        assertTrue(sample.summary(reset).isEmpty());
        assertTrue(sample.details(reset).isEmpty());
        assertTrue(UsageWindows.fromNotification(params, reset).isEmpty());
    }
}
