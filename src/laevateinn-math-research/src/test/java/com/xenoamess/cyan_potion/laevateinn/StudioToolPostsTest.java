package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class StudioToolPostsTest {
    @TempDir Path profile;
    private final UUID owner = UUID.randomUUID(), initial = UUID.randomUUID();
    private boolean valid = true;
    private int minute;
    private final Clock clock = new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        @Override public Instant instant() { return Instant.EPOCH.plus(Duration.ofMinutes(minute)); }
    };

    private StudioToolPosts start(StudioBudget budget) throws IOException {
        return new StudioToolPosts(budget.begin(owner, "paper", 4, false, "model", initial), () -> valid);
    }

    @Test void threePostsHaveSeparateDurableReceiptsAndExcludeLocalToolTime() throws Exception {
        var room = new StudioBudget(profile, clock);
        room.save("paper", room.template("paper").replace("全室同时请求=不限", "全室同时请求=1")
                .replace("本篇活跃分钟=不限", "本篇活跃分钟=6"));
        try (var posts = start(room)) {
            var control = posts.control();
            assertSame(posts, control.posts());
            assertThrows(Unavailable.class, posts::next);
            minute = 1;
            posts.beforeTool(21, 3);
            assertEquals(new Usage(Outcome.COMPLETED, 21, 3), BudgetLog.load(profile).receipts().getFirst().usage());
            assertTrue(room.summary(null).contains("同时 0/1"));
            assertThrows(Unavailable.class, () -> posts.beforeTool(90, 10));
            minute = 11;
            UUID second = posts.next();
            assertEquals(Duration.ofMinutes(5), control.check());
            var pending = BudgetLog.load(profile).receipts().getLast();
            assertEquals(second.toString(), pending.request().requestId());
            assertEquals(new Usage(Outcome.UNKNOWN, -1, -1), pending.usage());
            minute = 13;
            posts.beforeTool(-1, -1);
            minute = 23;
            UUID third = posts.next();
            assertEquals(Duration.ofMinutes(3), control.check());
            minute = 24;
            posts.finish(new Usage(Outcome.COMPLETED, 7, 4));
            assertThrows(Unavailable.class, posts::next);
            var records = BudgetLog.load(profile).receipts();
            assertEquals(List.of(initial, second, third), records.stream()
                    .map(r -> UUID.fromString(r.request().requestId())).toList());
            for (var r : records) {
                assertEquals(BudgetLog.request(owner, "paper", 4, false, "model",
                        UUID.fromString(r.request().requestId())), r.request());
            }
            assertEquals(new Usage(Outcome.COMPLETED, -1, -1), records.get(1).usage());
        }
        var reopened = new StudioBudget(profile, clock);
        assertTrue(reopened.summary("paper").contains("活跃 240 秒"));
        assertTrue(reopened.report("paper").contains("输入 已报 28，1 次未知，输出 已报 7，1 次未知"));
        assertThrows(IOException.class, () -> start(reopened));
    }

    @ParameterizedTest
    @ValueSource(strings = {"全室累计请求", "本篇累计请求", "全室活跃分钟", "本篇活跃分钟"})
    void lastSlotStopsBeforeTheToolAndPreservesTheAcceptedTurn(String field) throws Exception {
        var room = new StudioBudget(profile, clock);
        room.save("paper", room.template("paper").replace(field + "=不限", field + "=1"));
        try (var posts = start(room)) {
            minute = 1;
            var denied = assertThrows(Unavailable.class, () -> posts.beforeTool(8, 2));
            assertTrue(denied.budgetLimited());
            assertEquals(Delivery.ACCEPTED, posts.failed(denied).delivery());
            assertThrows(Unavailable.class, posts::next);
        }
        var saved = BudgetLog.load(profile).receipts();
        assertEquals(1, saved.size());
        assertEquals(new Usage(Outcome.COMPLETED, 8, 2), saved.getFirst().usage());
    }

    @Test void anotherWindowCanUseTheRemainingSlotWhileTheToolRuns() throws Exception {
        var room = new StudioBudget(profile, clock);
        room.save(null, room.template(null).replace("全室累计请求=不限", "全室累计请求=2"));
        try (var posts = start(room)) {
            posts.beforeTool(8, 2);
            var other = new StudioBudget(profile, clock);
            try (var reading = other.begin(owner, "other", 0, false, "model", UUID.randomUUID())) {
                reading.finish(Outcome.COMPLETED);
            }
            var denied = assertThrows(Unavailable.class, posts::next);
            assertTrue(denied.budgetLimited());
            assertEquals(Delivery.ACCEPTED, posts.failed(denied).delivery());
        }
        assertEquals(List.of("paper", "other"), BudgetLog.load(profile).receipts().stream()
                .map(r -> r.request().paper()).toList());
    }

    @Test void revokedPermissionAfterToolBlocksAdmissionWithoutLosingPriorUsage() throws Exception {
        try (var posts = start(new StudioBudget(profile, clock))) {
            posts.beforeTool(5, 4);
            valid = false;
            var refused = assertThrows(Unavailable.class, posts::next);
            valid = true;
            assertThrows(Unavailable.class, posts::next);
            assertEquals(Delivery.ACCEPTED, posts.failed(refused).delivery());
        }
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(1, receipts.size());
        assertEquals(new Usage(Outcome.COMPLETED, 5, 4), receipts.getFirst().usage());
    }

    @Test void interruptionOnlyLeavesTheUnfinishedPostUnknown() throws Exception {
        var room = new StudioBudget(profile, clock);
        try (var posts = start(room)) {
            posts.beforeTool(4, 2);
            posts.next();
            Thread.currentThread().interrupt();
            try {
                posts.close();
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
            assertTrue(room.summary(null).contains("同时 0/"));
            assertThrows(Unavailable.class, posts::next);
        }
        var records = BudgetLog.load(profile).receipts();
        assertEquals(2, records.size());
        assertEquals(new Usage(Outcome.COMPLETED, 4, 2), records.getFirst().usage());
        assertEquals(new Usage(Outcome.UNKNOWN, -1, -1), records.getLast().usage());
    }

    @Test void aCompletedResponseWithheldByTheTransportRetainsItsOwnTokenCounts() throws Exception {
        try (var posts = start(new StudioBudget(profile, clock))) {
            posts.beforeTool(4, 2);
            posts.next();
            var stop = posts.failed(Unavailable.budget(7, 3));
            assertTrue(stop.budgetLimited());
            assertEquals(Delivery.ACCEPTED, stop.delivery());
        }
        var records = BudgetLog.load(profile).receipts();
        assertEquals(2, records.size());
        assertEquals(new Usage(Outcome.COMPLETED, 4, 2), records.getFirst().usage());
        assertEquals(new Usage(Outcome.COMPLETED, 7, 3), records.getLast().usage());
    }

    @Test void refusedContinuationDoesNotRefundAnEarlierAcceptedTurn() throws Exception {
        try (var posts = start(new StudioBudget(profile, clock))) {
            posts.beforeTool(5, 4);
            posts.next();
            var failure = posts.failed(Unavailable.rateLimited(Delivery.REJECTED));
            assertTrue(failure.rateLimited());
            assertEquals(Delivery.ACCEPTED, failure.delivery());
        }
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(new Usage(Outcome.COMPLETED, 5, 4), receipts.getFirst().usage());
        assertEquals(new Usage(Outcome.REJECTED, -1, -1), receipts.getLast().usage());
    }

    @Test void unconfirmedContinuationCannotBeReplayedOnRestart() throws Exception {
        UUID next;
        try (var posts = start(new StudioBudget(profile, clock))) {
            posts.beforeTool(5, 4);
            next = posts.next();
            assertEquals(Delivery.UNKNOWN, posts.failed(Unavailable.unconfirmed(Unavailable.Issue.DISCONNECTED)).delivery());
        }
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(new Usage(Outcome.COMPLETED, 5, 4), receipts.getFirst().usage());
        assertEquals(new Usage(Outcome.UNKNOWN, -1, -1), receipts.getLast().usage());
        var reopened = new StudioBudget(profile, clock);
        assertThrows(IOException.class, () -> reopened.begin(owner, "paper", 4, false, "model", next));
        assertEquals(2, BudgetLog.load(profile).receipts().size());
    }
}
