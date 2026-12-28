package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable.Issue;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Each session owns one metered Responses call on the approved registration. */
final class ResponsesResearchProvider implements ResearchProvider {
    private static final UUID NIL = new UUID(0, 0);

    // Bind the POST to this round's budget entry. Stream fragments never enter the workflow.
    static final class Monitor implements ResponseActivity, AutoCloseable {
        private final Path profile;
        private final UUID id;
        private Receipt latest;
        private long attempted;
        private boolean dirty;

        Monitor(Path profile, UUID id) {
            this.profile = profile;
            this.id = id;
        }

        @Override public UUID clientRequestId() { return id; }
        @Override public void activity(Phase phase) { }
        @Override public void accept(String preview) { }

        @Override public void receipt(Receipt value) {
            if (profile == null || !id.equals(value.clientRequestId()) || value.responseId().isEmpty()) return;
            if (latest != null && (!latest.responseId().equals(value.responseId())
                    || latest.sequenceNumber() >= value.sequenceNumber())) return;
            boolean first = latest == null;
            latest = value;
            dirty = true;
            // A failed disk write must not turn every following delta into a synchronous retry.
            if (first || value.sequenceNumber() - 128 >= attempted) save();
        }

        private void save() {
            attempted = latest.sequenceNumber();
            try {
                BudgetLog.checkpointResponse(profile, latest);
                dirty = false;
            } catch (IOException | RuntimeException unavailable) {
                // Never change admission, usage or the result because a diagnostic is unavailable.
            }
        }

        // Advisor has joined the streaming worker before releasing its result or failure.
        @Override public void close() {
            if (!dirty) return;
            boolean interrupted = Thread.interrupted();
            try {
                save();
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    private final Advisor advisor;
    private final UUID owner;
    private final Path profile;

    ResponsesResearchProvider(Advisor advisor, UUID owner) {
        this(advisor, owner, null);
    }

    ResponsesResearchProvider(Advisor advisor, UUID owner, Path profile) {
        this.advisor = Objects.requireNonNull(advisor);
        this.owner = Objects.requireNonNull(owner);
        this.profile = profile;
    }

    @Override public String id() { return "openai.responses"; }
    @Override public String label() { return "Responses"; }
    @Override public Set<Capability> capabilities() { return Set.of(Capability.WEB_SEARCH); }

    @Override public Session open(Request request) {
        return new Round(Objects.requireNonNull(request));
    }

    private final class Round implements Session {
        private final Request request;
        private Thread worker;
        private boolean closed;

        Round(Request request) { this.request = request; }

        @Override public Result execute(Control control) throws IOException, InterruptedException {
            synchronized (this) {
                if (closed || worker != null) throw new Unavailable(Delivery.REJECTED);
                worker = Thread.currentThread();
            }
            try {
                if (owner.equals(request.id()) || NIL.equals(request.id())) throw new Unavailable(Delivery.REJECTED);
                var choice = new Advisor.Choice(request.model(), request.effort());
                var remaining = control.check();
                synchronized (this) {
                    if (closed) throw new Unavailable(Delivery.REJECTED);
                }
                try (var monitor = new Monitor(profile, request.id())) {
                    var round = advisor.executeMeteredRound(owner, request.message(), request.search(),
                            monitor, choice, remaining);
                    return new Result(round.text(), round.searchSources(), round.inputTokens(), round.outputTokens());
                }
            } catch (Advisor.RoundFailure failure) {
                var delivery = Delivery.valueOf(failure.delivery().name());
                var issue = Issue.valueOf(failure.diagnostic().name());
                if (delivery == Delivery.ACCEPTED && failure.inputTokens() >= 0 && failure.outputTokens() >= 0) {
                    throw Unavailable.withheld(failure.inputTokens(), failure.outputTokens(), issue);
                }
                if (delivery != Delivery.UNKNOWN && failure.rateLimited() && !failure.usageLimited()) {
                    throw Unavailable.rateLimited(delivery);
                }
                throw switch (delivery) {
                    case UNKNOWN -> Unavailable.unconfirmed(issue);
                    case ACCEPTED -> Unavailable.accepted(issue);
                    case REJECTED -> new Unavailable(delivery);
                };
            } finally {
                synchronized (this) {
                    worker = null;
                    closed = true;
                }
            }
        }

        @Override public synchronized void close() {
            if (closed) return;
            closed = true;
            // Detaching the worker and interrupting it share a lock so a late close cannot cancel its next turn.
            if (worker != null && worker != Thread.currentThread()) worker.interrupt();
        }
    }
}
