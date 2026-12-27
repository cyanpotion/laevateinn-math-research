package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

/** Pin a player's delegation to the approved registration, live login, model and manuscript. */
final class StudioChannel implements ResearchPilot.Channel {
    private final Advisor advisor;
    private final StudioBudget budget;
    private final Profile owner;
    private final String id;
    private final StudioModels.Snapshot models;
    private final int firstStep;
    private final java.util.function.BooleanSupplier sameModels;
    private final Path profile;
    private final int target;
    private final CodexRuntime codex;
    private final NetworkProxy network;
    private final RuleLoader rules;
    private final String selectionRevision;
    private final boolean privateRules;
    private volatile boolean closed;
    private volatile ResearchAgent live;
    private volatile ResearchAgent running;
    private Thread transport;

    StudioChannel(ResearchSession room, String id, Path profile, int target, int firstStep) throws IOException {
        budget = room.budget;
        advisor = room.advisor;
        this.firstStep = firstStep;
        models = room.models.snapshot(room, id, firstStep);
        sameModels = () -> models.valid(room);
        this.id = id;
        this.profile = profile;
        this.target = target;
        owner = advisor.profiles().stream().filter(Profile::selected).findFirst().orElseThrow(IOException::new);
        codex = room.codex.installed() ? room.codex : null;
        network = room.network;
        rules = room.notebook.rules();
        selectionRevision = rules.selectionRevision();
        privateRules = rules.isPrivate();
    }

    boolean limited() {
        return advisor.profiles().stream().anyMatch(p -> p.id().equals(owner.id()) && p.usageLimited());
    }

    String description() {
        var text = new StringBuilder(codex == null ? "Responses" : "原版 Codex 0.180.0 与 Responses");
        text.append(privateRules ? "\n研究规范　仅使用逐段核准的私人摘录" : "\n研究规范　内置公共规范");
        for (int start = firstStep; start <= 7;) {
            var choice = models.choice(start);
            int end = start;
            while (end < 7 && choice.equals(models.choice(end + 1))) end++;
            text.append("\n第 ").append(start);
            if (end != start) text.append(" 至 ").append(end);
            text.append(" 步　").append(choice.slug()).append(" · ").append(choice.effort());
            start = end + 1;
        }
        return text.toString();
    }

    @Override public boolean valid() {
        return validWithGoal(target);
    }

    boolean validWithGoal(int expected) {
        try {
            return !closed && !network.damaged() && owner.identity().isPresent() && advisor.planEnabled()
                    && sameModels.getAsBoolean()
                    // Switching back to the same files still requires a fresh delegation.
                    && selectionRevision.equals(rules.selectionRevision())
                    && StudioGoal.target(profile, id) == expected
                    && advisor.profiles().stream().anyMatch(p -> p.id().equals(owner.id()) && p.selected()
                    && !p.usageLimited() && owner.identity().get() == p.identity().orElse(null))
                    // A second window may have paused this registration since the preview.
                    && !advisor.refreshUsagePause() && !closed;
        } catch (IOException invalid) {
            return false;
        }
    }

    @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
            throws IOException, InterruptedException {
        return sendObserved(request, message, search, independent, step).text();
    }

    @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                         boolean independent, int step)
            throws IOException, InterruptedException {
        if (!valid()) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
        var choice = models.choice(step);
        StudioBudget.Ticket ticket;
        try {
            ticket = budget.begin(owner.id(), id, step, independent, choice.slug(), request);
        } catch (IOException unavailable) {
            throw ResearchPilot.Unavailable.budget();
        }
        ResearchPilot.Response reply;
        try (ticket) {
            try {
                reply = deliver(request, message, search, independent, ticket, choice);
            } catch (ResearchPilot.Unavailable failure) {
                ticket.finish(switch (failure.delivery()) {
                    case UNKNOWN -> Outcome.UNKNOWN;
                    case ACCEPTED -> Outcome.FAILED;
                    case REJECTED -> Outcome.REJECTED;
                });
                throw failure;
            }
        }
        // Both transports have recorded the actual usage. A revoked grant cannot submit the answer.
        if (!valid()) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.ACCEPTED);
        return reply;
    }

    private ResearchPilot.Response deliver(UUID request, Message message, boolean search, boolean independent,
                           StudioBudget.Ticket ticket, Advisor.Choice choice) throws IOException, InterruptedException {
        if (ticket.remaining().isZero()) throw ResearchPilot.Unavailable.budget();
        if (!valid()) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
        if (search || codex == null) {
            synchronized (this) {
                if (closed) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                transport = Thread.currentThread();
            }
            try {
                if (!valid()) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                var remaining = ticket.remaining();
                if (!remaining.isPositive()) throw ResearchPilot.Unavailable.budget();
                var metered = advisor.executeMeteredRound(owner.id(), message, search, ignored -> { }, choice, remaining);
                ticket.finish(new com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage(
                        Outcome.COMPLETED, metered.inputTokens(), metered.outputTokens()));
                return new ResearchPilot.Response(metered.text(), metered.searchSources());
            } catch (Advisor.RoundFailure failure) {
                throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.valueOf(failure.delivery().name()));
            } finally {
                synchronized (this) { transport = null; }
            }
        }
        ResearchAgent agent;
        try {
            agent = advisor.codex(owner.id(), codex.verified(), profile.resolve("research-runs").resolve(id), request, choice);
        } catch (IOException failure) {
            throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
        }
        try (agent) {
            try {
                agent.useNetwork(network);
            } catch (IOException invalid) {
                throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
            }
            running = agent;
            if (!independent) live = agent;
            if (!valid()) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
            Duration remaining = ticket.remaining();
            if (remaining.isZero()) throw ResearchPilot.Unavailable.budget();
            var timeout = Duration.ofMinutes(30);
            var metered = agent.executeMeteredRound(message,
                    remaining.compareTo(timeout) < 0 ? remaining : timeout, ignored -> { });
            ticket.finish(new com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage(
                    Outcome.COMPLETED, metered.inputTokens(), metered.outputTokens()));
            return new ResearchPilot.Response(metered.text(), List.of());
        } catch (ResearchAgent.RoundFailure failure) {
            var delivery = ResearchPilot.Delivery.valueOf(failure.delivery().name());
            if (failure.rateLimited()) throw ResearchPilot.Unavailable.rateLimited(delivery);
            throw new ResearchPilot.Unavailable(delivery);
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
