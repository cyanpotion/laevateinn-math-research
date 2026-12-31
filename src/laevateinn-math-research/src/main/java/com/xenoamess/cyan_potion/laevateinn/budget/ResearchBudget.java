package com.xenoamess.cyan_potion.laevateinn.budget;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Local admission and accounting for model requests. Share one instance per research room.
 * The account service checks authorization and plan availability. A scheduler worker calls
 * {@link #begin} immediately before each send, including retries and tool continuations.
 * Catch {@link Denied} in the worker as a definite pre-send rejection. Use the permit's
 * remaining time as the transport timeout and always close it. This ledger never queues
 * work or changes accounts.
 */
public final class ResearchBudget {
    /** Opaque local registration ID and its explicitly selected workspace. Never supply tokens or email. */
    public record Owner(UUID registration, String workspace) {
        public Owner {
            Objects.requireNonNull(registration);
            requireId(workspace);
        }
    }

    /** Step zero uses a distinct draw batch ID in place of the paper ID. */
    public record Request(Owner owner, String paper, String taskId, String requestId,
                          int step, String role, String model) {
        public Request {
            Objects.requireNonNull(owner);
            requireId(paper);
            requireId(taskId);
            requireId(requestId);
            requireId(role);
            requireId(model);
            if (step < 0 || step > 7) {
                throw new IllegalArgumentException("Invalid research step");
            }
        }

        private Key key() {
            return new Key(owner.registration, taskId, requestId);
        }

        private Key previous(UUID id) {
            return new Key(owner.registration, taskId, id.toString());
        }

        private List<Scope> scopes() {
            return List.of(Scope.ROOM, Scope.paper(paper), Scope.registration(owner.registration),
                    Scope.workspace(owner.workspace));
        }
    }

    private record Key(UUID registration, String task, String request) { }

    /** Independent local limits. A workspace may span several registrations. */
    public record Scope(String kind, String id) implements java.io.Serializable {
        public Scope {
            requireId(id);
            switch (kind) {
                case "room" -> {
                    if (!"all".equals(id)) {
                        throw new IllegalArgumentException("Invalid room");
                    }
                }
                case "paper", "workspace" -> { }
                case "registration" -> id = UUID.fromString(id).toString();
                default -> throw new IllegalArgumentException("Unknown budget scope");
            }
        }

        /** Room-wide ceiling, including ad hoc questions and batches. */
        public static final Scope ROOM = new Scope("room", "all");

        /** Paper or batch ceiling. */
        public static Scope paper(String id) { return new Scope("paper", id); }

        /** Ceiling for one authorization. */
        public static Scope registration(UUID id) { return new Scope("registration", id.toString()); }

        /** Combined ceiling for a workspace. */
        public static Scope workspace(String id) { return new Scope("workspace", id); }

        private boolean includes(Request request) {
            return switch (kind) {
                case "room" -> true;
                case "paper" -> id.equals(request.paper);
                case "registration" -> id.equals(request.owner.registration.toString());
                case "workspace" -> id.equals(request.owner.workspace);
                default -> throw new AssertionError(kind);
            };
        }
    }

    /** Zero stops new sends. Time is the union of active request intervals in this scope. */
    public record Limits(int concurrent, int requests, Duration time) {
        public Limits {
            if (concurrent < 0 || requests < 0 || time.isNegative()) {
                throw new IllegalArgumentException("Negative research budget");
            }
        }
    }

    /** A local send counts once even if rejected. Workflow step credit is decided separately. */
    public enum Outcome { COMPLETED, REJECTED, FAILED, UNKNOWN }

    /** Actual per-request service counts. Use -1 independently for unreported input or output. */
    public record Usage(Outcome outcome, long inputTokens, long outputTokens) {
        public Usage {
            Objects.requireNonNull(outcome);
            if (inputTokens < -1 || outputTokens < -1) {
                throw new IllegalArgumentException("Invalid token usage");
            }
        }

        // Service counts may arrive separately from the outcome. They are totals, not deltas.
        private Usage completeWith(Usage update) {
            if (outcome != Outcome.UNKNOWN && update.outcome != Outcome.UNKNOWN && outcome != update.outcome
                    || inputTokens >= 0 && update.inputTokens >= 0 && inputTokens != update.inputTokens
                    || outputTokens >= 0 && update.outputTokens >= 0 && outputTokens != update.outputTokens) {
                return this;
            }
            return new Usage(outcome == Outcome.UNKNOWN ? update.outcome : outcome,
                    inputTokens < 0 ? update.inputTokens : inputTokens,
                    outputTokens < 0 ? update.outputTokens : outputTokens);
        }
    }

    /** A reconnect names only its immediately preceding POST. Older and ordinary sends have no link. */
    public record Receipt(Request request, Instant started, Instant ended, Usage usage, UUID reconnectOf) {
        public Receipt(Request request, Instant started, Instant ended, Usage usage) {
            this(request, started, ended, usage, null);
        }

        public Receipt {
            Objects.requireNonNull(request);
            Objects.requireNonNull(usage);
            if (ended.isBefore(started)) {
                throw new IllegalArgumentException("Negative request interval");
            }
        }
    }

    /** Sums use known values only, or -1 on overflow. Missing counts exclude requests still running. */
    public record Summary(int concurrent, int requests, int failed, int unresolved, Duration activeTime,
                          long inputTokens, long outputTokens, int missingInputs, int missingOutputs) { }

    /** Reasons to park this request without sending or charging it. */
    public enum Reason { OWNER, DUPLICATE, CONCURRENCY, REQUESTS, TIME }

    /** The exact local scope and constraint that denied admission. */
    public static final class Denied extends IOException {
        private static final long serialVersionUID = 1L;
        private final Reason reason;
        private final Scope scope;

        private Denied(Reason reason, Scope scope) {
            super("Research budget " + reason.name() + " (" + scope.kind + ")");
            this.reason = reason;
            this.scope = scope;
        }

        /** Constraint that failed. */
        public Reason reason() { return reason; }

        /** Scope whose policy prevented the send. */
        public Scope scope() { return scope; }
    }

    private static final Usage UNKNOWN = new Usage(Outcome.UNKNOWN, -1, -1);
    private final Clock clock;
    private Instant last = Instant.MIN;
    private Instant sampled = Instant.MIN;
    private final Map<String, Owner> bindings = new HashMap<>();
    private final Map<Scope, Limits> limits = new HashMap<>();
    private final Map<Scope, Meter> meters = new HashMap<>();
    private final Map<Key, Permit> running = new HashMap<>();
    private final Map<Key, Receipt> receipts = new LinkedHashMap<>();

    private static boolean follows(Receipt previous, Request next, Instant start) {
        if (previous == null || previous.ended.isAfter(start)) return false;
        Request first = previous.request;
        return first.owner.equals(next.owner) && first.paper.equals(next.paper) && first.step == next.step
                && first.taskId.equals(next.taskId) && !first.requestId.equals(next.requestId)
                && first.role.equals(next.role) && first.model.equals(next.model);
    }

    // Validate in stored order, even at equal timestamps. A later usage report may have resolved
    // the predecessor, so its current outcome cannot identify a reconnect on recovery.
    static void validateLinks(Iterable<Receipt> history) {
        var parents = new HashMap<Key, Receipt>();
        for (Receipt row : history) {
            if (row.reconnectOf != null) parents.put(row.request.previous(row.reconnectOf), null);
        }
        if (parents.isEmpty()) return;
        for (Receipt row : history) {
            if (row.reconnectOf != null) {
                var previous = parents.remove(row.request.previous(row.reconnectOf));
                if (!follows(previous, row.request, row.started)) {
                    throw new IllegalArgumentException("Invalid research reconnect");
                }
            }
            parents.replace(row.request.key(), row);
        }
    }

    private static final class Meter {
        int requests;
        int active;
        Duration elapsed = Duration.ZERO;
        Instant since;

        Duration used(Instant now) {
            return active == 0 ? elapsed : elapsed.plus(Duration.between(since, now));
        }
    }

    /** Start with a room ceiling and no authorized papers. */
    public ResearchBudget(Limits room) {
        this(room, List.of(), Clock.systemUTC());
    }

    /**
     * Recover accounting from a saved checkpoint. Reapply explicit paper bindings and
     * scope policies before sending. No jobs or running slots are restored.
     */
    public ResearchBudget(Limits room, List<Receipt> history, Clock clock) {
        this.clock = Objects.requireNonNull(clock);
        limit(Scope.ROOM, room);
        for (Receipt receipt : history.stream().sorted(Comparator.comparing(Receipt::started)).toList()) {
            var prior = receipts.putIfAbsent(receipt.request.key(), receipt);
            if (prior != null) {
                if (!prior.equals(receipt)) {
                    throw new IllegalArgumentException("Conflicting request receipts");
                }
                continue;
            }
            if (receipt.ended.isAfter(last)) {
                last = receipt.ended;
            }
            for (Scope scope : receipt.request.scopes()) {
                Meter meter = meter(scope);
                meter.requests++;
                // While replaying in start order, since marks the end already included.
                Instant start = meter.since == null || receipt.started.isAfter(meter.since)
                        ? receipt.started : meter.since;
                if (!receipt.ended.isBefore(start)) {
                    meter.elapsed = meter.elapsed.plus(Duration.between(start, receipt.ended));
                    meter.since = receipt.ended;
                }
            }
        }
        validateLinks(receipts.values());
    }

    /** Explicit player-approved binding or migration. An active paper must first settle. */
    public synchronized void bind(String paper, Owner owner) {
        if (meter(Scope.paper(paper)).active > 0 && !owner.equals(bindings.get(paper))) {
            throw new IllegalStateException("Paper has active requests");
        }
        bindings.put(paper, Objects.requireNonNull(owner));
    }

    /** Update a ceiling without resetting history or killing running operations. */
    public synchronized void limit(Scope scope, Limits value) {
        limits.put(Objects.requireNonNull(scope), Objects.requireNonNull(value));
    }

    /**
     * Change just the concurrency ceiling, even while workers are running. A reduction
     * below current occupancy blocks new sends until enough existing permits settle.
     * Unconfigured scopes still use the room's request and duration ceilings.
     */
    public synchronized void limitConcurrency(Scope scope, int concurrent) {
        Limits current = limits.get(Objects.requireNonNull(scope));
        limit(scope, current == null
                ? new Limits(concurrent, Integer.MAX_VALUE, Duration.ofSeconds(Long.MAX_VALUE))
                : new Limits(concurrent, current.requests, current.time));
    }

    /** Check one scope without scanning receipts or reserving a send. Dispatch rechecks all scopes. */
    public synchronized boolean available(Scope scope) {
        Limits cap = limits.get(Objects.requireNonNull(scope));
        if (cap == null) return true;
        Meter meter = meter(scope);
        return meter.active < cap.concurrent && meter.requests < cap.requests && meter.used(now()).compareTo(cap.time) < 0;
    }

    /** Atomically admit a single send across all four scopes or fail without a reservation. */
    public synchronized Permit begin(Request request) throws Denied {
        return begin(request, null);
    }

    /** Only the original local permit can link the next POST. Each POST consumes one local request. */
    public synchronized Permit begin(Request request, Permit previous) throws Denied {
        if (!request.owner.equals(bindings.get(request.paper))) {
            throw new Denied(Reason.OWNER, Scope.paper(request.paper));
        }
        Key key = request.key();
        if (running.containsKey(key) || receipts.containsKey(key)) {
            throw new Denied(Reason.DUPLICATE, Scope.registration(key.registration));
        }
        Instant now = now();
        UUID reconnectOf = previous == null ? null : previous.predecessor(this, request, now);
        List<Scope> scopes = request.scopes();
        // Completing a worker frees a slot, but never refunds earlier attempts or time.
        // Check all ceilings before telling the caller to wait for concurrency.
        Scope occupied = null;
        for (Scope scope : scopes) {
            Limits cap = limits.get(scope);
            if (cap == null) {
                continue;
            }
            Meter meter = meter(scope);
            if (occupied == null && meter.active >= cap.concurrent) {
                occupied = scope;
            }
            if (meter.requests >= cap.requests) {
                throw new Denied(Reason.REQUESTS, scope);
            }
            if (meter.used(now).compareTo(cap.time) >= 0) {
                throw new Denied(Reason.TIME, scope);
            }
        }
        if (occupied != null) {
            throw new Denied(Reason.CONCURRENCY, occupied);
        }
        for (Scope scope : scopes) {
            Meter meter = meter(scope);
            meter.requests++;
            if (meter.active++ == 0) {
                meter.since = now;
            }
        }
        if (previous != null) previous.reconnected = true;
        var permit = new Permit(request, now, reconnectOf);
        running.put(key, permit);
        return permit;
    }

    /** A single-use send. Close in a finally block to release capacity even on an unknown outcome. */
    public final class Permit implements AutoCloseable {
        private final Request request;
        private final Instant started;
        private final UUID reconnectOf;
        private boolean reconnected;

        private Permit(Request request, Instant started, UUID reconnectOf) {
            this.request = request;
            this.started = started;
            this.reconnectOf = reconnectOf;
        }

        private UUID predecessor(ResearchBudget target, Request next, Instant now) {
            if (target != ResearchBudget.this || reconnected) {
                throw new IllegalArgumentException("Invalid research reconnect");
            }
            var prior = receipts.get(request.key());
            if (!follows(prior, next, now)
                    || prior.usage.outcome != Outcome.UNKNOWN && prior.usage.outcome != Outcome.FAILED) {
                throw new IllegalArgumentException("Invalid research reconnect");
            }
            UUID id = UUID.fromString(request.requestId);
            if (!request.requestId.equals(id.toString())) throw new IllegalArgumentException("Invalid research reconnect");
            return id;
        }

        /** Use as the worker timeout. Recheck at safe points after limit changes. */
        public Duration remaining() {
            synchronized (ResearchBudget.this) {
                if (!running.containsKey(request.key())) {
                    return Duration.ZERO;
                }
                Instant now = now();
                Duration time = limits.get(Scope.ROOM).time;
                for (Scope scope : request.scopes()) {
                    Limits cap = limits.get(scope);
                    if (cap != null) {
                        Duration remaining = cap.time.minus(meter(scope).used(now));
                        if (remaining.compareTo(time) < 0) {
                            time = remaining;
                        }
                    }
                }
                return time.isNegative() ? Duration.ZERO : time;
            }
        }

        /** Record a single final receipt. Duplicate delivery does not consume another slot. */
        public boolean finish(Usage usage) {
            return settle(request, usage);
        }

        @Override
        public void close() {
            finish(UNKNOWN);
        }
    }

    /**
     * Settle a live send or fill missing fields of its exact receipt, including after restart.
     * Repeated or contradictory reports do not change counters, release slots or reset limits.
     */
    public synchronized boolean settle(Request request, Usage usage) {
        Objects.requireNonNull(usage);
        Key key = request.key();
        Permit permit = running.get(key);
        if (permit == null) {
            Receipt prior = receipts.get(key);
            if (prior == null || !request.equals(prior.request)) return false;
            Usage reconciled = prior.usage.completeWith(usage);
            if (prior.usage.equals(reconciled)) return false;
            receipts.put(key, new Receipt(request, prior.started, prior.ended, reconciled, prior.reconnectOf));
            return true;
        }
        if (!request.equals(permit.request)) {
            return false;
        }
        Instant end = now();
        running.remove(key);
        for (Scope scope : request.scopes()) {
            Meter meter = meter(scope);
            if (--meter.active == 0) {
                meter.elapsed = meter.elapsed.plus(Duration.between(meter.since, end));
            }
        }
        receipts.put(key, new Receipt(request, permit.started, end, usage, permit.reconnectOf));
        return true;
    }

    /** Snapshot for the local journal. Interrupted sends retain their IDs and measured time only. */
    public synchronized List<Receipt> checkpoint() {
        var snapshot = new ArrayList<>(receipts.values());
        Instant cutoff = now();
        for (Permit permit : running.values()) {
            snapshot.add(new Receipt(permit.request, permit.started, cutoff, UNKNOWN, permit.reconnectOf));
        }
        return List.copyOf(snapshot);
    }

    /** Current local usage. This API exposes no estimate of subscription balance. */
    public synchronized Summary summary(Scope scope) {
        Meter meter = meter(Objects.requireNonNull(scope));
        int failed = 0, unresolved = 0, missingInputs = 0, missingOutputs = 0;
        long inputs = 0, outputs = 0;
        for (Receipt receipt : receipts.values()) {
            if (!scope.includes(receipt.request)) {
                continue;
            }
            Usage usage = receipt.usage;
            switch (usage.outcome) {
                case REJECTED, FAILED -> failed++;
                case UNKNOWN -> unresolved++;
                case COMPLETED -> { }
            }
            if (usage.inputTokens < 0) {
                missingInputs++;
            } else {
                inputs = addTokens(inputs, usage.inputTokens);
            }
            if (usage.outputTokens < 0) {
                missingOutputs++;
            } else {
                outputs = addTokens(outputs, usage.outputTokens);
            }
        }
        return new Summary(meter.active, meter.requests, failed, unresolved, meter.used(now()),
                inputs, outputs, missingInputs, missingOutputs);
    }

    private static long addTokens(long total, long amount) {
        return total < 0 || amount > Long.MAX_VALUE - total ? -1 : total + amount;
    }

    private Meter meter(Scope scope) {
        return meters.computeIfAbsent(scope, ignored -> new Meter());
    }

    private Instant now() {
        Instant current = clock.instant();
        // Restored receipts may end after a corrected system clock. Keep the recorded
        // intervals ordered, but charge new work immediately, even before the clock catches up.
        if (running.isEmpty()) {
            if (current.isAfter(last)) last = current;
        } else if (current.isAfter(sampled)) {
            last = last.plus(Duration.between(sampled, current));
        }
        sampled = current;
        return last;
    }

    private static void requireId(String value) {
        if (value.isBlank()) {
            throw new IllegalArgumentException("Missing budget identifier");
        }
    }
}
