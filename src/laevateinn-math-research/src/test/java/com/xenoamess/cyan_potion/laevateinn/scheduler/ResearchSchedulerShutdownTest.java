package com.xenoamess.cyan_potion.laevateinn.scheduler;

import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler.Prepared;
import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler.Result;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResearchSchedulerShutdownTest {
    private final ConcurrentHashMap<String, ResearchRun> states = new ConcurrentHashMap<>();
    private final ResearchScheduler.Checkpoints store = (id, transition) -> states.compute(id, (key, state) ->
            transition.apply(state == null ? ResearchRun.start(id, 6) : state));

    private static ResearchRun await(CompletionStage<ResearchRun> stage) throws Exception {
        return stage.toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    void cancellingAWaitingRequestNeverDiscardsAnUnsettledCheckpoint() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pending = ResearchRun.start("B", 6).dispatch("v1", "rules");
        states.put("B", pending);
        try (var scheduler = new ResearchScheduler(store, 1, ready -> new Prepared("v1", "rules", (run, text) -> {
            assertEquals("A", run.id());
            entered.countDown();
            release.await(10, TimeUnit.SECONDS);
            return Result.unknown();
        }))) {
            var active = scheduler.schedule("A");
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var waiting = scheduler.schedule("B");
            var duplicate = scheduler.schedule("B");
            assertFalse(scheduler.cancelQueued("A"));
            assertTrue(scheduler.cancelQueued("B"));
            assertFalse(scheduler.cancelQueued("B"));
            assertInstanceOf(CancellationException.class, assertThrows(ExecutionException.class, () -> await(waiting)).getCause());
            assertInstanceOf(CancellationException.class, assertThrows(ExecutionException.class, () -> await(duplicate)).getCause());
            assertEquals(pending, states.get("B"));
            release.countDown();
            assertEquals(Status.UNKNOWN, await(active).status());
            var restored = await(scheduler.schedule("B"));
            assertEquals(Status.UNKNOWN, restored.status());
            assertEquals(pending.pending(), restored.pending());
            assertEquals(0, restored.used());
        } finally {
            release.countDown();
        }
    }

    @Test
    void shutdownAfterReservationButBeforeTransportLeavesTheSameSlotReadyOnRestart() throws Exception {
        var persisted = new CountDownLatch(1);
        var release = new CompletableFuture<Void>();
        var calls = new AtomicInteger();
        ResearchScheduler.Checkpoints delayed = (id, transition) -> {
            var saved = store.update(id, transition);
            if (saved.phase() == Status.PENDING) {
                persisted.countDown();
                release.orTimeout(10, TimeUnit.SECONDS).join();
            }
            return saved;
        };
        ResearchScheduler.Planner planner = ready -> new Prepared("v1", "rules", (run, text) -> {
            calls.incrementAndGet();
            return Result.unknown();
        });
        var queue = new ResearchScheduler(delayed, 1, planner);
        try (queue) {
            var job = queue.schedule("A");
            assertTrue(persisted.await(5, TimeUnit.SECONDS));
            var original = states.get("A").pending();
            queue.close();
            release.complete(null);
            var saved = await(job);
            assertEquals(Status.READY, saved.status());
            assertEquals(0, saved.used());
            assertEquals(0, calls.get());
            try (var reopened = new ResearchScheduler(store, 1, planner)) {
                var retry = await(reopened.schedule("A"));
                assertEquals(1, calls.get());
                assertEquals(original.number(), retry.pending().number());
                assertFalse(original.id().equals(retry.pending().id()));
            }
        } finally {
            release.complete(null);
        }
    }

    @Test
    void playerChangesAfterReservationButBeforeTransportPreventAnObsoleteSend() throws Exception {
        for (String id : new String[]{"stop", "edit"}) {
            var persisted = new CountDownLatch(1);
            var release = new CompletableFuture<Void>();
            var first = new AtomicBoolean(true);
            var calls = new AtomicInteger();
            ResearchScheduler.Checkpoints delayed = (key, transition) -> {
                var snapshot = store.update(key, transition);
                if (snapshot.phase() == Status.PENDING && first.compareAndSet(true, false)) {
                    persisted.countDown();
                    release.orTimeout(10, TimeUnit.SECONDS).join();
                }
                return snapshot;
            };
            try (var scheduler = new ResearchScheduler(delayed, 1, ready -> new Prepared("v1", "rules", (run, text) -> {
                calls.incrementAndGet();
                return Result.unknown();
            }))) {
                var job = scheduler.schedule(id);
                assertTrue(persisted.await(5, TimeUnit.SECONDS));
                boolean stop = id.equals("stop");
                var edited = scheduler.change(id, run -> stop ? run.stop() : run.instruct("edit", "改用新假设"));
                var reserved = edited.pending().id();
                release.complete(null);
                var result = await(job);
                assertEquals(0, calls.get());
                assertEquals(0, result.used());
                assertEquals(Status.BLOCKED, result.phase());
                assertEquals(stop ? Status.STOPPED : Status.BLOCKED, result.status());
                assertEquals(edited.instructions(), result.instructions());
                assertEquals(result, states.get(id));
                assertEquals(result, await(scheduler.schedule(id)));
                scheduler.change(id, run -> run.resume().recover());
                var retry = await(scheduler.schedule(id));
                assertEquals(1, calls.get());
                assertEquals(Status.UNKNOWN, retry.status());
                assertFalse(reserved.equals(retry.pending().id()));
            } finally {
                release.complete(null);
            }
        }
    }

    @Test
    void queuedStopAndResumeRequireANewSchedule() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        try (var scheduler = new ResearchScheduler(store, 1, ready -> new Prepared("v1", "rules", (run, text) -> {
            calls.incrementAndGet();
            entered.countDown();
            release.await(10, TimeUnit.SECONDS);
            return Result.rejected("未发送");
        }))) {
            scheduler.schedule("A");
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var waiting = scheduler.schedule("B");
            var paused = scheduler.schedule("C");
            assertEquals(scheduler.change("B", ResearchRun::stop), await(waiting));
            assertEquals(scheduler.change("C", ResearchRun::pause), await(paused));
            scheduler.change("B", ResearchRun::resume);
            scheduler.change("C", ResearchRun::resume);
            release.countDown();
            await(scheduler.schedule("D"));
            assertEquals(2, calls.get());
            assertEquals(Status.BLOCKED, await(scheduler.schedule("B")).status());
            assertEquals(3, calls.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    void closeFreesAWaitingContinuationBeforeUnrelatedWorkFinishes() throws Exception {
        var first = new CountDownLatch(1);
        var reply = new CountDownLatch(1);
        var second = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pending = ResearchRun.start("C", 6).dispatch("v1", "rules");
        states.put("C", pending);
        var queue = new ResearchScheduler(store, 1, ready -> new Prepared("v1", "rules", (run, text) -> {
            if ("A".equals(run.id())) {
                first.countDown();
                reply.await(10, TimeUnit.SECONDS);
                return Result.reply(StepReport.unverified("v1", "仍缺证据"));
            }
            second.countDown();
            release.await(10, TimeUnit.SECONDS);
            return Result.unknown();
        }));
        try (queue) {
            var continuation = queue.schedule("A");
            assertTrue(first.await(5, TimeUnit.SECONDS));
            var active = queue.schedule("B");
            reply.countDown();
            assertTrue(second.await(5, TimeUnit.SECONDS));
            var waiting = queue.schedule("C");
            queue.close();
            assertEquals(pending, await(waiting));
            assertEquals(pending, states.get("C"));
            assertEquals(1, await(continuation).used());
            assertFalse(queue.awaitTermination(Duration.ZERO));
            try (var restarted = new ResearchScheduler(store, 1, ready -> new Prepared("v2", "rules", (run, text) -> {
                assertEquals("A", run.id());
                return Result.unknown();
            }))) {
                assertEquals(2, await(restarted.schedule("A")).pending().number());
                assertEquals(Status.UNKNOWN, await(restarted.schedule("C")).status());
            }
            release.countDown();
            assertEquals(Status.UNKNOWN, await(active).status());
            assertTrue(queue.awaitTermination(Duration.ofSeconds(5)));
        } finally {
            reply.countDown();
            release.countDown();
        }
    }
}
