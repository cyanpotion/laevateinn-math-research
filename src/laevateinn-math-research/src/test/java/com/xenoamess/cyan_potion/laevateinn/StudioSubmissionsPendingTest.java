package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.*;

final class StudioSubmissionsPendingTest {
    @TempDir Path profile;

    private void register(String event, String... fields) throws IOException {
        String form = StudioSubmissions.template(profile, "paper").replace("\n事件=", "\n事件=" + event);
        for (String field : fields) {
            int start = form.indexOf("\n" + field.substring(0, field.indexOf('=') + 1));
            form = form.substring(0, start) + "\n" + field + form.substring(form.indexOf('\n', start + 1));
        }
        String result = StudioSubmissions.record(profile, "paper", form);
        assertTrue(result.startsWith("已在本机登记"), result);
    }

    @Test void correctedDecisionDefersTheTransferAndItsRevisionUntilTheJournalInstant() throws IOException {
        register("投稿", "期刊=First", "版本=2");
        register("外审");
        register("拒稿", "时间=2025-12-31T23:30Z");
        register("拒稿", "期刊=First", "更正序号=1.3", "原因=核对时间", "时间=2098-01-01T00:30+14:00");
        var before = Clock.fixed(Instant.parse("2097-12-31T10:29:59Z"), ZoneId.of("Pacific/Honolulu"));
        var report = StudioSubmissions.report(profile, "paper", before);
        assertTrue(report.contains("第 1 次  ·  First  ·  外审  ·  已修回 0 次"), report);
        var form = StudioSubmissions.template(profile, "paper", before);
        assertTrue(form.contains("当前为外审") && form.contains("1.3") && form.contains("暂未生效"));
        assertFalse(form.contains("请先登记计划或投稿"));

        register("投稿", "期刊=Next", "版本=3");
        register("小修");
        register("修回", "版本=4");
        var waiting = StudioSubmissions.report(profile, "paper", before);
        assertTrue(waiting.contains("最近一次  ·  First  ·  外审  ·  最近投出第 2 版"), waiting);
        assertTrue(waiting.contains("第 2 次  ·  Next  ·  暂未生效"));
        assertTrue(waiting.contains("2.3  修回  ·  日期未知  ·  暂未生效  ·  第 4 版"));
        assertFalse(waiting.contains("已修回 1 次"));

        var at = Clock.offset(before, Duration.ofSeconds(1));
        var effective = StudioSubmissions.report(profile, "paper", at);
        assertTrue(StudioSubmissions.template(profile, "paper", at).contains("最近登记为修回"));
        assertTrue(effective.contains("最近一次  ·  Next  ·  修回  ·  最近投出第 4 版"), effective);
        assertTrue(effective.contains("第 1 次  ·  First  ·  拒稿  ·  已修回 0 次"));
        assertTrue(effective.contains("第 2 次  ·  Next  ·  修回  ·  已修回 1 次"));
        assertFalse(effective.contains("暂未生效"));
    }
}
