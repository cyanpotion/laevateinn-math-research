package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

// Archive and manuscript checks run again on each review and citation round.
// Only the next expected round earns another wait. Activity updates are diagnostic only.
final class ReviewJourneyProgress {
    record Round(int step, int group, int attempt) {
        Round(ResearchPilot.Progress event) {
            this(event.step(), event.group(), event.attempt());
        }
    }

    private final LinkedBlockingQueue<Optional<Round>> changes = new LinkedBlockingQueue<>();
    private volatile ResearchPilot.Progress latest;

    void accept(ResearchPilot.Progress event) {
        var previous = latest;
        latest = event;
        var next = new Round(event);
        if (previous == null || !next.equals(new Round(previous))) changes.add(Optional.of(next));
    }

    ResearchRun await(CompletionStage<ResearchRun> journey, Duration timeout, List<Round> expected)
            throws InterruptedException, ExecutionException {
        var completed = journey.toCompletableFuture();
        completed.whenComplete((result, failure) -> changes.add(Optional.empty()));
        int index = 0;
        long started = System.nanoTime();
        while (true) {
            String target = index < expected.size() ? expected.get(index).toString() : "pilot completion";
            long since = System.nanoTime();
            Optional<Round> change;
            try {
                change = changes.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                interrupted.addSuppressed(new AssertionError(diagnostic(target, started, since)));
                throw interrupted;
            }
            assertNotNull(change, () -> diagnostic(target, started, since));
            if (change.isEmpty()) {
                var result = completed.get();
                assertEquals(expected.size(), index, () -> "Stopped before " + target + " with gaps " + result.gaps());
                return result;
            }
            assertTrue(index < expected.size(), () -> "Unexpected extra round " + change.get());
            assertEquals(expected.get(index++), change.get());
        }
    }

    private String diagnostic(String target, long started, long since) {
        var last = latest;
        long now = System.nanoTime();
        return "Waiting " + TimeUnit.NANOSECONDS.toMillis(now - since) + " ms for " + target
                + " (total " + TimeUnit.NANOSECONDS.toMillis(now - started) + " ms), last activity "
                + (last == null ? "none" : new Round(last) + " " + last.activity());
    }
}
