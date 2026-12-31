package com.xenoamess.cyan_potion.laevateinn.budget;

import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Denied;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Limits;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Owner;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Permit;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Reason;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Request;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Scope;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class ResearchBudgetTest {
    private static final Owner A = new Owner(new UUID(0, 1), "lab");
    private static final Owner B = new Owner(new UUID(0, 2), "lab");
    private static final Owner C = new Owner(new UUID(0, 3), "personal");
    private static final Scope PAPER = Scope.paper("paper");
    private static final Limits ROOM = limits(20, 100, 80);
    private static final Usage DONE = new Usage(Outcome.COMPLETED, 100, 40);
    private final TestClock clock = new TestClock();
    private final ResearchBudget budget = new ResearchBudget(ROOM, List.of(), clock);

    private static class TestClock extends Clock {
        int minute;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        @Override public Instant instant() { return Instant.EPOCH.plus(Duration.ofMinutes(minute)); }
    }

    private static Limits limits(int parallel, int requests, int minutes) {
        return new Limits(parallel, requests, Duration.ofMinutes(minutes));
    }

    private static Request request(Owner owner, String paper, int id) {
        return new Request(owner, paper, "task", "request-" + id, 4, "reviewer", "chosen");
    }

    private static void denied(ResearchBudget budget, Request request, Reason reason, Scope scope) {
        Denied failure = assertThrows(Denied.class, () -> budget.begin(request));
        assertEquals(reason, failure.reason());
        assertEquals(scope, failure.scope());
    }

    @Test
    void aPreviewChecksOneSendWithoutReservingItOrConflatingScopes() throws Exception {
        budget.bind("paper", A);
        budget.limit(PAPER, limits(1, 1, 2));
        assertTrue(budget.available(PAPER));
        assertTrue(budget.available(PAPER));
        var first = budget.begin(request(A, "paper", 1));
        assertFalse(budget.available(PAPER));
        budget.limit(PAPER, limits(1, 2, 2));
        assertFalse(budget.available(PAPER));
        budget.limitConcurrency(PAPER, 2);
        assertTrue(budget.available(PAPER));
        clock.minute = 2;
        assertFalse(budget.available(PAPER));
        first.finish(DONE);
        assertFalse(budget.available(PAPER));
        assertTrue(budget.available(Scope.ROOM));
        assertTrue(budget.available(Scope.paper("other")));
        budget.limit(PAPER, limits(1, 1, 3));
        assertFalse(budget.available(PAPER));
        budget.limit(PAPER, limits(1, 2, 3));
        assertTrue(budget.available(PAPER));
        assertEquals(1, budget.checkpoint().size());
    }

    @Test
    void activeTimeUnionsParallelRequestsAndSkipsIdleTime() throws Exception {
        budget.bind("paper", A);
        budget.limit(PAPER, limits(3, 10, 14));
        Permit first = budget.begin(request(A, "paper", 1));
        clock.minute = 4;
        Permit second = budget.begin(request(A, "paper", 2));
        assertEquals(Duration.ofMinutes(10), second.remaining());
        clock.minute = 10;
        assertTrue(first.finish(DONE));
        assertEquals(Duration.ZERO, first.remaining());
        clock.minute = 14;
        assertEquals(Duration.ZERO, second.remaining());
        denied(budget, request(A, "paper", 3), Reason.TIME, PAPER);
        second.finish(new Usage(Outcome.FAILED, 10, -1));
        clock.minute = 90;
        var summary = budget.summary(PAPER);
        assertEquals(Duration.ofMinutes(14), summary.activeTime());
        assertEquals(2, summary.requests());
        assertEquals(1, summary.failed());
        assertEquals(110, summary.inputTokens());
        assertEquals(40, summary.outputTokens());
        assertEquals(0, summary.missingInputs());
        assertEquals(1, summary.missingOutputs());
        var restored = new ResearchBudget(ROOM, budget.checkpoint().reversed(), clock);
        assertEquals(summary, restored.summary(PAPER));
    }

    @Test
    void tighterLimitsBlockDispatchButLeaveRunningWorkersIntact() throws Exception {
        budget.bind("paper", A);
        budget.bind("another", B);
        Permit current = budget.begin(request(A, "paper", 1));
        budget.limit(Scope.ROOM, limits(1, 20, 30));
        budget.limit(Scope.workspace("lab"), limits(2, 4, 5));
        budget.limit(Scope.registration(A.registration()), limits(1, 1, 4));
        clock.minute = 2;
        assertEquals(Duration.ofMinutes(2), current.remaining());
        denied(budget, request(B, "another", 2), Reason.CONCURRENCY, Scope.ROOM);
        budget.limit(Scope.ROOM, ROOM);
        // Settling the outstanding send will not replenish this registration's request budget.
        denied(budget, request(A, "paper", 2), Reason.REQUESTS, Scope.registration(A.registration()));
        assertTrue(current.finish(DONE));
        denied(budget, request(A, "paper", 2), Reason.REQUESTS, Scope.registration(A.registration()));
        Permit next = budget.begin(request(B, "another", 2));
        assertEquals(Duration.ofMinutes(3), next.remaining());
        clock.minute = 5;
        next.finish(DONE);
        denied(budget, request(B, "another", 3), Reason.TIME, Scope.workspace("lab"));
        assertEquals(2, budget.summary(Scope.ROOM).requests());
    }

    @Test
    void resizingBelowOccupancyAndBackPreservesPermitsAndOtherCeilings() throws Exception {
        budget.bind("paper", A);
        budget.limit(PAPER, limits(3, 4, 10));
        var first = budget.begin(request(A, "paper", 1));
        var second = budget.begin(request(A, "paper", 2));
        var third = budget.begin(request(A, "paper", 3));
        clock.minute = 4;
        budget.limitConcurrency(PAPER, 1);
        assertEquals(3, budget.summary(PAPER).concurrent());
        assertEquals(Duration.ofMinutes(6), first.remaining());
        var next = request(A, "paper", 4);
        denied(budget, next, Reason.CONCURRENCY, PAPER);
        concurrently(30, i -> () -> {
            if (i % 3 == 0) first.close();
            else if (i % 3 == 1) first.finish(DONE);
            else denied(budget, next, Reason.CONCURRENCY, PAPER);
            return null;
        });
        assertEquals(2, budget.summary(PAPER).concurrent());
        assertEquals(100, budget.summary(PAPER).inputTokens());
        budget.limitConcurrency(PAPER, 2);
        denied(budget, next, Reason.CONCURRENCY, PAPER);
        assertThrows(IllegalArgumentException.class, () -> budget.limitConcurrency(PAPER, -1));
        budget.limitConcurrency(PAPER, 3);
        var fourth = budget.begin(next);
        first.close();
        assertFalse(first.finish(DONE));
        assertEquals(3, budget.summary(PAPER).concurrent());
        clock.minute = 6;
        assertEquals(Duration.ofMinutes(4), fourth.remaining());
        second.close();
        denied(budget, request(A, "paper", 5), Reason.REQUESTS, PAPER);
        third.close();
        fourth.close();
        assertEquals(0, budget.summary(PAPER).concurrent());
        assertEquals(Duration.ofMinutes(6), budget.summary(PAPER).activeTime());
    }

    @Test
    void attachingWorkspaceCeilingCountsActiveRegistrationsAndDoesNotPinRoomTime() throws Exception {
        budget.bind("paper", A);
        budget.bind("another", B);
        var lab = Scope.workspace("lab");
        var first = budget.begin(request(A, "paper", 1));
        var second = budget.begin(request(B, "another", 2));
        budget.limitConcurrency(lab, 1);
        var next = request(A, "paper", 3);
        denied(budget, next, Reason.CONCURRENCY, lab);
        first.close();
        denied(budget, next, Reason.CONCURRENCY, lab);
        budget.limit(Scope.ROOM, limits(4, 100, 90));
        assertEquals(Duration.ofMinutes(90), second.remaining());
        second.close();
        assertTrue(budget.begin(next).finish(DONE));
        assertEquals(3, budget.summary(lab).requests());
    }

    @Test
    void overlappingAccountsShareWorkspaceLimitsAcrossRestart() throws Exception {
        var lab = Scope.workspace("lab");
        budget.limit(lab, limits(2, 3, 20));
        budget.bind("paper", A);
        budget.bind("review", B);
        var first = budget.begin(request(A, "paper", 1));
        clock.minute = 2;
        var nested = budget.begin(request(B, "review", 2));
        denied(budget, request(B, "review", 3), Reason.CONCURRENCY, lab);
        clock.minute = 3;
        nested.finish(DONE);
        clock.minute = 5;
        first.finish(DONE);
        clock.minute = 30;
        var third = budget.begin(request(B, "review", 3));
        clock.minute = 32;
        third.finish(DONE);

        var restored = new ResearchBudget(ROOM, budget.checkpoint(), clock);
        restored.bind("paper", A);
        restored.limit(lab, limits(2, 3, 20));
        assertEquals(Duration.ofMinutes(7), restored.summary(lab).activeTime());
        assertEquals(budget.summary(lab), restored.summary(lab));
        denied(restored, request(A, "paper", 4), Reason.REQUESTS, lab);
    }

    @Test
    void noAutomaticOwnerChangeAtLimitAndMigrationKeepsPaperUsage() throws Exception {
        Request original = request(A, "paper", 1);
        denied(budget, original, Reason.OWNER, PAPER);
        budget.bind("paper", A);
        budget.limit(PAPER, limits(3, 1, 10));
        Permit open = budget.begin(original);
        assertThrows(IllegalStateException.class, () -> budget.bind("paper", B));
        open.finish(new Usage(Outcome.REJECTED, -1, -1));
        denied(budget, request(B, "paper", 2), Reason.OWNER, PAPER);
        denied(budget, request(A, "paper", 2), Reason.REQUESTS, PAPER);
        budget.bind("paper", B);
        denied(budget, request(B, "paper", 2), Reason.REQUESTS, PAPER);
        budget.limit(PAPER, limits(3, 2, 10));
        assertTrue(budget.begin(request(B, "paper", 1)).finish(DONE));
        assertEquals(1, budget.summary(Scope.registration(A.registration())).failed());
        assertEquals(1, budget.summary(Scope.registration(B.registration())).requests());
        assertEquals(2, budget.summary(PAPER).requests());
    }

    @Test
    void checkpointRetainsUnresolvedIdsButNoSlotOrDowntime() throws Exception {
        Request first = request(A, "paper", 1);
        budget.bind("paper", A);
        var open = budget.begin(first);
        clock.minute = 4;
        var checkpoint = budget.checkpoint();
        assertEquals(1, budget.summary(PAPER).concurrent());
        open.close();
        clock.minute = 30;
        var restored = new ResearchBudget(ROOM, List.of(checkpoint.getFirst(), checkpoint.getFirst()), clock);
        restored.bind("paper", A);
        denied(restored, first, Reason.DUPLICATE, Scope.registration(A.registration()));
        assertEquals(0, restored.summary(PAPER).concurrent());
        assertEquals(1, restored.summary(PAPER).unresolved());
        assertEquals(Duration.ofMinutes(4), restored.summary(PAPER).activeTime());
        assertFalse(restored.settle(request(A, "other", 1), DONE));
        assertTrue(restored.settle(first, DONE));
        assertFalse(restored.settle(first, DONE));
        assertEquals(0, restored.summary(PAPER).unresolved());
        assertEquals(100, restored.summary(PAPER).inputTokens());
        assertEquals(1, restored.summary(PAPER).requests());
    }

    @Test
    void aClockResetAcrossRestartDoesNotGiveTheActiveWorkerFreeTime() throws Exception {
        budget.bind("paper", A);
        clock.minute = 60;
        var first = budget.begin(request(A, "paper", 1));
        clock.minute = 64;
        first.finish(DONE);
        var checkpoint = budget.checkpoint();
        clock.minute = 0; // Clock corrected while the application was closed.
        var restored = new ResearchBudget(ROOM, checkpoint, clock);
        restored.bind("paper", A);
        restored.limit(PAPER, limits(3, 10, 8));
        clock.minute = 10; // Idle time before work resumes.
        var second = restored.begin(request(A, "paper", 2));
        assertEquals(Duration.ofMinutes(4), second.remaining());
        clock.minute = 12;
        assertEquals(Duration.ofMinutes(2), second.remaining());
        var third = restored.begin(request(A, "paper", 3));
        clock.minute = 13;
        second.close();
        clock.minute = 14;
        assertEquals(Duration.ZERO, third.remaining());
        third.finish(DONE);
        var summary = restored.summary(PAPER);
        assertEquals(Duration.ofMinutes(8), summary.activeTime());
        assertEquals(1, summary.unresolved());
        denied(restored, request(A, "paper", 4), Reason.TIME, PAPER);
        assertEquals(summary, new ResearchBudget(ROOM, restored.checkpoint(), clock).summary(PAPER));
    }

    @Test
    void concurrentPapersShareWorkspaceWithoutChargingOtherRegistrations() throws Exception {
        budget.limit(Scope.workspace("lab"), limits(3, 10, 5));
        budget.limit(Scope.registration(A.registration()), limits(1, 10, 5));
        budget.limit(Scope.registration(B.registration()), limits(2, 10, 5));
        budget.limit(Scope.registration(C.registration()), limits(2, 10, 5));
        for (int i = 0; i < 60; i++) {
            budget.bind("p" + i, List.of(A, B, C).get(i % 3));
        }
        List<Permit> permits = concurrently(60, i -> () -> {
            try {
                return budget.begin(request(List.of(A, B, C).get(i % 3), "p" + i, i));
            } catch (Denied full) {
                assertEquals(Reason.CONCURRENCY, full.reason());
                return null;
            }
        });
        assertEquals(3, budget.summary(Scope.workspace("lab")).concurrent());
        assertEquals(2, budget.summary(Scope.workspace("personal")).concurrent());
        assertEquals(1, budget.summary(Scope.registration(A.registration())).requests());
        assertEquals(5, budget.summary(Scope.ROOM).requests());
        permits.forEach(Permit::close);
        assertEquals(0, budget.summary(Scope.ROOM).concurrent());
        assertEquals(5, budget.summary(Scope.ROOM).unresolved());
    }

    @Test
    void simultaneousDuplicateDispatchAndReceiptsCountOnce() throws Exception {
        budget.bind("paper", A);
        Request same = request(A, "paper", 1);
        List<Permit> permits = concurrently(32, i -> () -> {
            try {
                return budget.begin(same);
            } catch (Denied duplicate) {
                assertEquals(Reason.DUPLICATE, duplicate.reason());
                return null;
            }
        });
        assertEquals(1, permits.size());
        List<Boolean> recorded = concurrently(32, i -> () -> permits.getFirst().finish(DONE));
        assertEquals(1, recorded.stream().filter(Boolean::booleanValue).count());
        permits.getFirst().close();
        assertEquals(1, budget.checkpoint().size());
        assertEquals(100, budget.summary(Scope.ROOM).inputTokens());
        assertEquals(0, budget.summary(Scope.ROOM).concurrent());
    }

    @Test
    void partialUsageCanOnlyFillGapsOnTheOriginalReceipt() throws Exception {
        budget.bind("paper", A);
        Request original = request(A, "paper", 1);
        budget.begin(original).finish(new Usage(Outcome.UNKNOWN, 11, -1));
        var restored = new ResearchBudget(ROOM, budget.checkpoint(), clock);
        assertFalse(restored.settle(request(B, "paper", 1), DONE));
        assertFalse(restored.settle(request(A, "unrelated", 1), DONE));
        assertTrue(restored.settle(original, new Usage(Outcome.COMPLETED, -1, -1)));
        assertEquals(11, restored.summary(PAPER).inputTokens());
        assertEquals(0, restored.summary(PAPER).unresolved());
        assertEquals(1, restored.summary(PAPER).missingOutputs());
        assertFalse(restored.settle(original, new Usage(Outcome.FAILED, 11, 3)));
        assertFalse(restored.settle(original, new Usage(Outcome.COMPLETED, 12, 3)));
        var reports = concurrently(20, i -> () ->
                restored.settle(original, new Usage(Outcome.COMPLETED, -1, 3)));
        assertEquals(1, reports.stream().filter(Boolean::booleanValue).count());
        assertEquals(1, restored.summary(PAPER).requests());
        assertEquals(0, restored.summary(PAPER).missingOutputs());
        assertEquals(new Usage(Outcome.COMPLETED, 11, 3), restored.checkpoint().getFirst().usage());
    }

    @Test
    void duplicateKeysArePerRegistrationAndNeverReleaseAnotherPapersSlot() throws Exception {
        budget.bind("paper", A);
        budget.bind("review", A);
        budget.bind("other", B);
        Request original = request(A, "paper", 1);
        Request collision = request(A, "review", 1);
        Request independent = request(B, "other", 1);
        var permits = concurrently(30, i -> () -> {
            try {
                return budget.begin(i % 2 == 0 ? original : independent);
            } catch (Denied duplicate) {
                assertEquals(Reason.DUPLICATE, duplicate.reason());
                return null;
            }
        });
        assertEquals(2, permits.size());
        denied(budget, collision, Reason.DUPLICATE, Scope.registration(A.registration()));
        assertFalse(budget.settle(collision, DONE));
        assertTrue(budget.settle(independent, DONE));
        assertEquals(1, budget.summary(PAPER).concurrent());
        assertEquals(0, budget.summary(PAPER).inputTokens());
        assertEquals(100, budget.summary(Scope.paper("other")).inputTokens());
        permits.forEach(Permit::close);
        denied(budget, collision, Reason.DUPLICATE, Scope.registration(A.registration()));
        assertEquals(2, budget.summary(Scope.workspace("lab")).requests());
        assertEquals(0, budget.summary(Scope.paper("review")).requests());
    }

    @Test
    void pausingWhileRoundsSettleNeverRestoresCapacityOrResetsLocalTotals() throws Exception {
        Scope registration = Scope.registration(A.registration());
        budget.limit(registration, limits(3, 5, 60));
        budget.bind("paper", A);
        budget.bind("other", B);
        var first = budget.begin(request(A, "paper", 1));
        var second = budget.begin(request(A, "paper", 2));
        var missing = new Usage(Outcome.COMPLETED, -1, -1);
        first.finish(missing);
        // Absent service counts alone do not signal a subscription stop.
        var third = budget.begin(request(A, "paper", 3));
        budget.limit(registration, limits(0, 5, 60));
        concurrently(60, i -> () -> {
            if (i % 3 == 0) second.close();
            else if (i % 3 == 1) third.finish(missing);
            else denied(budget, request(A, "paper", 10 + i), Reason.CONCURRENCY, registration);
            return null;
        });
        assertEquals(0, budget.summary(registration).concurrent());
        assertEquals(3, budget.summary(registration).requests());
        assertEquals(3, budget.summary(registration).missingInputs());
        assertTrue(budget.begin(request(B, "other", 1)).finish(DONE));
        clock.minute += 60 * 24 * 40;
        // An account window change cannot lift a local pause or refund requests.
        denied(budget, request(A, "paper", 4), Reason.CONCURRENCY, registration);
        budget.limit(registration, limits(3, 5, 60));
        var admitted = concurrently(30, i -> () -> {
            try {
                return budget.begin(request(A, "paper", 100 + i));
            } catch (Denied rejected) {
                assertEquals(Reason.REQUESTS, rejected.reason());
                return null;
            }
        });
        assertEquals(2, admitted.size());
        admitted.forEach(Permit::close);
        assertEquals(5, budget.summary(registration).requests());
        assertEquals(6, budget.summary(Scope.ROOM).requests());
    }

    @Test
    void exhaustedRetriesCannotBeMistakenForCapacityWaitAfterAnOvernightPause() throws Exception {
        budget.bind("paper", A);
        budget.bind("other", B);
        budget.limitConcurrency(Scope.ROOM, 1);
        budget.limit(PAPER, limits(1, 2, 5));
        clock.minute = 1438;
        var failed = request(A, "paper", 1);
        budget.begin(failed).finish(new Usage(Outcome.FAILED, 2, -1));
        budget.limitConcurrency(PAPER, 0);
        clock.minute = 1520;
        var retry = request(A, "paper", 2);
        denied(budget, retry, Reason.CONCURRENCY, PAPER);
        budget.limitConcurrency(PAPER, 1);
        var second = budget.begin(retry);
        var next = request(A, "paper", 3);
        denied(budget, next, Reason.REQUESTS, PAPER);
        second.finish(new Usage(Outcome.REJECTED, -1, -1));
        assertFalse(budget.settle(failed, DONE));
        try (var occupied = budget.begin(request(B, "other", 4))) {
            denied(budget, next, Reason.REQUESTS, PAPER);
            assertEquals(2, budget.summary(PAPER).requests());
            assertEquals(2, budget.summary(PAPER).failed());
            assertEquals(Duration.ZERO, budget.summary(PAPER).activeTime());
            assertTrue(occupied.finish(DONE));
        }
        var resumed = new ResearchBudget(ROOM, budget.checkpoint(), clock);
        resumed.bind("paper", A);
        resumed.limit(PAPER, limits(1, 2, 5));
        denied(resumed, next, Reason.REQUESTS, PAPER);
        assertEquals(budget.summary(PAPER), resumed.summary(PAPER));
    }

    @Test
    void expiredWorkspaceTimeOverridesRoomOccupancyBeforeAndAfterFailure() throws Exception {
        budget.bind("paper", A);
        budget.bind("other", B);
        budget.limitConcurrency(Scope.ROOM, 1);
        Scope workspace = Scope.workspace("lab");
        budget.limit(workspace, limits(2, 10, 1));
        var running = budget.begin(request(A, "paper", 1));
        Request retry = request(B, "other", 2);
        denied(budget, retry, Reason.CONCURRENCY, Scope.ROOM);
        clock.minute = 1;
        denied(budget, retry, Reason.TIME, workspace);
        running.finish(new Usage(Outcome.FAILED, -1, 0));
        denied(budget, retry, Reason.TIME, workspace);
        assertEquals(1, budget.summary(workspace).requests());
        assertEquals(0, budget.summary(Scope.paper("other")).requests());
    }

    private static <T> List<T> concurrently(int count, IntFunction<Callable<T>> action) throws Exception {
        var ready = new CountDownLatch(count);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new ArrayList<Future<T>>();
            for (int i = 0; i < count; i++) {
                Callable<T> work = action.apply(i);
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    ready.await();
                    return work.call();
                }));
            }
            var results = new ArrayList<T>();
            for (var future : futures) {
                T value = future.get();
                if (value != null) {
                    results.add(value);
                }
            }
            return results;
        }
    }
}
