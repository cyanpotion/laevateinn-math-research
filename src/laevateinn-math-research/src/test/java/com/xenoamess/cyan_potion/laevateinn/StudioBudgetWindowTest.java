package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

final class StudioBudgetWindowTest {
    @TempDir Path profile;
    private final UUID owner = UUID.randomUUID();
    private Instant now = Instant.parse("2026-12-31T23:59:00Z");
    private final Clock clock = new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    };

    private StudioBudget.Ticket send(StudioBudget room, String paper) throws IOException {
        return room.begin(owner, paper, 2, false, "test", UUID.randomUUID());
    }

    @Test void aRunningClockAloneCannotInvalidateAnotherPapersPreview() throws Exception {
        var room = new StudioBudget(profile, clock);
        room.save(null, room.template(null).replace("全室活跃分钟=不限", "全室活跃分钟=1"));
        var idle = room.preview("two");
        try (var first = send(room, "one")) {
            var shown = room.preview("two");
            assertFalse(idle.matches(shown));
            now = now.plusSeconds(59);
            var later = room.preview("two");
            assertNotEquals(shown.roomLine(), later.roomLine());
            assertTrue(shown.matches(later));
            now = now.plusSeconds(1);
            assertFalse(shown.matches(room.preview("two")));
            assertThrows(IOException.class, () -> send(room, "two"));
            first.finish(Outcome.COMPLETED);
        }
        assertFalse(idle.matches(room.preview("two")));
    }

    @Test void anotherWindowsEditInvalidatesThePreviewEvenIfTheLimitIsRestored() throws Exception {
        var reader = new StudioBudget(profile, clock);
        var writer = new StudioBudget(profile, clock);
        var initial = reader.preview("two");
        writer.save("two", writer.template("two").replace("本篇累计请求=不限", "本篇累计请求=1"));
        assertFalse(initial.matches(reader.preview("two")));
        writer.save("two", writer.template("two").replace("本篇累计请求=1", "本篇累计请求=不限"));
        assertFalse(initial.matches(reader.preview("two")));
    }

    @Test void authorizationReadsLimitsAndUsageSavedByAnotherWindowAcrossMidnight() throws Exception {
        var preview = new StudioBudget(profile, clock);
        var writer = new StudioBudget(profile, clock);
        writer.save("one", writer.template("one").replace("本篇累计请求=不限", "本篇累计请求=1")
                .replace("全室活跃分钟=不限", "全室活跃分钟=3"));
        try (var first = send(writer, "one")) {
            now = now.plusSeconds(60);
            try (var second = send(writer, "two")) {
                now = now.plusSeconds(60);
                first.finish(Outcome.COMPLETED);
                assertEquals(Duration.ofMinutes(1), second.remaining());
                now = now.plusSeconds(60);
                second.finish(Outcome.FAILED);
            }
        }
        assertTrue(preview.summary("one").contains("累计 1/1 次"));
        assertTrue(preview.summary(null).contains("活跃 180 秒（上限 3 分钟）"));
        now = now.plus(Duration.ofDays(1));
        var restored = new StudioBudget(profile, clock);
        assertEquals(preview.summary(null), restored.summary(null));
        assertTrue(assertThrows(IOException.class, () -> send(restored, "three")).getMessage().contains("全室活跃时长"));
    }

    @Test void batchPreviewUsesTheSamePolicyForEveryPaperAndRefreshesOnReopen() throws Exception {
        var reader = new StudioBudget(profile, clock);
        var writer = new StudioBudget(profile, clock);
        writer.save("one", writer.template("one").replace("本篇累计请求=不限", "本篇累计请求=2"));
        var batch = reader.summaries();
        assertTrue(batch.apply("one").contains("累计 0/2 次"));
        writer.save(null, writer.template(null).replace("全室同时请求=不限", "全室同时请求=0"));
        assertTrue(batch.apply(null).contains("同时 0/不限"));
        assertTrue(reader.summaries().apply(null).contains("同时 0/0"));
        assertThrows(IOException.class, () -> send(reader, "one"));
    }

    @Test void reportsPreserveZeroAndMissingReadingsIndependentlyOfRunningRequests() throws Exception {
        var room = new StudioBudget(profile, clock);
        try (var pending = send(room, "two")) {
            try (var first = send(room, "one")) {
                first.finish(new Usage(Outcome.COMPLETED, 0, -1));
            }
            assertTrue(room.report(null).contains("输入 0，输出 1 次未知"));
            try (var second = send(room, "one")) {
                second.finish(new Usage(Outcome.COMPLETED, -1, 0));
            }
            assertTrue(room.report(null).contains("输入 已报 0，1 次未知，输出 已报 0，1 次未知"));
            pending.finish(Outcome.UNKNOWN);
        }
        var restored = new StudioBudget(profile, clock);
        assertTrue(restored.report(null).contains("输入 已报 0，2 次未知，输出 已报 0，2 次未知"));
        assertTrue(restored.report("two").contains("输入 1 次未知，输出 1 次未知"));
    }

    @Test void overflowDoesNotSuppressTheNumberOfMissingReadings() throws Exception {
        var room = new StudioBudget(profile, clock);
        for (long output : new long[]{Long.MAX_VALUE, 1, -1}) {
            try (var ticket = send(room, "one")) {
                ticket.finish(new Usage(Outcome.COMPLETED, 1, output));
            }
        }
        assertTrue(room.report(null).contains("输入 3，输出 总量未知，1 次未知"));
    }
}
