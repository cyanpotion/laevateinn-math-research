package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Limits;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Owner;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Request;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Scope;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler;
import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler.Result;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Test-only wiring between the scheduler and the budget. No production integration or model calls. */
final class SchedulerBudgetFlowTest {
    private static final Owner OWNER = new Owner(new UUID(0, 7), "local");
    private static final Limits ONE_SEND = new Limits(1, 1, Duration.ofMinutes(5));
    private static final StepReport BLOCKED = new StepReport("v1", "Awaiting evidence.", StepReport.Meaning.BLOCKED,
            "", List.of("Check the source"), List.of());

    private static ResearchScheduler scheduler(Notebook book, ResearchBudget budget, ResearchScheduler.Worker mock) {
        return new ResearchScheduler(book, 1, ready -> new ResearchScheduler.Prepared("v1", "rules",
                (run, continuation) -> {
                    var request = new Request(OWNER, run.id(), run.id(), run.pending().id(), run.step(),
                            "writer", "synthetic");
                    try (var permit = budget.begin(request)) {
                        Result reply = mock.send(run, continuation);
                        permit.finish(new Usage(ResearchBudget.Outcome.COMPLETED, 3, 2));
                        return reply;
                    } catch (ResearchBudget.Denied denied) {
                        return Result.rejected(denied.reason().name());
                    }
                }));
    }

    private static ResearchRun await(CompletionStage<ResearchRun> job) throws Exception {
        return job.toCompletableFuture().get(60, TimeUnit.SECONDS);
    }

    @Test void cancellationCostsNothingAndALostReceiptSurvivesRestartWithoutResending(@TempDir Path home)
            throws Exception {
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String a = book.start(book.topics().add("Paths", "Count the edges of a path.").id(), "stable").id();
        String b = book.start(book.topics().add("Trees", "Count the leaves of a star.").id(), "stable").id();
        var budget = new ResearchBudget(ONE_SEND);
        budget.bind(a, OWNER);
        budget.bind(b, OWNER);
        var sent = new CopyOnWriteArrayList<String>();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var queue = scheduler(book, budget, (run, continuation) -> {
            sent.add(run.id());
            started.countDown();
            assertTrue(release.await(60, TimeUnit.SECONDS));
            throw new IOException("Simulated loss of the reply");
        })) {
            var first = queue.schedule(a);
            try {
                assertTrue(started.await(60, TimeUnit.SECONDS));
                var waiting = queue.schedule(b);
                assertTrue(queue.cancelQueued(b));
                assertInstanceOf(CancellationException.class,
                        assertThrows(ExecutionException.class, () -> await(waiting)).getCause());
                assertEquals(0, budget.summary(Scope.paper(b)).requests());
                assertEquals(Status.READY, book.run(b).orElseThrow().status());
            } finally {
                release.countDown();
            }
            assertEquals(Status.UNKNOWN, await(first).status());
            var denied = await(queue.schedule(b));
            assertEquals(Status.BLOCKED, denied.status());
            assertTrue(denied.gaps().contains("REQUESTS"));
            assertEquals(0, denied.used());
        }

        var reopened = new Notebook(home, profile);
        var restored = new ResearchBudget(ONE_SEND, budget.checkpoint(), Clock.systemUTC());
        restored.bind(a, OWNER);
        restored.bind(b, OWNER);
        assertEquals(0, restored.summary(Scope.ROOM).concurrent());
        assertEquals(1, restored.summary(Scope.ROOM).unresolved());
        try (var queue = scheduler(reopened, restored, (run, continuation) -> {
            sent.add(run.id());
            return Result.reply(BLOCKED);
        })) {
            var unresolved = await(queue.schedule(a));
            assertEquals(Status.UNKNOWN, unresolved.status());
            assertEquals(Status.BLOCKED, await(queue.schedule(b)).status());
            assertEquals(List.of(a), sent);
            Request original = restored.checkpoint().getFirst().request();
            assertEquals(unresolved.pending().id(), original.requestId());
            var late = new Usage(ResearchBudget.Outcome.COMPLETED, 7, 4);
            assertTrue(restored.settle(original, late));
            assertFalse(restored.settle(original, late));
            var settled = queue.change(a, run -> run.finish(original.requestId(), BLOCKED));
            assertEquals(1, settled.used());
            assertEquals(0, restored.summary(Scope.ROOM).unresolved());

            restored.limit(Scope.ROOM, new Limits(1, 2, ONE_SEND.time()));
            queue.change(b, ResearchRun::recover);
            assertEquals(1, await(queue.schedule(b)).used());
            assertEquals(List.of(a, b), sent);
            assertEquals(2, restored.summary(Scope.ROOM).requests());
            assertEquals(10, restored.summary(Scope.ROOM).inputTokens());
            assertEquals(6, restored.summary(Scope.ROOM).outputTokens());
        }
    }
}
