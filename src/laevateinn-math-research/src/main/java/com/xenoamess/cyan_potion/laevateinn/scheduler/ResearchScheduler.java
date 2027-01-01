package com.xenoamess.cyan_potion.laevateinn.scheduler;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.TransportIssue;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.CallIds;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.ToLongFunction;
import java.util.function.UnaryOperator;

/**
 * One shared queue per open notebook. Each turn runs at most one main request. Explicitly
 * schedule only approved paper IDs, including on restart. A restored reservation without
 * a receipt is parked for reconciliation. Neither blocked nor paused runs resume by polling.
 */
public final class ResearchScheduler implements AutoCloseable {
    /** Start each authorized paper as it becomes ready, without a user-specified concurrency limit. */
    public static final int UNLIMITED = -1;

    /** Recheck permissions, budgets, rules and inputs for each turn, without sending yet. */
    @FunctionalInterface
    public interface Planner {
        Prepared prepare(ResearchRun ready) throws IOException, InterruptedException;
    }

    /** Snapshot keys and a single-use worker bound to those exact inputs. */
    public record Prepared(String revision, String rulesVersion, CallIds calls, Worker worker) {
        public Prepared(String revision, String rulesVersion, Worker worker) {
            this(revision, rulesVersion, null, worker);
        }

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

        // Transient transport outcome. Never infer it from the model's prose or an archived gap.
        private final boolean missingReviewSource;

        private Result(BiFunction<ResearchRun, String, ResearchRun> settle) {
            this(settle, false);
        }

        private Result(BiFunction<ResearchRun, String, ResearchRun> settle, boolean missingReviewSource) {
            this.settle = settle;
            this.missingReviewSource = missingReviewSource;
        }

