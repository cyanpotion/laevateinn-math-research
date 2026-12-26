package com.xenoamess.cyan_potion.laevateinn.scheduler;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;

/**
 * One shared queue per open notebook. Each turn runs at most one main request. Explicitly
 * schedule only approved paper IDs, including on restart. A restored reservation without
 * a receipt is parked for reconciliation. Neither blocked nor paused runs resume by polling.
 */
public final class ResearchScheduler implements AutoCloseable {
    /** Recheck permissions, budgets, rules and inputs for each turn, without sending yet. */
    @FunctionalInterface
    public interface Planner {
        Prepared prepare(ResearchRun ready) throws IOException, InterruptedException;
    }

    /** Snapshot keys and a single-use worker bound to those exact inputs. */
    public record Prepared(String revision, String rulesVersion, Worker worker) {
        public Prepared {
            Objects.requireNonNull(worker);
        }
    }

    /** Called after durable reservation. Use pending().id() for deduplication and enforce a timeout. */
    @FunctionalInterface
    public interface Worker {
        Result send(ResearchRun reserved, String continuation) throws IOException, InterruptedException;
    }

    /** Transport outcome applied to the latest checkpoint, preserving intervening player actions. */
    public static final class Result {
        private final BiFunction<ResearchRun, String, ResearchRun> settle;

        private Result(BiFunction<ResearchRun, String, ResearchRun> settle) {
            this.settle = settle;
        }

        /** Locally assessed final answer on the original frozen input. */
        public static Result reply(StepReport report) {
            Objects.requireNonNull(report);
            return new Result((run, id) -> run.finish(id, report));
        }

        /** Answer checked against an independently re-read revision after an authorized edit. */
        public static Result reply(String revision, StepReport report) {
            Objects.requireNonNull(revision);
            Objects.requireNonNull(report);
            return new Result((run, id) -> run.finish(id, revision, report));
        }

        /** Explicit refusal before acceptance. */
        public static Result rejected(String reason) {
            Objects.requireNonNull(reason);
            return new Result((run, id) -> run.reject(id, reason));
        }

        /** Accepted and subsequently lost, with no recoverable final answer. */
        public static Result interrupted(String reason) {
            Objects.requireNonNull(reason);
            return new Result((run, id) -> run.interrupted(id, reason));
        }

        /** No reliable evidence of acceptance or refusal. */
        public static Result unknown() {
            return new Result(ResearchRun::uncertain);
        }
    }

    /** Apply under the same lock as other writers, persist first, then return the transition result. */
    @FunctionalInterface
    interface Checkpoints {
        ResearchRun update(String id, UnaryOperator<ResearchRun> transition) throws IOException;

        default Object key(String id) throws IOException {
            return new PaperKey(this, id);
        }
    }

    private record PaperKey(Checkpoints store, String id) { }

    private record Local(Notebook notebook) implements Checkpoints {
        @Override public Object key(String id) throws IOException {
            // Two notebook handles can point to the same paper in a shared collection.
            return notebook.store().open(id).directory().toRealPath();
        }

        @Override public ResearchRun update(String id, UnaryOperator<ResearchRun> transition) throws IOException {
            synchronized (notebook) {
                var current = notebook.run(id).orElseThrow(() -> new IOException("缺少开题记录"));
                var next = transition.apply(current);
                if (!current.equals(next)) {
                    notebook.saveRun(id, next);
                }
                return next;
            }
        }
    }

    // Only live jobs are retained. Never hold this mutex across I/O or callbacks.
    private static final Map<Object, Job> CLAIMS = new HashMap<>();
    private final Checkpoints checkpoints;
    private final Planner planner;
    private final ThreadPoolExecutor pool;
    private final Map<String, Job> scheduled = new HashMap<>();
    private volatile boolean closed;

    private static final class Job {
        final CompletableFuture<ResearchRun> completion = new CompletableFuture<>();
        Object key;
        boolean recheck;

        void complete(ResearchRun state, Throwable failure) {
            // A listener may wait for another paper, even when the queue has just one slot.
            Thread.startVirtualThread(() -> {
                if (failure == null) completion.complete(state);
                else completion.completeExceptionally(failure);
            });
        }
    }

    /** Bind the scheduler to a notebook, sharing its write mutex for short read-modify-save operations. */
    public ResearchScheduler(Notebook notebook, int capacity, Planner planner) {
        this(new Local(Objects.requireNonNull(notebook)), capacity, planner);
    }

    ResearchScheduler(Checkpoints checkpoints, int capacity, Planner planner) {
        this.checkpoints = Objects.requireNonNull(checkpoints);
        this.planner = Objects.requireNonNull(planner);
        this.pool = new ThreadPoolExecutor(capacity, capacity, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(), Thread.ofPlatform().daemon().name("research-", 1).factory());
    }

