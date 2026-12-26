package com.xenoamess.cyan_potion.laevateinn.scheduler;

import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real scheduler, in-memory checkpoints and synthetic transport. No account, process or network. */
class ResearchSchedulerConcurrencyTest {
    private static final int PAPERS = 60;

    @Test
    void sixtyReadyPapersShareEightSlots(TestReporter reporter) throws Exception {
        exercise(8, reporter);
    }

    @Test
    void sixtyPapersCanOverlapWhenAllSlotsAreAvailable(TestReporter reporter) throws Exception {
        exercise(PAPERS, reporter);
    }

    private static void exercise(int capacity, TestReporter reporter) throws Exception {
        var ids = IntStream.range(0, PAPERS).mapToObj(i -> "synthetic-" + i).toList();
        var states = new ConcurrentHashMap<String, ResearchRun>();
        ids.forEach(id -> states.put(id, ResearchRun.start(id, 6)));
        ResearchScheduler.Checkpoints store = (id, change) -> states.compute(id, (key, run) -> change.apply(run));
        var senders = new Senders(capacity);
        var callersReady = new CountDownLatch(2 * PAPERS);
        var start = new CompletableFuture<Void>();
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var scheduler = new ResearchScheduler(store, capacity, ready ->
                    new ResearchScheduler.Prepared("draft", "rules", (reserved, continuation) ->
                            CompletableFuture.supplyAsync(() -> senders.reply(reserved), threads).join()));
            try (scheduler) {
                // Two independent callers per paper race to start the same job.
                var callers = IntStream.range(0, 2 * PAPERS).mapToObj(index ->
                        CompletableFuture.supplyAsync(() -> {
                            callersReady.countDown();
                            start.join();
                            return scheduler.schedule(ids.get(index % PAPERS)).toCompletableFuture();
                        }, threads)).toList();
                assertTrue(callersReady.await(15, TimeUnit.SECONDS));
                start.complete(null);
                awaitAll(callers);
                assertTrue(senders.filled.await(15, TimeUnit.SECONDS));
                assertEquals(capacity, senders.active.size());

                // Freeze the first wave so cancellation does not depend on machine speed.
                var inFlight = Set.copyOf(senders.active);
                var stopped = new HashSet<>(inFlight.stream().limit(3).toList());
                ids.stream().filter(id -> !inFlight.contains(id)).limit(3).forEach(stopped::add);
                for (String id : stopped) {
                    scheduler.change(id, ResearchRun::stop);
                }
                senders.release.complete(null);
                var results = callers.stream().map(CompletableFuture::join).toList();
                awaitAll(results);
                for (int i = 0; i < results.size(); i++) {
                    assertEquals(states.get(ids.get(i % PAPERS)), results.get(i).join());
                }
                for (String id : ids) {
                    var run = states.get(id);
                    boolean cancelled = stopped.contains(id);
                    assertEquals(cancelled ? ResearchRun.Status.STOPPED : ResearchRun.Status.LIMIT, run.status(), id);
                    assertEquals(cancelled ? (inFlight.contains(id) ? 1 : 0) : 10, run.used(), id);
                    assertEquals(1, run.group(), id);
                    assertEquals(run.used(), run.total(), id);
                    assertNull(run.pending(), id);
                }
                assertEquals((PAPERS - stopped.size()) * 10 + 3, senders.attempts.size());

                // Only one explicit decision grants a second group, again capped at ten.
                String chosen = ids.stream().filter(id -> !stopped.contains(id)).findFirst().orElseThrow();
                scheduler.change(chosen, ResearchRun::extend);
                var second = scheduler.schedule(chosen).toCompletableFuture().get(15, TimeUnit.SECONDS);
                assertEquals(ResearchRun.Status.LIMIT, second.status());
                assertEquals(2, second.group());
                assertEquals(10, second.used());
                assertEquals(20, second.total());
            } finally {
                start.complete(null);
                senders.release.complete(null);
            }
            assertTrue(scheduler.awaitTermination(Duration.ofSeconds(15)));
            assertTrue(senders.active.isEmpty());
            assertEquals(0, senders.running.get());
            assertEquals(capacity, senders.peak.get());
            assertEquals(senders.calls.get(), senders.attempts.size());
            assertEquals(states.values().stream().mapToInt(ResearchRun::total).sum(), senders.calls.get());
            reporter.publishEntry("synthetic", "papers=" + PAPERS + ", capacity=" + capacity
                    + ", peak=" + senders.peak.get() + ", calls=" + senders.calls.get());
        }
    }

    private static void awaitAll(List<? extends CompletableFuture<?>> futures) throws Exception {
        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(15, TimeUnit.SECONDS);
    }

    private static final class Senders {
        private final CountDownLatch filled;
        private final CompletableFuture<Void> release = new CompletableFuture<>();
        private final Set<String> active = ConcurrentHashMap.newKeySet();
        private final Set<String> attempts = ConcurrentHashMap.newKeySet();
        private final AtomicInteger running = new AtomicInteger();
        private final AtomicInteger peak = new AtomicInteger();
        private final AtomicInteger calls = new AtomicInteger();

        Senders(int capacity) {
            filled = new CountDownLatch(capacity);
        }

        ResearchScheduler.Result reply(ResearchRun run) {
            calls.incrementAndGet();
            attempts.add(run.pending().id());
            if (!Thread.currentThread().isVirtual() || !active.add(run.id())) {
                return ResearchScheduler.Result.unknown();
            }
            try {
                peak.accumulateAndGet(running.incrementAndGet(), Math::max);
                filled.countDown();
                release.join();
                return ResearchScheduler.Result.reply(StepReport.unverified("draft", "已完成，缺少核验凭据。"));
            } finally {
                active.remove(run.id());
                running.decrementAndGet();
            }
        }
    }
}
