package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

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
        return new StudioToolPosts(budget.begin(owner, "paper", 4, false, "model", initial), () -> valid, true);
    }

    private static ResearchTools review(AtomicBoolean active) {
        return ResearchTools.reviewEvidence(Map.of("Challenge.lean", "example : True := trivial"), active::get);
    }

    @Test void anExistingBlindCheckCannotBeReboundAsASupplementaryReview() throws Exception {
        var room = new StudioBudget(profile, clock);
        var ticket = room.begin(owner, "paper", 6, true, true, "model", initial);
        try (var blind = new StudioToolPosts(ticket, () -> true, null)) {
            assertTrue(blind.control(StudioExecution.Mode.DIRECT).check().isPositive());
            assertThrows(IllegalStateException.class,
                    () -> new StudioToolPosts(ticket, () -> true, review(new AtomicBoolean(true))));
            assertThrows(Unavailable.class, () -> blind.beforeTool(1, 2));
            assertThrows(IOException.class, ticket::checkContinuation);
            assertThrows(IOException.class, () -> ticket.continuation(UUID.randomUUID()));
            blind.finish(new Usage(Outcome.COMPLETED, 3, 2));
        }
        assertEquals(1, BudgetLog.load(profile).receipts().size());
    }

    @ParameterizedTest
    @CsvSource({"0,true,true", "1,true,true", "2,true,true", "3,true,true", "4,true,true", "7,true,true",
            "5,true,false", "6,true,false", "5,false,true", "6,false,true"})
    void aReviewGrantCannotAuthorizeAnotherStepRoleOrNoSearchVerdict(int step, boolean independent, boolean search)
            throws Exception {
        var room = new StudioBudget(profile, clock);
        var ticket = room.begin(owner, "paper", step, independent, search, "model", initial);
        try (var posts = new StudioToolPosts(ticket, () -> true, review(new AtomicBoolean(true)))) {
            var rejected = assertThrows(Unavailable.class, posts.control(StudioExecution.Mode.DIRECT)::check);
            assertEquals(Delivery.REJECTED, posts.failed(rejected).delivery());
            assertThrows(Unavailable.class, posts::next);
        }
        assertEquals(1, BudgetLog.load(profile).receipts().size());
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void neitherBooleanNorCopiedSchemaCanEnableBlindReviewerTools(boolean legacy) throws Exception {
        var room = new StudioBudget(profile, clock);
        var ticket = room.begin(owner, "paper", 6, true, true, "model", initial);
        var copy = new ResearchTools(review(new AtomicBoolean(true)).definitions(), (name, arguments) -> fail(), true);
        try (var posts = legacy ? new StudioToolPosts(ticket, () -> true, true)
                : new StudioToolPosts(ticket, () -> true, copy)) {
            assertThrows(Unavailable.class, posts.control(StudioExecution.Mode.DIRECT)::check);
            assertThrows(Unavailable.class, () -> posts.beforeTool(2, 1));
            assertThrows(Unavailable.class, posts::next);
        }
        assertEquals(1, BudgetLog.load(profile).receipts().size());
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void revokedReviewGrantStopsEvidenceAndTransportContinuations(boolean reconnect) throws Exception {
        var room = new StudioBudget(profile, clock);
        var ticket = room.begin(owner, "paper", 5, true, true, "model", initial);
        var active = new AtomicBoolean(true);
        try (var posts = new StudioToolPosts(ticket, () -> valid, review(active))) {
            var control = posts.control(StudioExecution.Mode.DIRECT);
            assertTrue(control.check().isPositive());
            if (!reconnect) posts.beforeTool(3, 2);
            active.set(false);
            assertFalse(control.valid().getAsBoolean());
            var stop = reconnect ? assertThrows(Unavailable.class, () -> posts.reconnect(true))
                    : assertThrows(Unavailable.class, posts::next);
            assertEquals(Delivery.ACCEPTED, posts.failed(stop).delivery());
            active.set(true);
            assertThrows(Unavailable.class, posts::next);
            assertThrows(Unavailable.class, () -> posts.reconnect(true));
        }
        var rows = BudgetLog.load(profile).receipts();
        assertEquals(1, rows.size());
        assertEquals(reconnect ? Outcome.FAILED : Outcome.COMPLETED, rows.getFirst().usage().outcome());
    }

    @Test void reconnectsAndToolResultsShareOneLedgerButNeverATicket() throws Exception {
        var budget = new StudioBudget(profile, clock);
        budget.save("paper", budget.template("paper").replace("全室同时请求=不限", "全室同时请求=1")
                .replace("本篇活跃分钟=不限", "本篇活跃分钟=5"));
        try (var posts = start(budget)) {
            var control = posts.control(StudioExecution.Mode.DIRECT);
            minute = 1;
            var second = control.posts().reconnect(true);
            assertEquals(Duration.ofMinutes(4), control.check());
            minute = 2;
            posts.beforeTool(12, 4);
            assertThrows(Unavailable.class, () -> posts.reconnect(false));
            minute = 12;
            var third = posts.next();
            minute = 13;
            var fourth = posts.reconnect(false);
            assertEquals(Duration.ofMinutes(2), control.check());
            assertEquals(2, posts.reconnects());
            assertTrue(budget.summary(null).contains("同时 1/1"));
            minute = 14;
            posts.finish(new Usage(Outcome.COMPLETED, 5, 3));
            assertThrows(Unavailable.class, () -> posts.reconnect(true));
            var rows = BudgetLog.load(profile).receipts();
            var ids = List.of(initial, second, third, fourth);
            assertEquals(4, ids.stream().distinct().count());
            assertEquals(ids.stream().map(id -> BudgetLog.request(owner, "paper", 4, false, "model", id)).toList(),
                    rows.stream().map(r -> r.request()).toList());
            assertEquals(List.of(new Usage(Outcome.FAILED, -1, -1), new Usage(Outcome.COMPLETED, 12, 4),
                            new Usage(Outcome.UNKNOWN, -1, -1), new Usage(Outcome.COMPLETED, 5, 3)),
                    rows.stream().map(r -> r.usage()).toList());
        }
        var reopened = new StudioBudget(profile, clock);
        assertTrue(reopened.summary("paper").contains("活跃 240 秒"));
        assertTrue(reopened.summary(null).contains("同时 0/1"));
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void revocationAfterAnInterruptionCannotRefundOrRepeatThePost(boolean accepted) throws Exception {
        try (var posts = start(new StudioBudget(profile, clock))) {
            valid = false;
            var stopped = assertThrows(Unavailable.class, () -> posts.reconnect(accepted));
            valid = true;
            assertThrows(Unavailable.class, () -> posts.reconnect(accepted));
            assertEquals(0, posts.reconnects());
            assertEquals(accepted ? Delivery.ACCEPTED : Delivery.UNKNOWN, posts.failed(stopped).delivery());
        }
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(1, receipts.size());
        assertEquals(accepted ? Outcome.FAILED : Outcome.UNKNOWN, receipts.getFirst().usage().outcome());
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void rejectedRetryHasItsOwnOutcomeAndCannotRefundTheInterruptedPost(boolean accepted) throws Exception {
        try (var posts = start(new StudioBudget(profile, clock))) {
            posts.reconnect(accepted);
            var stopped = posts.failed(new Unavailable(Delivery.REJECTED));
            assertEquals(accepted ? Delivery.ACCEPTED : Delivery.UNKNOWN, stopped.delivery());
        }
        assertEquals(List.of(accepted ? Outcome.FAILED : Outcome.UNKNOWN, Outcome.REJECTED),
                BudgetLog.load(profile).receipts().stream().map(r -> r.usage().outcome()).toList());
    }

    @Test void codexDoesNotReceiveAPostOrToolReservationCallback() throws Exception {
        try (var posts = start(new StudioBudget(profile, clock))) {
            var control = posts.control(StudioExecution.Mode.CODEX);
            assertNull(control.posts());
            assertTrue(control.check().isPositive());
            posts.finish(new Usage(Outcome.COMPLETED, 1, 2));
        }
        assertEquals(1, BudgetLog.load(profile).receipts().size());
    }

    @Test void approvingToolResultsAloneCannotAuthorizeAReconnect() {
        var toolsOnly = new ResearchProvider.Posts() {
            @Override public void beforeTool(long inputTokens, long outputTokens) { fail(); }
            @Override public UUID next() { return fail(); }
        };
        assertThrows(IOException.class, () -> toolsOnly.reconnect(true));
        assertThrows(IOException.class, () -> toolsOnly.reconnect(false));
    }

    @ParameterizedTest @ValueSource(strings = {"全室累计请求", "本篇累计请求", "全室活跃分钟", "本篇活跃分钟"})
    void insufficientBudgetNeverTurnsUnconfirmedDeliveryIntoARefund(String field) throws Exception {
        var room = new StudioBudget(profile, clock);
        room.save("paper", room.template("paper").replace(field + "=不限", field + "=1"));
        try (var posts = start(room)) {
            minute = 1;
            var denied = assertThrows(Unavailable.class, () -> posts.reconnect(false));
            assertEquals(Delivery.UNKNOWN, posts.failed(denied).delivery());
            assertEquals(0, posts.reconnects());
        }
        var rows = BudgetLog.load(profile).receipts();
        assertEquals(1, rows.size());
        assertEquals(Outcome.UNKNOWN, rows.getFirst().usage().outcome());
        assertTrue(room.summary(null).contains("同时 0/"));
    }

    @Test void threePostsHaveSeparateDurableReceiptsAndExcludeLocalToolTime() throws Exception {
        var room = new StudioBudget(profile, clock);
        room.save("paper", room.template("paper").replace("全室同时请求=不限", "全室同时请求=1")
                .replace("本篇活跃分钟=不限", "本篇活跃分钟=6"));
        try (var posts = start(room)) {
            var control = posts.control(StudioExecution.Mode.DIRECT);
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
