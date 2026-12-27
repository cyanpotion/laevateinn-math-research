package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;

/** Pin a player's delegation to the approved registration, live login, model and manuscript. */
final class StudioChannel implements ResearchPilot.Channel {
    private final Advisor advisor;
    private final StudioBudget budget;
    private final Profile owner;
    private final String model, effort, id;
    private final Path profile;
    private final int target;
    private final CodexRuntime codex;
    private volatile boolean closed;
    private volatile ResearchAgent live;
    private volatile ResearchAgent running;
    private Thread transport;

    StudioChannel(Advisor advisor, CodexRuntime runtime, String id, Path profile, int target, StudioBudget budget) throws IOException {
        this.budget = budget;
        this.advisor = advisor;
        this.id = id;
        this.profile = profile;
        this.target = target;
        owner = advisor.profiles().stream().filter(Profile::selected).findFirst().orElseThrow(IOException::new);
        model = advisor.model();
        effort = advisor.effort();
        codex = runtime.installed() ? runtime : null;
    }

    String description() {
        return model + " · " + effort + (codex == null ? " · Responses" : " · 原版 Codex 0.180.0 与 Responses");
    }

    @Override public boolean valid() {
        try {
            return !closed && owner.identity().isPresent() && advisor.planEnabled()
                    && model.equals(advisor.model()) && effort.equals(advisor.effort())
                    && StudioGoal.target(profile, id) == target
                    && advisor.profiles().stream().anyMatch(p -> p.id().equals(owner.id()) && p.selected()
                    && !p.usageLimited() && owner.identity().get() == p.identity().orElse(null));
        } catch (IOException invalid) {
            return false;
        }
    }

    @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
            throws IOException, InterruptedException {
        if (!valid()) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
        StudioBudget.Ticket ticket;
        try {
            ticket = budget.begin(owner.id(), id, step, independent, model, request);
        } catch (IOException unavailable) {
            throw ResearchPilot.Unavailable.budget();
        }
        try (ticket) {
            try {
                String result = deliver(request, message, search, independent, ticket);
                if (!search && codex != null) ticket.finish(Outcome.COMPLETED);
                return result;
            } catch (ResearchPilot.Unavailable failure) {
                ticket.finish(switch (failure.delivery()) {
                    case UNKNOWN -> Outcome.UNKNOWN;
                    case ACCEPTED -> Outcome.FAILED;
                    case REJECTED -> Outcome.REJECTED;
                });
                throw failure;
            }
        }
    }

    private String deliver(UUID request, Message message, boolean search, boolean independent,
                           StudioBudget.Ticket ticket) throws IOException, InterruptedException {
        if (ticket.remaining().isZero()) throw ResearchPilot.Unavailable.budget();
        if (!valid()) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
        if (search || codex == null) {
            synchronized (this) {
                if (closed) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                transport = Thread.currentThread();
            }
            try {
                if (!valid()) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                var metered = advisor.executeMeteredRound(owner.id(), message, search, ignored -> { });
                ticket.finish(new com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage(
                        Outcome.COMPLETED, metered.inputTokens(), metered.outputTokens()));
                return metered.text();
            } catch (Advisor.RoundFailure failure) {
                throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.valueOf(failure.delivery().name()));
            } finally {
                synchronized (this) { transport = null; }
            }
        }
        ResearchAgent agent;
        try {
            agent = advisor.codex(owner.id(), codex.verified(), profile.resolve("research-runs").resolve(id), request);
        } catch (IOException failure) {
            throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
        }
        try (agent) {
            running = agent;
            if (!independent) live = agent;
            if (!valid()) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
            Duration remaining = ticket.remaining();
            if (remaining.isZero()) throw ResearchPilot.Unavailable.budget();
            var timeout = Duration.ofMinutes(30);
            return agent.executeRound(message, remaining.compareTo(timeout) < 0 ? remaining : timeout, ignored -> { });
        } catch (ResearchAgent.RoundFailure failure) {
            throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.valueOf(failure.delivery().name()));
        } finally {
            live = null;
            running = null;
        }
    }

    @Override public void steer(String text) {
        ResearchAgent current = live;
        if (current == null || !current.running()) return;
        Thread.startVirtualThread(() -> {
            if (current != live || !valid()) return;
            try {
                current.steer(text);
            } catch (IOException | IllegalStateException ended) {
                // The instruction is already durable and the next round will receive it.
            }
        });
    }

    @Override public void close() {
        synchronized (this) {
            closed = true;
            if (transport != null && transport != Thread.currentThread()) transport.interrupt();
        }
        var active = running;
        if (active != null) active.close();
    }
}
