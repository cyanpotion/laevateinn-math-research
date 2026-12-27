package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

final class StudioBudgetTest {
    @TempDir Path profile;
    private final UUID registration = UUID.randomUUID();
    private final TestClock clock = new TestClock();

    private static final class TestClock extends Clock {
        int minute;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        @Override public Instant instant() { return Instant.EPOCH.plus(Duration.ofMinutes(minute)); }
    }

    private StudioBudget.Ticket begin(StudioBudget room, String paper) throws IOException {
        return room.begin(registration, paper, 5, false, "test-model", UUID.randomUUID());
    }

    @Test void reservationsAreDurableBeforeTransportAndNeverContainMessagesOrAccountLabels() throws Exception {
        var room = new StudioBudget(profile, clock);
        UUID request = UUID.randomUUID();
        var ticket = room.begin(registration, "book", 6, true, "not-an-id / private@example.org", request);
        try (ticket) {
            var first = BudgetLog.load(profile).receipts().getFirst();
            assertEquals(request.toString(), first.request().requestId());
            assertEquals("independent", first.request().role());
            assertEquals("unknown", first.request().model());
            assertEquals(new Usage(Outcome.UNKNOWN, -1, -1), first.usage());
            assertEquals(first.started(), first.ended());
            clock.minute = 7;
            ticket.finish(Outcome.COMPLETED);
            ticket.finish(Outcome.FAILED);
        }
        var saved = BudgetLog.load(profile).receipts();
        assertEquals(1, saved.size());
        assertEquals(new Usage(Outcome.COMPLETED, -1, -1), saved.getFirst().usage());
        assertEquals(clock.instant(), saved.getFirst().ended());
        var restored = new StudioBudget(profile, clock);
        assertThrows(IOException.class, () -> restored.begin(UUID.randomUUID(), "other", 1, false, "m", request));
        var report = restored.report(null);
        assertTrue(report.contains("第 6 步 · 独立核对"));
        assertTrue(report.contains("输入 1 次未知，输出 1 次未知"));
        assertFalse(report.contains(registration.toString()));
        assertFalse(report.contains("private"));
        assertEquals("unknown", BudgetLog.modelId("sk-not-a-credential"));
    }

    @Test void overlappingIntervalsCountOnceAndOnlyReportedTokenTotalsAreShown() throws Exception {
        var room = new StudioBudget(profile, clock);
        room.save("one", room.template("one").replace("全室活跃分钟=不限", "全室活跃分钟=１０")
                .replace("本篇活跃分钟=不限", "本篇活跃分钟=4"));
        try (var one = begin(room, "one")) {
            clock.minute = 2;
            try (var two = begin(room, "two")) {
                assertEquals(Duration.ofMinutes(2), one.remaining());
                assertEquals(Duration.ofMinutes(8), two.remaining());
                clock.minute = 4;
                one.finish(new Usage(Outcome.COMPLETED, 13, -1));
                assertTrue(assertThrows(IOException.class, () -> begin(room, "one")).getMessage().contains("本篇活跃时长"));
                clock.minute = 10;
                assertEquals(Duration.ZERO, two.remaining());
            }
        }
        clock.minute = 150;
        var restored = new StudioBudget(profile, clock);
        assertTrue(restored.summary(null).contains("活跃 600 秒"));
        assertTrue(restored.summary("one").contains("活跃 240 秒"));
        assertTrue(restored.report(null).contains("已报 13，1 次未知"));
        assertTrue(restored.report(null).contains("结果未知 1 次"));
        assertTrue(assertThrows(IOException.class, () -> begin(restored, "two")).getMessage().contains("全室活跃时长"));
    }

    @Test void unrepresentableInputTotalsCannotHideOutputCountsOrPreventReopening() throws Exception {
        var room = new StudioBudget(profile, clock);
        for (long input : new long[]{Long.MAX_VALUE, 1, 5}) {
            try (var sent = begin(room, "one")) {
                sent.finish(new Usage(Outcome.COMPLETED, input, 2));
            }
        }
        assertTrue(new StudioBudget(profile, clock).report("one").contains("输入 总量未知，输出 6"));
    }

