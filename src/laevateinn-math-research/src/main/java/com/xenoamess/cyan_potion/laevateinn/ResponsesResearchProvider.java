package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable.Issue;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;

import java.io.IOException;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Each session owns one metered Responses call on the approved registration. */
final class ResponsesResearchProvider implements ResearchProvider {
    // Opt into the transport's idle checks. Only a verified final response may reach the workflow.
    private static final ResponseActivity MONITOR = new ResponseActivity() {
        @Override public void activity(Phase phase) { }
        @Override public void accept(String preview) { }
    };

    private final Advisor advisor;
    private final UUID owner;

    ResponsesResearchProvider(Advisor advisor, UUID owner) {
        this.advisor = Objects.requireNonNull(advisor);
        this.owner = Objects.requireNonNull(owner);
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
                var choice = new Advisor.Choice(request.model(), request.effort());
                var remaining = control.check();
                synchronized (this) {
                    if (closed) throw new Unavailable(Delivery.REJECTED);
                }
                var round = advisor.executeMeteredRound(owner, request.message(), request.search(),
                        MONITOR, choice, remaining);
                return new Result(round.text(), round.searchSources(), round.inputTokens(), round.outputTokens());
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