        /** The independent request completed without usable search evidence, before any writer call. */
        public static Result missingReviewSource(StepReport report) {
            if (report.meaning() != StepReport.Meaning.INCOMPLETE || !report.receipts().isEmpty()
                    || report.localGaps().isEmpty()) throw new IllegalArgumentException();
            return new Result((run, id) -> run.finish(id, report), true);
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

        /** Only for preparation cancelled before the first transport call. Recheck at settlement. */
        public static Result withdrawn(ResearchRun reservation) {
            return new Result((run, id) -> run.releaseUnsent(reservation, "暂停前尚未发出请求"));
        }

        /** Accepted and subsequently lost, with no recoverable final answer. */
        public static Result interrupted(String reason) {
            Objects.requireNonNull(reason);
            return new Result((run, id) -> run.interrupted(id, reason));
        }

        /** No reliable evidence of acceptance or refusal. */
        public static Result unknown() {
            return unknown(null);
        }

        /** Context for manual reconciliation only. Never treat a symptom as a delivery receipt. */
        public static Result unknown(TransportIssue issue) {
            return new Result((run, id) -> run.uncertain(id, issue));
        }

        /** Renew only the group that this authorized reply just exhausted, atomically with its receipt. */
        public Result withVerificationContinuation() {
            return new Result((run, id) -> {
                var next = settle.apply(run, id);
                if (next == run) return next;
                if (missingReviewSource && next.step() == 5 && next.status() == Status.LIMIT
                        && run.pending() != null && run.pending().calls() != null
                        && next.history().size() == run.history().size() + 1) {
                    var retry = next.history().getLast();
                    var dispatch = run.history().getLast();
                    if (dispatch.action() == ResearchRun.Action.DISPATCH && run.pending().equals(dispatch.attempt())
                            && retry.action() == ResearchRun.Action.RETRY && run.pending().equals(retry.attempt())
                            && retry.instructionReceipt() == null && retry.report() != null
                            && retry.report().revision().equals(run.pending().revision())) return next.extend();
                }
                return next.canContinueVerification() ? next.continueVerification() : next;
            });
        }

        /** Co-commit acknowledgements with their original result, without a second checkpoint write. */
        public Result withInstructionReceipt(ResearchRun.Attempt attempt, ResearchRun.InstructionReceipt receipt) {
            return new Result((run, id) -> {
                var next = settle.apply(run, id);
                return next == run ? run : next.withInstructionReceipt(attempt, receipt);
            });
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
                    return notebook.saveRun(id, next);
                }
                return next;
            }
        }
    }

    @FunctionalInterface
    public interface Snapshot<T> {
        T read() throws IOException, InterruptedException;
    }

    // A reader queued during a turn must see its settled checkpoint before the next
    // preparation. Match Local.key across windows but never hold CLAIMS during a read.
    private static final Map<Path, Boundary> BOUNDARIES = new HashMap<>();
    private static final class Boundary {
        final ReentrantLock lock = new ReentrantLock(true);
        int users;
    }

    /** Read an entire paper off the UI thread without pausing or rescheduling its research. */
    public static <T> T betweenTurns(Path paperDirectory, Snapshot<T> snapshot)
            throws IOException, InterruptedException {
        return atBoundary(paperDirectory.toRealPath(), snapshot);
    }

    private static <T> T atBoundary(Path key, Snapshot<T> action) throws IOException, InterruptedException {
        Boundary boundary;
        synchronized (BOUNDARIES) {
            boundary = BOUNDARIES.computeIfAbsent(key, ignored -> new Boundary());
            boundary.users++;
        }
        try {
            boundary.lock.lockInterruptibly();
            try {
                return action.read();
            } finally {
                boundary.lock.unlock();
            }
        } finally {
            synchronized (BOUNDARIES) {
                if (--boundary.users == 0) BOUNDARIES.remove(key);
            }
        }
    }

    // Only live jobs are retained. Never hold this mutex across I/O or callbacks.
    private static final Map<Object, Job> CLAIMS = new HashMap<>();
    // A different window may still have this ID behind another paper in its queue.
    // Defer matching the actual workspace until the worker resolves its key off the UI thread.
    private static final Map<String, Set<Job>> WAITING = new HashMap<>();
    private static long sequence;
    private final Checkpoints checkpoints;
    private final Planner planner;
    private final ToLongFunction<ResearchRun> retrySeconds;
    // Admit turns under CLAIMS. Only admitted turns need virtual threads, regardless of the configured limit.
    private final ArrayDeque<Turn> pending = new ArrayDeque<>();
    private final ExecutorService workers;
    private int capacity;
    private volatile int running;
    private final Map<String, Job> scheduled = new HashMap<>();
    private final CountDownLatch queueDrained = new CountDownLatch(1);
    private volatile boolean closed;

    private record Turn(ResearchScheduler owner, String id, Job job) implements Runnable {
        @Override public void run() {
            try {
                owner.turn(id, job);
            } finally {
                synchronized (CLAIMS) {
                    owner.running--;
                    owner.dispatch();
                }
            }
        }
    }

    private static final class Job {
        final CompletableFuture<ResearchRun> completion = new CompletableFuture<>();
        Object key;
        Job predecessor;
        final ArrayList<Turn> successors = new ArrayList<>();
        boolean recheck;
        Thread timer;
        int newInstructions;

        void cancelTimer() {
            if (timer != null) {
                timer.interrupt();
                timer = null;
            }
        }
        long requestedAt = ++sequence;
        final Set<Object> withdrawnKeys = new HashSet<>();
        volatile boolean withdrawn;
        volatile long withdrawnThrough;

        void requestAgain(long request) {
            if (request <= requestedAt) return;
            requestedAt = request;
            recheck = true;
            withdrawnKeys.clear();
            withdrawn = false;
        }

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

    public ResearchScheduler(Notebook notebook, int capacity, Planner planner, ToLongFunction<ResearchRun> retrySeconds) {
        this(new Local(Objects.requireNonNull(notebook)), capacity, planner, retrySeconds);
    }

    ResearchScheduler(Checkpoints checkpoints, int capacity, Planner planner) {
        this(checkpoints, capacity, planner, run -> 0);
    }

    ResearchScheduler(Checkpoints checkpoints, int capacity, Planner planner, ToLongFunction<ResearchRun> retrySeconds) {
        this.retrySeconds = Objects.requireNonNull(retrySeconds);
        this.checkpoints = Objects.requireNonNull(checkpoints);
        this.planner = Objects.requireNonNull(planner);
        this.capacity = checkedCapacity(capacity);
        workers = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("research-", 1).factory());
    }

    private static int checkedCapacity(int count) {
        if (count != UNLIMITED && count < 1) throw new IllegalArgumentException("无法设置并行论文数");
        return count;
    }

    private void enqueue(Turn turn) {
        pending.addLast(turn);
        dispatch();
    }

    private void dispatch() {
        while (!closed && !pending.isEmpty() && (capacity == UNLIMITED || running < capacity)) {
            running++;
            workers.execute(pending.removeFirst());
        }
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
                existing.requestAgain(++sequence);
                return existing.completion.minimalCompletionStage();
            }
            var job = new Job();
            scheduled.put(paperId, job);
            WAITING.computeIfAbsent(paperId, ignored -> new HashSet<>()).add(job);
            enqueue(new Turn(this, paperId, job));
            return job.completion.minimalCompletionStage();
        }
    }

    /** Capture the current job during preparation. A later resume or schedule cannot reopen an old exchange. */
    public BooleanSupplier continuation(String paperId) {
        synchronized (CLAIMS) {
            Job job = scheduled.get(paperId);
            if (job == null || job.withdrawn || job.key == null) return () -> false;
            long request = job.requestedAt;
            return () -> !closed && !job.withdrawn && request > job.withdrawnThrough;
        }
    }

    /** Save one explicit player action or reconciled receipt. Call schedule separately to run again. */
    public ResearchRun change(String paperId, UnaryOperator<ResearchRun> action) throws IOException {
        // A second window may be editing the checkpoint of another scheduler's live job.
        // Resolving a paper's real path can touch disk, so do it outside the queue lock.
        Object key;
        boolean resolve;
        long before;
        synchronized (CLAIMS) {
            if (closed) throw new IllegalStateException("调度器已关闭");
            var local = scheduled.get(paperId);
            key = local == null ? null : local.key;
            resolve = key == null && (!CLAIMS.isEmpty() || WAITING.containsKey(paperId));
            before = sequence;
        }
        if (resolve) key = checkpoints.key(paperId);
        if (closed) throw new IllegalStateException("调度器已关闭");
        var next = checkpoints.update(paperId, action);
        if (next.status() == Status.READY && !next.history().isEmpty()
                && next.history().getLast().action() == ResearchRun.Action.INSTRUCT && !next.history().getLast().conversation()) {
            int instructions = next.requirementCount();
            synchronized (CLAIMS) {
                var job = scheduled.get(paperId);
                if (!closed && job != null && !job.withdrawn && job.requestedAt <= before) {
                    job.newInstructions = Math.max(job.newInstructions, instructions);
                    if (job.timer != null) {
                        job.cancelTimer();
                        enqueue(new Turn(this, paperId, job));
                    }
                }
            }
        }
        // A queued stop must not run later just because the player cleared the hold.
        // A fresh schedule during the write is a separate decision. Never detach it.
        if (next.status() == Status.PAUSED || next.status() == Status.STOPPED) {
            Job job;
            synchronized (CLAIMS) {
                // Let already sent work settle once. Clearing the hold on disk alone
                // must not revive this request during preparation or after a reply.
                if (key != null) {
                    for (Job waiting : WAITING.getOrDefault(paperId, Set.of())) {
                        if (waiting.requestedAt <= before) waiting.withdrawnKeys.add(key);
                    }
                    Job owner = CLAIMS.get(key);
                    if (owner != null) {
                        // A new schedule can race the checkpoint write. It may keep the job,
                        // but cannot authorize a tool or reconnect from an earlier dispatch.
                        owner.withdrawnThrough = Math.max(owner.withdrawnThrough, before);
                        if (owner.requestedAt <= before) {
                            owner.withdrawn = true;
                            if (owner.timer != null) owner.timer.interrupt();
                        }
                    }
                }
                job = scheduled.get(paperId);
                if (job == null || job.requestedAt > before) return next;
                job.withdrawn = true;
                if (!detach(paperId, job)) return next;
            }
            job.complete(next, null);
        }
        return next;
    }

    /**
     * Withdraw a waiting turn, including a continuation. No checkpoint is changed and no
     * in-flight call is interrupted. All callers joined to that turn observe cancellation.
     */
    public boolean cancelQueued(String paperId) {
        Objects.requireNonNull(paperId);
        Job job;
        synchronized (CLAIMS) {
            job = scheduled.get(paperId);
            if (job == null || !detach(paperId, job)) return false;
        }
        job.complete(null, new CancellationException("已取消本篇排队"));
        return true;
    }

    private boolean detach(String id, Job job) {
        if (job.timer == null && job.predecessor == null && !pending.remove(new Turn(this, id, job))) return false;
        release(id, job);
        return true;
    }

    /** Approximate number of workers currently preparing, executing or saving a turn. */
    public int running() { return running; }

    /** A positive limit or UNLIMITED. Lowering it never interrupts an already admitted turn. */
    public void capacity(int count) {
        synchronized (CLAIMS) {
            if (closed) throw new IllegalArgumentException("无法设置并行论文数");
            capacity = checkedCapacity(count);
            dispatch();
        }
    }

    private boolean claim(String id, Job job) throws IOException {
        var key = checkpoints.key(id);
        Job owner;
        synchronized (CLAIMS) {
            if (job.withdrawnKeys.contains(key)) job.withdrawn = true;
            // A worker may have dequeued its first turn just before shutdown. It may read
            // a snapshot, but must not join or wake a newly opened scheduler's worker.
            if (closed) return true;
            owner = CLAIMS.putIfAbsent(key, job);
            if (owner == null) {
                leaveWaiting(id, job);
                job.key = key;
                return true;
            }
            // A fresh authorization belongs to this window. Keep it cancellable and out of
            // the worker pool until the withdrawn planner has settled its last receipt.
            if (owner.withdrawn && !job.withdrawn) {
                job.predecessor = owner;
                owner.successors.add(new Turn(this, id, job));
                return false;
            }
            leaveWaiting(id, job);
            // Join without holding a worker or mistaking the live reservation for a crash.
            if (!job.withdrawn) owner.requestAgain(job.requestedAt);
            scheduled.remove(id);
        }
        owner.completion.whenComplete(job::complete);
        return false;
    }

    /** Remain delegated, without occupying a worker, a pending request or an extra budget slot. */
    public boolean waitingToRetry(String id) {
        synchronized (CLAIMS) {
            var job = scheduled.get(id);
            return job != null && job.timer != null;
        }
    }

    private void defer(Turn turn, long seconds) {
        var job = turn.job();
        job.timer = Thread.ofVirtual().name("research-backoff").start(() -> {
            try {
                TimeUnit.SECONDS.sleep(seconds);
            } catch (InterruptedException wake) {
                // A new instruction, shutdown or withdrawal can wake a waiting job early.
            }
            synchronized (CLAIMS) {
                if (closed || job.timer != Thread.currentThread()) return;
                job.timer = null;
                enqueue(turn);
            }
        });
    }

    private void turn(String id, Job job) {
        ResearchRun state;
        long delay;
        int instructions;
        try {
            if (job.key == null && !claim(id, job)) return;
            state = job.key instanceof Path key ? atBoundary(key, () -> execute(id, job)) : execute(id, job);
            delay = state.status() == Status.READY ? retrySeconds.applyAsLong(state) : 0;
            instructions = delay > 0 ? state.requirementCount() : 0;
        } catch (Exception | Error failure) {
            synchronized (CLAIMS) {
                release(id, job);
            }
            job.complete(null, failure);
            if (failure instanceof Error error) throw error;
            return;
        }
        synchronized (CLAIMS) {
            // Another window can pause and resume through the checkpoint alone. Releasing
            // its unsent reservation doesn't authorize a continuation of this job.
            boolean ready = state.status() == Status.READY && (state.history().isEmpty()
                    || state.history().getLast().action() != ResearchRun.Action.RECOVER);
            if (!closed && !job.withdrawn && (ready || job.recheck)) {
                // Place a continuation behind other papers already waiting for a slot.
                var turn = new Turn(this, id, job);
                if (delay > 0 && !job.recheck && job.newInstructions <= instructions) defer(turn, delay);
                else pending.addLast(turn);
                job.recheck = false;
                return;
            }
            release(id, job);
        }
        job.complete(state, null);
    }

    private static void leaveWaiting(String id, Job job) {
        var waiting = WAITING.get(id);
        if (waiting != null && waiting.remove(job) && waiting.isEmpty()) WAITING.remove(id);
        job.withdrawnKeys.clear();
    }

    private void release(String id, Job job) {
        job.withdrawn = true;
        job.cancelTimer();
        leaveWaiting(id, job);
        scheduled.remove(id, job);
        CLAIMS.remove(job.key, job);
        if (job.predecessor != null) {
            job.predecessor.successors.remove(new Turn(this, id, job));
            job.predecessor = null;
        }
        for (Turn next : job.successors) {
            next.job().predecessor = null;
            if (!next.owner().closed) next.owner().enqueue(next);
        }
        job.successors.clear();
    }

    private ResearchRun execute(String id, Job job) throws IOException, InterruptedException {
        var ready = checkpoints.update(id, run -> !closed && !job.withdrawn && run.phase() == Status.PENDING
                ? run.recover() : run);
        if (closed || job.withdrawn || ready.status() != Status.READY) {
            return ready;
        }

        var prepared = planner.prepare(ready);
        var reservation = ready.dispatch(prepared.revision(), prepared.rulesVersion(), prepared.calls());
        // A player may have paused or changed the instructions during preparation. Only
        // the writer that installed this particular reservation is allowed to send it.
        var actual = checkpoints.update(id, run -> !closed && !job.withdrawn && ready.equals(run) ? reservation : run);
        if (actual != reservation) {
            return actual;
        }
        // Returning from the write can race another writer after the durable reservation.
        // Re-read under the checkpoint lock at the transport boundary. Retire only our
        // still-unsent attempt, retaining any player hold, instruction or newer receipt.
        var current = checkpoints.update(id, run -> reservation.acceptsConversation(run) ? run
                : run.releaseUnsent(reservation, "预留后研究状态已变化，本次尚未发送，请核对后恢复"));
        if (!reservation.acceptsConversation(current)) return current;
        var result = job.withdrawn ? Result.withdrawn(reservation) : invoke(prepared, reservation);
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
            // This worker still owns an unsent reservation. Preserve a concurrent hold or
            // settlement, and never infer permission to retry from an old rejection message.
            return new Result((run, id) -> reservation.equals(run)
                    ? run.reject(id, "停机前尚未发出请求").recover()
                    : run.releaseUnsent(reservation, "停机前尚未发出请求"));
        }
        try {
            return Objects.requireNonNull(prepared.worker().send(reservation, continuation(reservation)));
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            return Result.unknown(TransportIssue.CANCELLED);
        } catch (IOException | RuntimeException uncertain) {
            // The worker may already have sent bytes. Preserve the slot for reconciliation.
            return Result.unknown(uncertain instanceof IOException ? TransportIssue.LOCAL_IO : TransportIssue.LOCAL_FAILURE);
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
        var waiting = new ArrayList<Turn>();
        synchronized (CLAIMS) {
            if (closed) return;
            closed = true;
            waiting.addAll(pending);
            pending.clear();
            scheduled.forEach((id, job) -> {
                if (job.timer != null || job.predecessor != null) waiting.add(new Turn(this, id, job));
            });
            for (Turn turn : waiting) {
                release(turn.id(), turn.job());
            }
            workers.shutdown();
        }
        if (waiting.isEmpty()) {
            queueDrained.countDown();
            return;
        }
        // Queued continuations must release their claims even when an unrelated worker
        // is slow. Read only: a restored PENDING is reconciled by its next live owner.
        Thread.startVirtualThread(() -> {
            try {
                for (Turn turn : waiting) {
                    try {
                        turn.job().complete(checkpoints.update(turn.id(), UnaryOperator.identity()), null);
                    } catch (IOException | RuntimeException failure) {
                        turn.job().complete(null, failure);
                    }
                }
            } finally {
                queueDrained.countDown();
            }
        });
    }

    /** Wait for a graceful stop before reopening the same notebook. */
    public boolean awaitTermination(Duration timeout) throws InterruptedException {
        long budget = TimeUnit.NANOSECONDS.convert(timeout);
        long start = System.nanoTime();
        return workers.awaitTermination(budget, TimeUnit.NANOSECONDS)
                && queueDrained.await(budget - (System.nanoTime() - start), TimeUnit.NANOSECONDS);
    }
}