    @Test void pauseAndTighteningNeverCancelAnActiveTicketOrRefundUsage() throws Exception {
        var room = new StudioBudget(profile, clock);
        try (var sent = begin(room, "one")) {
            room.save("one", room.template("one").replace("本篇同时请求=不限", "本篇同时请求=0"));
            assertThrows(IOException.class, () -> begin(room, "one"));
            try (var other = begin(room, "two")) {
                other.finish(Outcome.REJECTED);
            }
            assertTrue(sent.remaining().isPositive());
            room.save("one", room.template("one").replace("本篇同时请求=0", "本篇同时请求=不限")
                    .replace("全室累计请求=不限", "全室累计请求=2"));
            assertThrows(IOException.class, () -> begin(room, "two"));
            sent.finish(Outcome.COMPLETED);
        }
        var restored = new StudioBudget(profile, clock);
        assertThrows(IOException.class, () -> begin(restored, "one"));
        restored.save(null, restored.template(null).replace("全室累计请求=2", "全室累计请求=3"));
        try (var last = begin(restored, "one")) { last.finish(Outcome.FAILED); }
        assertTrue(restored.report(null).contains("失败或拒绝 2 次"));
        assertTrue(restored.summary(null).contains("累计 3/3 次"));
    }

    @Test void twoWindowsCannotBorrowTheSameSlotOrOverwriteOtherPolicyChanges() throws Exception {
        var first = new StudioBudget(profile, clock);
        var second = new StudioBudget(profile, clock);
        var stale = first.template("one");
        second.save(null, second.template(null).replace("全室同时请求=不限", "全室同时请求=1"));
        assertThrows(IOException.class, () -> first.save("one", stale));
        try (var current = begin(first, "one")) {
            assertThrows(IOException.class, () -> begin(first, "two"));
            assertThrows(IOException.class, () -> begin(second, "two"));
            assertThrows(IOException.class, () -> second.save(null, second.template(null)));
            current.finish(Outcome.COMPLETED);
        }
        try (var other = begin(second, "two")) { other.finish(Outcome.COMPLETED); }
        assertEquals(2, BudgetLog.load(profile).receipts().size());
    }

    @Test void concurrentDispatchNeverCrossesTheSharedCeiling() throws Exception {
        var room = new StudioBudget(profile, clock);
        room.save(null, room.template(null).replace("全室同时请求=不限", "全室同时请求=2"));
        var ready = new CountDownLatch(8);
        var release = new CountDownLatch(1);
        var admitted = new AtomicInteger();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 8; i++) {
                String paper = "paper" + i;
                workers.submit(() -> {
                    try (var ticket = begin(room, paper)) {
                        admitted.incrementAndGet();
                        ready.countDown();
                        release.await(10, TimeUnit.SECONDS);
                        ticket.finish(Outcome.COMPLETED);
                    } catch (IOException denied) {
                        ready.countDown();
                    }
                    return null;
                });
            }
            try {
                assertTrue(ready.await(8, TimeUnit.SECONDS));
                assertEquals(2, admitted.get());
                assertEquals(2, BudgetLog.load(profile).receipts().size());
            } finally {
                release.countDown();
            }
        }
        assertEquals(2, BudgetLog.load(profile).receipts().stream()
                .filter(r -> r.usage().outcome() == Outcome.COMPLETED).count());
    }

    @Test void malformedSettingsDoNotDiscardValidLimits() throws Exception {
        var room = new StudioBudget(profile, clock);
        var initial = room.template("one");
        assertThrows(IOException.class, () -> room.save("other", initial));
        for (String invalid : new String[]{"", "-2", "+5", "１２.０", "1000000000", "不限\n意外字段=1"}) {
            assertThrows(IOException.class, () -> room.save("one",
                    initial.replace("全室累计请求=不限", "全室累计请求=" + invalid)));
        }
        assertEquals(initial, room.template("one"));
        assertTrue(BudgetLog.load(profile).empty());
    }

    @Test void changedLedgerBlocksNewCallsAndCannotBeOverwrittenOnClose() throws Exception {
        var room = new StudioBudget(profile, clock);
        Path file = profile.resolve("research-budget/requests.bin");
        byte[] damaged;
        try (var ticket = begin(room, "one")) {
            damaged = Files.readAllBytes(file);
            damaged[damaged.length / 2] ^= 1;
            Files.write(file, damaged);
            ticket.finish(Outcome.COMPLETED);
        }
        assertThrows(IOException.class, () -> begin(room, "one"));
        assertThrows(IOException.class, () -> BudgetLog.load(profile));
        var reopened = new StudioBudget(profile, clock);
        assertTrue(reopened.summary(null).contains("停发"));
        assertThrows(IOException.class, () -> begin(reopened, "two"));
        assertArrayEquals(damaged, Files.readAllBytes(file));
    }

    @Test void interruptionKeepsItsStatusAndRecordsOnlyKnownTime() throws Exception {
        var room = new StudioBudget(profile, clock);
        var ticket = begin(room, "one");
        clock.minute = 3;
        Thread.currentThread().interrupt();
        try {
            ticket.close();
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        var receipt = BudgetLog.load(profile).receipts().getFirst();
        assertEquals(Outcome.UNKNOWN, receipt.usage().outcome());
        assertEquals(clock.instant(), receipt.ended());
    }
}
