package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;

import java.io.IOException;
import java.time.Duration;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** One workflow turn. Only the direct transport may reserve additional POSTs. */
final class StudioToolPosts implements ResearchProvider.Posts, AutoCloseable {
    private enum State { POST, TOOL, CLOSED }
    private final BooleanSupplier valid;
    private final BooleanSupplier continuation;
    private final boolean toolsEnabled;
    private StudioBudget.Ticket ticket;
    private State state = State.POST;
    private Delivery previous = Delivery.REJECTED;
    private int reconnects;

    StudioToolPosts(StudioBudget.Ticket first, BooleanSupplier valid, boolean tools) {
        this(first, valid, tools, null, () -> true);
    }

    StudioToolPosts(StudioBudget.Ticket first, BooleanSupplier valid, ResearchTools tools) {
        this(first, valid, tools, () -> true);
    }

    StudioToolPosts(StudioBudget.Ticket first, BooleanSupplier valid, ResearchTools tools, BooleanSupplier continuation) {
        this(first, valid, tools != null, tools, continuation);
    }

    private StudioToolPosts(StudioBudget.Ticket first, BooleanSupplier valid, boolean enabled, ResearchTools grant,
                            BooleanSupplier continuation) {
        first.bindTools(grant);
        this.ticket = first;
        this.continuation = continuation;
        this.toolsEnabled = enabled;
        this.valid = enabled ? () -> valid.getAsBoolean() && first.permitsTools() : valid;
    }

    ResearchProvider.Control control(StudioExecution.Mode mode) {
        return mode == StudioExecution.Mode.DIRECT
                ? new ResearchProvider.Control(valid, this::remaining, this, continuation)
                : new ResearchProvider.Control(valid, ticket::remaining, null, continuation);
    }

    synchronized int reconnects() { return reconnects; }

    private synchronized Duration remaining() {
        return state == State.POST ? ticket.remaining() : Duration.ZERO;
    }

    private void checkGrant() throws Unavailable, InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (!valid.getAsBoolean()) throw new Unavailable(Delivery.REJECTED);
        if (!continuation.getAsBoolean()) throw Unavailable.withdrawn();
    }

    @Override public synchronized void beforeTool(long inputTokens, long outputTokens)
            throws Unavailable, InterruptedException {
        if (!toolsEnabled || state != State.POST) throw new Unavailable(Delivery.REJECTED);
        // The response is complete even if authorization changed in the meantime.
        ticket.finish(new Usage(Outcome.COMPLETED, inputTokens, outputTokens));
        previous = Delivery.ACCEPTED;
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
        return reserve();
    }

    @Override public synchronized UUID reconnect(boolean accepted) throws Unavailable, InterruptedException {
        if (state != State.POST) throw new Unavailable(Delivery.REJECTED);
        ticket.finish(accepted ? Outcome.FAILED : Outcome.UNKNOWN);
        previous = accepted ? Delivery.ACCEPTED : Delivery.UNKNOWN;
        UUID request = reserve();
        reconnects++;
        return request;
    }

    private UUID reserve() throws Unavailable, InterruptedException {
        // A failed admission cannot be retried by calling either callback again.
        boolean tool = state == State.TOOL;
        state = State.CLOSED;
        checkGrant();
        UUID request = UUID.randomUUID();
        try {
            ticket = tool ? ticket.continuation(request) : ticket.reconnect(request);
        } catch (IOException denied) {
            // An unresolved POST must still block replay, even when no new slot is available.
            if (previous == Delivery.UNKNOWN) throw new Unavailable(Delivery.UNKNOWN);
            throw Unavailable.budget(previous);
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
        if (failure.delivery() != Delivery.REJECTED || previous == Delivery.REJECTED) return failure;
        if (previous == Delivery.UNKNOWN) return Unavailable.unconfirmed(failure.issue());
        if (failure.budgetLimited()) return Unavailable.budget(Delivery.ACCEPTED);
        if (failure.rateLimited()) return Unavailable.rateLimited(Delivery.ACCEPTED);
        return Unavailable.accepted(failure.issue());
    }

    @Override public synchronized void close() {
        if (state == State.POST) ticket.close();
        state = State.CLOSED;
    }
}
