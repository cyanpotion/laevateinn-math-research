package com.xenoamess.cyan_potion.laevateinn.scheduler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler.Prepared;
import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler.Result;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResearchSchedulerTest {
    @TempDir Path directory;
    private final ObjectMapper json = new ObjectMapper();

    // A real checkpoint per paper without a Git process, account or transport.
    private synchronized ResearchRun update(String id, UnaryOperator<ResearchRun> action) throws IOException {
        var path = directory.resolve(id + ".json");
        var current = Files.exists(path) ? json.readValue(path.toFile(), ResearchRun.class)
                : ResearchRun.start(id, 6);
        var next = action.apply(current);
        if (!next.equals(current)) {
            json.writeValue(path.toFile(), next);
        }
        return next;
    }

    private static ResearchRun await(CompletionStage<ResearchRun> stage) throws Exception {
        return stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static Result premature() {
        return Result.reply(StepReport.unverified("draft", "都改好了。"));
    }

    @Test
    void openingAnExistingPausedNotebookDoesNotRequireAWritableRepository() throws Exception {
        var notebook = new Notebook(directory, directory.resolve("profile"));
        var card = new Card("c", "Test", "Question", "", "", "X", true,
                false, "", "", "", "", "");
        String id = Notebook.paperId(card);
        var paper = directory.resolve("researches/paper-" + id);
        var folder = Files.createDirectories(paper.resolve("research/workflow"));
        json.writeValue(paper.resolve("paper.json").toFile(),
                Map.of("schema", 1, "paper_id", id, "title", "Test", "versions", List.of()));
        var paused = ResearchRun.start(id, 1).pause();
        json.writeValue(folder.resolve("state.json").toFile(),
                Map.of("id", id, "imported", false, "origin", card, "run", paused));
        try (var scheduler = new ResearchScheduler(notebook, 1, ready -> {
            throw new IOException("不应触发派发");
        })) {
            assertEquals(paused, await(scheduler.schedule(id)));
            assertEquals(paused, notebook.run(id).orElseThrow());
            assertThrows(ExecutionException.class, () -> await(scheduler.schedule("missing")));
        }
    }

    @Test
    void earlyStopTriggersNewPlanningAndFairRequeueUpToTheManualLimit() throws Exception {
        update("A", ignored -> ResearchRun.start("A", 6, 10));
        var sent = new CopyOnWriteArrayList<String>();
        var instructions = new CopyOnWriteArrayList<String>();
        var first = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var preparations = new AtomicInteger();
        try (var scheduler = new ResearchScheduler(this::update, 1, ready -> {
            int index = preparations.incrementAndGet();
            return new Prepared("draft", "rules-" + index, (reserved, continuation) -> {
                var stored = update(reserved.id(), UnaryOperator.identity());
                if (!reserved.equals(stored)) {
                    throw new IOException("未保存预留");
                }
                sent.add(reserved.id());
                instructions.add(continuation);
                if (index == 1) {
                    first.countDown();
                    release.await(5, TimeUnit.SECONDS);
                }
                if (reserved.id().equals("B") || reserved.group() == 2) {
                    return Result.rejected("等待授权");
                }
                return premature();
            });
        })) {
            var a = scheduler.schedule("A");
            assertTrue(first.await(5, TimeUnit.SECONDS));
            var duplicate = scheduler.schedule("A");
            var b = scheduler.schedule("B");
            release.countDown();
            assertEquals(Status.BLOCKED, await(b).status());
            var capped = await(a);
            assertEquals(capped, await(duplicate));
            assertEquals(Status.LIMIT, capped.status());
            assertEquals(10, capped.used());
            assertEquals(11, preparations.get());
            assertEquals(List.of("A", "B", "A"), sent.subList(0, 3));
            assertTrue(instructions.getFirst().isEmpty());
            assertTrue(instructions.get(2).contains("独立只读全量盲核表"));
            assertEquals(capped, await(scheduler.schedule("A")));
            assertEquals(11, sent.size());
            scheduler.change("A", ResearchRun::extend);
            var extended = await(scheduler.schedule("A"));
            assertEquals(2, extended.group());
            assertEquals(0, extended.used());
            assertEquals(10, extended.total());
            assertEquals(Status.BLOCKED, extended.status());
        }
    }

    @Test
    void sharedCapacityAndSingleWriterSurviveRepeatedScheduleAndIntervention() throws Exception {
        var active = new AtomicInteger();
        var maximum = new AtomicInteger();
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var sent = new CopyOnWriteArrayList<String>();
        try (var scheduler = new ResearchScheduler(this::update, 1, ready ->
                new Prepared("draft", "rules", (reserved, continuation) -> {
                    sent.add(reserved.id());
                    maximum.accumulateAndGet(active.incrementAndGet(), Math::max);
                    entered.countDown();
                    release.await(5, TimeUnit.SECONDS);
                    active.decrementAndGet();
                    return reserved.id().equals("A") ? premature() : Result.interrupted("已受理但无回执");
                }))) {
            var a = scheduler.schedule("A");
            var b = scheduler.schedule("B");
            var c = scheduler.schedule("C");
            var duplicate = scheduler.schedule("A");
            scheduler.capacity(2);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertEquals(2, active.get());
            scheduler.capacity(1);
            scheduler.change("A", run -> run.instruct("m1", "更改假设").pause());
            release.countDown();
            var paused = await(a);
            assertEquals(1, paused.used());
            assertEquals(Status.PAUSED, paused.status());
            assertEquals(ResearchRun.Action.QUARANTINE, paused.history().getLast().action());
            assertEquals(paused, await(duplicate));
            assertEquals(Status.BLOCKED, await(b).status());
            assertEquals(Status.BLOCKED, await(c).status());
            assertEquals(2, maximum.get());
            assertEquals(3, sent.size());
        }
    }

    @Test
    void stopBetweenPreparationAndReservationNeverStartsAnObsoleteRequest() throws Exception {
        var preparing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        try (var scheduler = new ResearchScheduler(this::update, 1, ready -> {
            preparing.countDown();
            release.await(5, TimeUnit.SECONDS);
            return new Prepared("draft", "rules", (run, text) -> {
                calls.incrementAndGet();
                return premature();
            });
        })) {
            var job = scheduler.schedule("A");
            assertTrue(preparing.await(5, TimeUnit.SECONDS));
            scheduler.change("A", ResearchRun::stop);
            release.countDown();
            assertEquals(Status.STOPPED, await(job).status());
            assertEquals(0, calls.get());
        }
    }

    @Test
    void shutdownSettlesTheActiveTurnAndRestartContinuesAtTheNextSlot() throws Exception {
        var sending = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var scheduler = new ResearchScheduler(this::update, 1, ready ->
                new Prepared("draft", "rules", (run, text) -> {
                    sending.countDown();
                    release.await(5, TimeUnit.SECONDS);
                    return premature();
                }));
        var active = scheduler.schedule("A");
        assertTrue(sending.await(5, TimeUnit.SECONDS));
        var waiting = scheduler.schedule("B");
        scheduler.close();
        scheduler.close();
        release.countDown();
        assertTrue(scheduler.awaitTermination(Duration.ofSeconds(5)));
        assertThrows(IllegalStateException.class, () -> scheduler.schedule("A"));
        assertEquals(Status.READY, await(active).status());
        assertEquals(1, await(active).used());
        assertEquals(0, await(waiting).used());
        try (var reopened = new ResearchScheduler(this::update, 1, ready ->
                new Prepared("draft", "new", (reserved, text) -> Result.unknown()))) {
            var resumed = await(reopened.schedule("A"));
            assertEquals(2, resumed.pending().number());
            assertEquals("new", resumed.pending().rulesVersion());
            assertEquals(Status.UNKNOWN, resumed.status());
        }
    }

    @Test
    void missingAcknowledgmentRequiresExplicitReconciliationEvenAfterRestart() throws Exception {
        var pending = update("A", run -> run.dispatch("draft", "rules"));
        var calls = new AtomicInteger();
        try (var scheduler = new ResearchScheduler(this::update, 1, ready ->
                new Prepared("draft", "rules", (reserved, text) -> {
                    calls.incrementAndGet();
                    throw new IOException("断线");
                }))) {
            var unknown = await(scheduler.schedule("A"));
            assertEquals(Status.UNKNOWN, unknown.status());
            assertEquals(pending.pending(), unknown.pending());
            assertEquals(0, calls.get());
            scheduler.change("A", run -> run.reject(unknown.pending().id(), "确认未受理"));
            assertEquals(Status.BLOCKED, await(scheduler.schedule("A")).status());
            scheduler.change("A", ResearchRun::recover);
            var retry = await(scheduler.schedule("A"));
            assertEquals(Status.UNKNOWN, retry.status());
            assertEquals(0, retry.used());
            assertFalse(pending.pending().id().equals(retry.pending().id()));
            assertEquals(retry, await(scheduler.schedule("A")));
            assertEquals(1, calls.get());
        }
    }

    @Test
    void receiptWriteFailureDoesNotSilentlyReplayACompletedSend() throws Exception {
        var sends = new AtomicInteger();
        ResearchScheduler.Checkpoints flaky = (id, transition) -> {
            if (sends.get() == 1) {
                throw new IOException("磁盘写入失败");
            }
            return update(id, transition);
        };
        ResearchScheduler.Planner planner = ready -> new Prepared("draft", "rules", (reserved, text) -> {
            sends.incrementAndGet();
            return premature();
        });
        try (var scheduler = new ResearchScheduler(flaky, 1, planner)) {
            assertThrows(ExecutionException.class, () -> await(scheduler.schedule("A")));
        }
        try (var scheduler = new ResearchScheduler(this::update, 1, planner)) {
            assertEquals(Status.UNKNOWN, await(scheduler.schedule("A")).status());
            assertEquals(1, sends.get());
        }
    }
}
