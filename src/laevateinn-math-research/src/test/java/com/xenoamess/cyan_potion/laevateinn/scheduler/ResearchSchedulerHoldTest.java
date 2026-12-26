package com.xenoamess.cyan_potion.laevateinn.scheduler;

import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Loading a real rule snapshot and accepting a request are two distinct pause points. */
class ResearchSchedulerHoldTest {
    private final AtomicReference<ResearchRun> state = new AtomicReference<>(ResearchRun.start("p", 1, 2));
    private final ResearchScheduler.Checkpoints store = (id, edit) -> state.updateAndGet(edit);
    private final ResearchInstructions instructions = new ResearchInstructions(new RuleLoader(Path.of("math_research_public")));
    private final ResearchInstructions.Paper paper = new ResearchInstructions.Paper("p", "draft", "Trees",
            "Which paths intersect?", "Synthetic example", "");

    private static ResearchRun await(CompletionStage<ResearchRun> job) throws Exception {
        return job.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    @Test void restoringAStoppedPaperDuringPreparationDoesNotSendWithoutScheduling() throws Exception {
        var preparing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var sends = new AtomicInteger();
        var planner = instructions.planner(ready -> {
            preparing.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS));
            return paper;
        }, (reserved, round) -> {
            sends.incrementAndGet();
            return ResearchScheduler.Result.unknown();
        });
        try (var queue = new ResearchScheduler(store, 1, planner)) {
            var first = queue.schedule("p");
            assertTrue(preparing.await(5, TimeUnit.SECONDS));
            queue.change("p", ResearchRun::stop);
            var restored = queue.change("p", ResearchRun::resume);
            release.countDown();
            assertEquals(restored, await(first));
            assertEquals(0, sends.get());
            assertEquals(1, await(queue.schedule("p")).pending().number());
            assertEquals(1, sends.get());
        } finally {
            release.countDown();
        }
    }

    @Test void anotherWindowCanPauseContinuationsWithoutLosingTheOutstandingResult() throws Exception {
        checkInFlight(false, false);
    }

    @Test void schedulingExplicitlyAfterResumeStillAuthorizesOneContinuation() throws Exception {
        checkInFlight(true, false);
    }

    @Test void pausingInAWindowWithAQueuedDuplicateWithdrawsBothRequests() throws Exception {
        checkInFlight(false, true);
    }

    private void checkInFlight(boolean reschedule, boolean duplicate) throws Exception {
        var accepted = new CountDownLatch(1);
        var occupied = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var blocker = new AtomicReference<>(ResearchRun.start("b", 1, 1));
        ResearchScheduler.Checkpoints shared = (id, edit) -> ("b".equals(id) ? blocker : state).updateAndGet(edit);
        var sends = new AtomicInteger();
        var planner = instructions.planner(ready -> paper, (reserved, round) -> {
            sends.incrementAndGet();
            accepted.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS));
            return ResearchScheduler.Result.reply(StepReport.unverified(round.revision(), "仍待核实"));
        });
        try (var queue = new ResearchScheduler(shared, 1, planner);
             var other = new ResearchScheduler(shared, 1, ready ->
                     new ResearchScheduler.Prepared("draft", "rules", (reserved, round) -> {
                         assertEquals("b", reserved.id());
                         occupied.countDown();
                         assertTrue(release.await(10, TimeUnit.SECONDS));
                         return ResearchScheduler.Result.unknown();
                     }))) {
            var first = queue.schedule("p");
            assertTrue(accepted.await(10, TimeUnit.SECONDS));
            if (duplicate) {
                other.schedule("b");
                assertTrue(occupied.await(10, TimeUnit.SECONDS));
            }
            var waiting = duplicate ? other.schedule("p") : null;
            var paused = other.change("p", ResearchRun::pause);
            if (waiting != null) assertEquals(paused, await(waiting));
            other.change("p", ResearchRun::resume);
            var joined = reschedule ? queue.schedule("p") : first;
            release.countDown();
            var settled = await(first);
            assertEquals(settled, await(joined));
            assertEquals(settled, state.get());
            assertEquals(reschedule ? 2 : 1, settled.used());
            assertEquals(settled.used(), sends.get());
            assertEquals(reschedule ? ResearchRun.Status.LIMIT : ResearchRun.Status.READY, settled.status());
        } finally {
            release.countDown();
        }
    }
}
