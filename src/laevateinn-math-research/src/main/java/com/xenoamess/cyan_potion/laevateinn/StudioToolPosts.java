package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;

import java.io.IOException;
import java.time.Duration;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** One direct tool exchange. The workflow owns one turn, the budget owns each POST. */
final class StudioToolPosts implements ResearchProvider.Posts, AutoCloseable {
    private enum State { POST, TOOL, CLOSED }
    private final BooleanSupplier valid;
    private StudioBudget.Ticket ticket;
    private State state = State.POST;
    private boolean accepted;

    StudioToolPosts(StudioBudget.Ticket first, BooleanSupplier valid) {
        this.ticket = first;
        this.valid = valid;
    }

    ResearchProvider.Control control() {
        return new ResearchProvider.Control(valid, this::remaining, this);
    }

    private synchronized Duration remaining() {
        return state == State.POST ? ticket.remaining() : Duration.ZERO;
    }

    private void checkGrant() throws Unavailable, InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (!valid.getAsBoolean()) throw new Unavailable(Delivery.REJECTED);
    }

    @Override public synchronized void beforeTool(long inputTokens, long outputTokens)
            throws Unavailable, InterruptedException {
        if (state != State.POST) throw new Unavailable(Delivery.REJECTED);
        // The response is complete even if authorization changed in the meantime.
        ticket.finish(new Usage(Outcome.COMPLETED, inputTokens, outputTokens));
        accepted = true;
        state = State.CLOSED;
        checkGrant();
        try {
            ticket.checkContinuation();
        } catch (IOException denied) {
            throw Unavailable.budget(Delivery.ACCEPTED);
        }
        state = State.TOOL;
    }

    @Override public synchronized UUID next() throws Unavailable, InterruptedException {
        if (state != State.TOOL) throw new Unavailable(Delivery.REJECTED);
        // A failed continuation cannot be retried by calling this callback again.
        state = State.CLOSED;
        checkGrant();
        UUID request = UUID.randomUUID();
        try {
            ticket = ticket.continuation(request);
        } catch (IOException denied) {
            throw Unavailable.budget(Delivery.ACCEPTED);
        }
        state = State.POST;
        return request;
    }

    synchronized void finish(Usage usage) throws Unavailable {
        if (state != State.POST) throw new Unavailable(Delivery.ACCEPTED);
        ticket.finish(usage);
        state = State.CLOSED;
    }

    synchronized Unavailable failed(Unavailable failure) {
        // Account for the current POST on its own. Only the workflow outcome spans the exchange.
        if (state == State.POST) {
            Outcome outcome = switch (failure.delivery()) {
                case UNKNOWN -> Outcome.UNKNOWN;
                case ACCEPTED -> failure.inputTokens() >= 0 ? Outcome.COMPLETED : Outcome.FAILED;
                case REJECTED -> Outcome.REJECTED;
            };
            ticket.finish(new Usage(outcome, failure.inputTokens(), failure.outputTokens()));
        }
        state = State.CLOSED;
        if (!accepted || failure.delivery() != Delivery.REJECTED) return failure;
        if (failure.budgetLimited()) return Unavailable.budget(Delivery.ACCEPTED);
        if (failure.rateLimited()) return Unavailable.rateLimited(Delivery.ACCEPTED);
        return Unavailable.accepted(failure.issue());
    }

    @Override public synchronized void close() {
        if (state == State.POST) ticket.close();
        state = State.CLOSED;
    }
}