    /**
     * Join an existing job or queue one. Completion means parked, finished or shut down.
     * Preparation and checkpoint failures complete exceptionally without scheduling another turn.
     */
    public CompletionStage<ResearchRun> schedule(String paperId) {
        Objects.requireNonNull(paperId);
        synchronized (CLAIMS) {
            if (closed) throw new IllegalStateException("调度器已关闭");
            var existing = scheduled.get(paperId);
            if (existing != null) {
                // A manual decision can race with a turn which has just saved a parked state.
                existing.recheck = true;
                return existing.completion.minimalCompletionStage();
            }
            var job = new Job();
            scheduled.put(paperId, job);
            pool.execute(() -> turn(paperId, job));
            return job.completion.minimalCompletionStage();
        }
    }

    /** Save one explicit player action or reconciled receipt. Call schedule separately to run again. */
    public ResearchRun change(String paperId, UnaryOperator<ResearchRun> action) throws IOException {
        if (closed) {
            throw new IllegalStateException("调度器已关闭");
        }
        return checkpoints.update(paperId, action);
    }

    /** Apply the new limit to all papers. Active workers can finish when capacity decreases. */
    public synchronized void capacity(int count) {
        if (closed || count < 1) {
            throw new IllegalArgumentException("无法设置并行论文数");
        }
        if (count > pool.getMaximumPoolSize()) {
            pool.setMaximumPoolSize(count);
        }
        pool.setCorePoolSize(count);
        pool.setMaximumPoolSize(count);
    }

    private boolean claim(String id, Job job) throws IOException {
        var key = checkpoints.key(id);
        Job owner;
        synchronized (CLAIMS) {
            owner = CLAIMS.putIfAbsent(key, job);
            if (owner == null) {
                job.key = key;
                return true;
            }
            // Join without holding a worker or mistaking the live reservation for a crash.
            owner.recheck = true;
            scheduled.remove(id);
        }
        owner.completion.whenComplete(job::complete);
        return false;
    }

    private void turn(String id, Job job) {
        ResearchRun state;
        try {
            if (job.key == null && !claim(id, job)) return;
            state = execute(id);
        } catch (Exception | Error failure) {
            synchronized (CLAIMS) {
                release(id, job);
            }
            job.complete(null, failure);
            if (failure instanceof Error error) throw error;
            return;
        }
        synchronized (CLAIMS) {
            if (!closed && (state.status() == Status.READY || job.recheck)) {
                // Place a continuation behind other papers already waiting for a slot.
                job.recheck = false;
                pool.execute(() -> turn(id, job));
                return;
            }
            release(id, job);
        }
        job.complete(state, null);
    }

    private void release(String id, Job job) {
        scheduled.remove(id, job);
        CLAIMS.remove(job.key, job);
    }

    private ResearchRun execute(String id) throws IOException, InterruptedException {
        var ready = checkpoints.update(id, run -> run.phase() == Status.PENDING ? run.recover() : run);
        if (closed || ready.status() != Status.READY) {
            return ready;
        }

        var prepared = planner.prepare(ready);
        var reservation = ready.dispatch(prepared.revision(), prepared.rulesVersion());
        // A player may have paused or changed the instructions during preparation. Only
        // the writer that installed this particular reservation is allowed to send it.
        var actual = checkpoints.update(id, run -> !closed && ready.equals(run) ? reservation : run);
        if (actual != reservation) {
            return actual;
        }
        var result = invoke(prepared, reservation);
        // A cancelled transport can leave the thread interrupted. Let the checkpoint writer
        // record the receipt before restoring the flag, or interruptible I/O can lose it.
        boolean interrupted = Thread.interrupted();
        try {
            return checkpoints.update(id, run -> result.settle.apply(run, reservation.pending().id()));
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private Result invoke(Prepared prepared, ResearchRun reservation) {
        if (closed) {
            return Result.rejected("停机前尚未发出请求");
        }
        try {
            return Objects.requireNonNull(prepared.worker().send(reservation, continuation(reservation)));
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            return Result.unknown();
        } catch (IOException | RuntimeException uncertain) {
            // The worker may already have sent bytes. Preserve the slot for reconciliation.
            return Result.unknown();
        }
    }

    private static String continuation(ResearchRun run) {
        if (run.gaps().isEmpty()) {
            return "";
        }
        return "请接着第 " + run.step() + " 步已核实的成果继续。请逐项补齐以下缺口，"
                + "本轮结束时给出实际证据和仍待解决的事项。\n- " + String.join("\n- ", run.gaps());
    }

    /** Stop new sends. In-flight calls settle against the latest checkpoint before exiting. */
    @Override
    public void close() {
        synchronized (CLAIMS) {
            closed = true;
            pool.shutdown();
        }
    }

    /** Wait for a graceful stop before reopening the same notebook. */
    public boolean awaitTermination(Duration timeout) throws InterruptedException {
        return pool.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }
}
