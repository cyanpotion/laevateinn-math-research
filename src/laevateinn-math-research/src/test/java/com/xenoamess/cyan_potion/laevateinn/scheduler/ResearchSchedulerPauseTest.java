package com.xenoamess.cyan_potion.laevateinn.scheduler;

import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler.Prepared;
import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler.Result;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ResearchSchedulerPauseTest {
    private enum Hold { PAUSE, RESUME, OTHER_WINDOW }

    @ParameterizedTest
    @CsvSource({"1,PAUSE", "1,RESUME", "2,PAUSE", "2,RESUME", "1,OTHER_WINDOW"})
    void pauseBeforeTransportReleasesOnlyTheUnsentReservation(int at, Hold action) throws Exception {
        var previous = ResearchRun.start("p", 6).dispatch("edition", "rules", ResearchRun.CallIds.random());
        var ready = previous.finish(previous.pending().id(), StepReport.unverified("edition", "仍须核实原文"));
        assertFalse(ready.gaps().isEmpty());
        var states = new ConcurrentHashMap<String, ResearchRun>();
        states.put("p", ready);
        var reached = new CompletableFuture<ResearchRun>();
        var release = new CompletableFuture<Void>();
        var pendingWrites = new AtomicInteger();
        var sends = new AtomicInteger();
        ResearchScheduler.Checkpoints store = (id, update) -> {
            var snapshot = states.compute(id, (key, current) -> update.apply(current));
            // First the durable reservation, then the transport-boundary read.
            if (snapshot.status() == Status.PENDING && pendingWrites.incrementAndGet() == at) {
                reached.complete(snapshot);
                release.orTimeout(10, TimeUnit.SECONDS).join();
            }
            return snapshot;
        };
        try (var scheduler = new ResearchScheduler(store, 1, run -> new Prepared("edition", "rules",
                ResearchRun.CallIds.random(), (reserved, continuation) -> {
                    sends.incrementAndGet();
                    return Result.unknown();
                }))) {
            var job = scheduler.schedule("p");
            var reservation = reached.get(5, TimeUnit.SECONDS);
            var held = switch (action) {
                case PAUSE -> scheduler.change("p", ResearchRun::pause);
                case RESUME -> {
                    scheduler.change("p", ResearchRun::pause);
                    yield scheduler.change("p", ResearchRun::resume);
                }
                case OTHER_WINDOW -> store.update("p", run -> run.pause().resume());
            };
            release.complete(null);
            var settled = job.toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(0, sends.get());
            assertEquals(settled, states.get("p"));
            assertEquals(held.hold(), settled.hold());
            assertEquals(Status.READY, settled.phase());
            assertNull(settled.pending());
            assertEquals(ready.used(), settled.used());
            assertEquals(ready.total(), settled.total());
            assertEquals(ready.gaps(), settled.gaps());
            var appended = settled.history().subList(held.history().size(), settled.history().size());
            assertEquals(List.of(Action.REJECT, Action.RECOVER), appended.stream().map(ResearchRun.Event::action).toList());
            assertEquals(reservation.pending(), appended.getFirst().attempt());

            assertEquals(Status.READY, scheduler.change("p", ResearchRun::resume).status());
            var fresh = scheduler.schedule("p").toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(1, sends.get());
            assertEquals(Status.UNKNOWN, fresh.status());
            assertEquals(reservation.pending().number(), fresh.pending().number());
            assertNotEquals(reservation.pending().id(), fresh.pending().id());
            assertNotEquals(reservation.pending().calls(), fresh.pending().calls());
        } finally {
            release.complete(null);
        }
    }

    @Test void aPauseCannotClearARealRejectionOrAnUncertainReceipt() {
        var reserved = ResearchRun.start("p", 6).dispatch("edition", "rules", ResearchRun.CallIds.random());
        var paused = reserved.pause();
        String id = reserved.pending().id();
        // A matching diagnostic in a saved receipt is not proof the scheduler withheld the call.
        var rejected = paused.reject(id, "暂停前尚未发出请求");
        assertEquals(Status.BLOCKED, rejected.resume().status());
        assertSame(rejected, rejected.releaseUnsent(reserved, "obsolete"));
        var unknown = paused.uncertain(id);
        assertSame(unknown, unknown.releaseUnsent(reserved, "obsolete"));
        assertEquals(Status.UNKNOWN, unknown.resume().status());
        assertEquals(reserved.pending(), unknown.pending());
        for (var changed : List.of(paused.instruct("new", "改用新假设"), paused.stop().resume())) {
            assertEquals(Status.BLOCKED, changed.releaseUnsent(reserved, "changed").resume().status());
        }
    }
}
