package com.xenoamess.cyan_potion.laevateinn.scheduler;

import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler.Prepared;
import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler.Result;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ResearchSchedulerReauthorizationTest {
    private final ConcurrentHashMap<String, ResearchRun> states = new ConcurrentHashMap<>();
    private final ResearchScheduler.Checkpoints store = (id, edit) -> states.compute(id, (key, state) ->
            edit.apply(state == null ? ResearchRun.start(id, 1) : state));
    private final CountDownLatch preparing = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicInteger oldSends = new AtomicInteger();
    private final AtomicInteger newSends = new AtomicInteger();

    private static ResearchRun await(CompletionStage<ResearchRun> job) throws Exception {
        return job.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private Prepared oldPlan(ResearchRun ready) throws InterruptedException {
        preparing.countDown();
        assertTrue(release.await(15, TimeUnit.SECONDS));
        return new Prepared("draft", "old", (reserved, text) -> {
            oldSends.incrementAndGet();
            return Result.unknown();
        });
    }

    private Prepared newPlan(ResearchRun ready) {
        return new Prepared("draft", "new", (reserved, text) -> {
            if (reserved.id().equals("paper")) newSends.incrementAndGet();
            return Result.unknown();
        });
    }

    enum Decision { RUN, CANCEL, PAUSE, CLOSE }

    @ParameterizedTest
    @EnumSource(Decision.class)
    void freshAuthorizationStaysWithItsWindowAndCanBeWithdrawnDuringPreparation(Decision decision) throws Exception {
        try (var first = new ResearchScheduler(store, 1, this::oldPlan);
             var second = new ResearchScheduler(store, 1, this::newPlan)) {
            var obsolete = first.schedule("paper");
            assertTrue(preparing.await(5, TimeUnit.SECONDS));
            second.change("paper", ResearchRun::pause);
            var resumed = second.change("paper", ResearchRun::resume);
            var approved = second.schedule("paper");
            // Its only worker must process the handoff before the old preparation is released.
            await(second.schedule("other"));
            assertFalse(approved.toCompletableFuture().isDone());
            switch (decision) {
                case RUN -> {
                    release.countDown();
                    var result = await(approved);
                    assertEquals("new", result.pending().rulesVersion());
                    assertEquals(result, await(first.schedule("paper")));
                }
                case CANCEL -> {
                    assertTrue(second.cancelQueued("paper"));
                    var failure = assertThrows(ExecutionException.class, () -> await(approved));
                    assertInstanceOf(CancellationException.class, failure.getCause());
                }
                case PAUSE -> {
                    assertEquals(second.change("paper", ResearchRun::pause), await(approved));
                    resumed = second.change("paper", ResearchRun::resume);
                }
                case CLOSE -> {
                    second.close();
                    assertEquals(resumed, await(approved));
                }
            }
            release.countDown();
            assertEquals(resumed, await(obsolete));
            assertEquals(0, oldSends.get());
            assertEquals(decision == Decision.RUN ? 1 : 0, newSends.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    void unknownReceiptIsSettledOnceBeforeTheNewWindowRechecks() throws Exception {
        try (var first = new ResearchScheduler(store, 1, ready -> new Prepared("draft", "old", (reserved, text) -> {
            oldSends.incrementAndGet();
            preparing.countDown();
            assertTrue(release.await(15, TimeUnit.SECONDS));
            return Result.unknown();
        })); var second = new ResearchScheduler(store, 1, this::newPlan)) {
            var pending = first.schedule("paper");
            assertTrue(preparing.await(5, TimeUnit.SECONDS));
            second.change("paper", ResearchRun::stop);
            var resumed = second.change("paper", ResearchRun::resume);
            var approved = second.schedule("paper");
            await(second.schedule("other"));
            assertEquals(ResearchRun.Status.PENDING, states.get("paper").phase());
            release.countDown();
            var result = await(approved);
            assertEquals(await(pending), result);
            assertEquals(ResearchRun.Status.UNKNOWN, result.status());
            assertEquals(resumed.pending(), result.pending());
            assertEquals(1, oldSends.get());
            assertEquals(0, newSends.get());
        } finally {
            release.countDown();
        }
    }
}
