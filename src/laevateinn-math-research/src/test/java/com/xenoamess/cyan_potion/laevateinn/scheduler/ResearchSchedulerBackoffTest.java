package com.xenoamess.cyan_potion.laevateinn.scheduler;

import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler.Prepared;
import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler.Result;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResearchSchedulerBackoffTest {
    private final ConcurrentHashMap<String, ResearchRun> papers = new ConcurrentHashMap<>();
    private final ResearchScheduler.Checkpoints store = (id, change) ->
            papers.compute(id, (key, run) -> change.apply(run == null ? ResearchRun.start(key, 6, 2) : run));

    private static ResearchRun await(CompletionStage<ResearchRun> stage) throws Exception {
        return stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static Result incomplete() {
        return Result.reply(StepReport.unverified("draft", "仍待核对"));
    }

    private final AtomicInteger sends = new AtomicInteger();

    private ResearchScheduler scheduler(long delay) {
        return new ResearchScheduler(store, 1, ready -> new Prepared("draft", "rules", (run, text) -> {
            sends.incrementAndGet();
            return run.id().equals("A") ? incomplete() : Result.rejected("等待账号恢复");
        }), ready -> delay);
    }

    private static void deferred(ResearchScheduler engine) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while ((!engine.waitingToRetry("A") || engine.running() > 0) && System.nanoTime() < deadline)
            Thread.sleep(5);
        assertTrue(engine.waitingToRetry("A"));
        assertEquals(0, engine.running());
    }

    @Test void newInstructionsWakeOnlyThisPaperAndDoNotReserveARequestWhileWaiting() throws Exception {
        try (var engine = scheduler(600)) {
            var a = engine.schedule("A");
            deferred(engine);
            assertEquals(Status.READY, papers.get("A").status());
            assertEquals(Status.BLOCKED, await(engine.schedule("B")).status());
            assertEquals(2, sends.get());
            engine.change("A", run -> run.instruct("msg", "试一下另一种方法"));
            var result = await(a);
            assertEquals(Status.LIMIT, result.status());
            assertEquals(1, result.instructions().size());
            assertEquals(3, sends.get());
        }
    }

    @Test void timerRechecksThePaperAndRunsOnce() throws Exception {
        try (var engine = scheduler(1)) {
            var a = engine.schedule("A");
            deferred(engine);
            assertEquals(Status.LIMIT, await(a).status());
            assertFalse(engine.waitingToRetry("A"));
            assertEquals(2, sends.get());
        }
    }

    @Test void pauseAndCloseReleaseTimersWithoutSpendingOrHoldingTheWorkspace() throws Exception {
        try (var engine = scheduler(600)) {
            var a = engine.schedule("A");
            deferred(engine);
            engine.change("A", ResearchRun::pause);
            assertEquals(Status.PAUSED, await(a).status());
            assertFalse(engine.waitingToRetry("A"));
        }
        papers.clear();
        CompletionStage<ResearchRun> pending;
        try (var engine = scheduler(600)) {
            pending = engine.schedule("A");
            deferred(engine);
        }
        assertEquals(Status.READY, await(pending).status());
        assertEquals(2, sends.get());
        try (var reopened = scheduler(0)) {
            assertEquals(Status.LIMIT, await(reopened.schedule("A")).status());
            assertEquals(3, sends.get());
        }
    }
}
