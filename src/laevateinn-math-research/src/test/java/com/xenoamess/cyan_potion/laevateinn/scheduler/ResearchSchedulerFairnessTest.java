package com.xenoamess.cyan_potion.laevateinn.scheduler;

import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler.Prepared;
import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler.Result;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResearchSchedulerFairnessTest {
    private final ConcurrentHashMap<String, ResearchRun> papers = new ConcurrentHashMap<>();
    private final ResearchScheduler.Checkpoints store = (id, change) ->
            papers.compute(id, (key, run) -> change.apply(run == null ? ResearchRun.start(key, 6, 2) : run));

    private static ResearchRun await(CompletionStage<ResearchRun> stage) throws Exception {
        return stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static Result incomplete() {
        return Result.reply(StepReport.unverified("draft", "仍待核对"));
    }

    @Test
    void anotherRunnerJoinsALiveReservationWithoutCallingItLostOrHoldingASlot() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CompletableFuture<Void>();
        var sends = new AtomicInteger();
        try (var first = new ResearchScheduler(store, 1, ready -> new Prepared("draft", "rules", (run, text) -> {
            sends.incrementAndGet();
            started.countDown();
            release.join();
            return Result.interrupted("收到受理确认后断线");
        })); var other = new ResearchScheduler(store, 1, ready -> new Prepared("draft", "rules", (run, text) -> {
            assertEquals("B", run.id());
            return Result.rejected("等待授权");
        }))) {
            var owner = first.schedule("A");
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var duplicate = other.schedule("A");
            var independent = other.schedule("B");
            assertEquals(Status.BLOCKED, await(independent).status());
            assertEquals(Status.PENDING, papers.get("A").status());
            assertFalse(duplicate.toCompletableFuture().isDone());
            other.change("A", ResearchRun::stop);
            release.complete(null);
            var settled = await(owner);
            assertEquals(settled, await(duplicate));
            assertEquals(Status.STOPPED, settled.status());
            assertEquals(Status.BLOCKED, settled.phase());
            assertEquals(1, settled.total());
            assertEquals(1, sends.get());
        } finally {
            release.complete(null);
        }
    }

    @Test
    void anInterruptedTransportCanStillPersistItsUncertainReceipt() throws Exception {
        ResearchScheduler.Checkpoints interruptible = (id, transition) -> {
            if (Thread.currentThread().isInterrupted()) throw new IOException("检查点写入已被中断");
            return store.update(id, transition);
        };
        var calls = new AtomicInteger();
        try (var queue = new ResearchScheduler(interruptible, 1, ready ->
                new Prepared("draft", "rules", (run, text) -> {
                    calls.incrementAndGet();
                    Thread.currentThread().interrupt();
                    throw new InterruptedException("无法确认受理");
                }))) {
            var unknown = await(queue.schedule("A"));
            assertEquals(Status.UNKNOWN, unknown.status());
            assertEquals(unknown, await(queue.schedule("A")));
            assertEquals(1, calls.get());
            assertEquals(0, unknown.total());
            var late = StepReport.unverified("draft", "收到迟到的完整回执");
            String id = unknown.pending().id();
            var once = queue.change("A", run -> run.finish(id, late));
            assertEquals(once, queue.change("A", run -> run.finish(id, late)));
            assertEquals(1, once.used());
        }
    }

    @Test
    void completionListenerCannotStarveAnotherPaperOnTheLastSlot() throws Exception {
        var sending = new CountDownLatch(1);
        var deliver = new CompletableFuture<Void>();
        var inListener = new CountDownLatch(1);
        var release = new CompletableFuture<Void>();
        var next = new CountDownLatch(1);
        try (var queue = new ResearchScheduler(store, 1, ready -> new Prepared("draft", "rules", (run, text) -> {
            if (run.id().equals("A")) {
                sending.countDown();
                deliver.join();
            } else {
                next.countDown();
            }
            return Result.rejected("暂停");
        }))) {
            var first = queue.schedule("A");
            assertTrue(sending.await(5, TimeUnit.SECONDS));
            var listener = first.thenAccept(state -> {
                inListener.countDown();
                release.join();
            });
            deliver.complete(null);
            assertTrue(inListener.await(5, TimeUnit.SECONDS));
            var second = queue.schedule("B");
            assertTrue(next.await(3, TimeUnit.SECONDS));
            release.complete(null);
            listener.toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(Status.BLOCKED, await(second).status());
        } finally {
            deliver.complete(null);
            release.complete(null);
        }
    }

    @Test
    void concurrentDecisionsOnDifferentGroupsDoNotShareOrReplaySlots() throws Exception {
        var ids = List.of("A", "B", "C");
        var active = ConcurrentHashMap.<String>newKeySet();
        var attempts = ConcurrentHashMap.<String>newKeySet();
        try (var queue = new ResearchScheduler(store, 2, ready -> new Prepared("draft", "rules", (run, text) -> {
            assertTrue(active.add(run.id()));
            try {
                assertTrue(attempts.add(run.pending().id()));
                return incomplete();
            } finally {
                active.remove(run.id());
            }
        })); var players = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var id : ids) assertEquals(Status.LIMIT, await(queue.schedule(id)).status());
            for (int group = 2; group <= 8; group++) {
                var start = new CompletableFuture<Void>();
                var results = ids.stream().map(id -> players.submit(() -> {
                    start.join();
                    if (!id.equals("A")) {
                        queue.change(id, ResearchRun::stop);
                        assertEquals(Status.STOPPED, await(queue.schedule(id)).status());
                        assertEquals(Status.LIMIT, queue.change(id, ResearchRun::resume).status());
                    }
                    queue.change(id, ResearchRun::extend);
                    var turn = queue.schedule(id);
                    var duplicate = queue.schedule(id);
                    assertEquals(await(turn), await(duplicate));
                    return await(turn);
                })).toList();
                start.complete(null);
                for (var result : results) {
                    var state = result.get(10, TimeUnit.SECONDS);
                    assertEquals(Status.LIMIT, state.status());
                    assertEquals(group, state.group());
                    assertEquals(group * 2, state.total());
                }
            }
            assertEquals(3 * 8 * 2, attempts.size());
            assertTrue(active.isEmpty());
        }
    }

    @Test
    void preparationFailureFreesThePaperAndNeverCreatesAPhantomRequest() throws Exception {
        var preparations = new AtomicInteger();
        try (var queue = new ResearchScheduler(store, 1, ready -> {
            if (preparations.incrementAndGet() == 1) throw new IOException("缺少规则");
            return new Prepared("draft", "rules", (run, text) -> {
                throw new IllegalStateException("发送后未取得回执");
            });
        })) {
            assertThrows(ExecutionException.class, () -> await(queue.schedule("A")));
            assertEquals(ResearchRun.start("A", 6, 2), papers.get("A"));
            assertEquals(Status.UNKNOWN, await(queue.schedule("A")).status());
            assertEquals(Status.UNKNOWN, await(queue.schedule("B")).status());
            assertEquals(3, preparations.get());
        }
    }
}
