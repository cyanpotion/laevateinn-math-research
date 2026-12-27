package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.nio.file.Path;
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
    private final ResearchRoutes routes;
    private final NetworkProxy network;
    private final RuleLoader rules;
    private final String selectionRevision;
    private final boolean privateRules;
    private volatile boolean closed;
    private volatile ResearchRoutes.Opened active;

    StudioChannel(ResearchSession room, String id, Path profile, int target, int firstStep) throws IOException {
        this(room, id, profile, target, firstStep, null);
    }

    StudioChannel(ResearchSession room, String id, Path profile, int target, int firstStep,
                  ResearchRoutes approved) throws IOException {
        budget = room.budget;
        advisor = room.advisor;
        this.firstStep = firstStep;
        models = room.models.snapshot(room, id, firstStep);
        sameModels = () -> models.valid(room);
        this.id = id;
        this.profile = profile;
        this.target = target;
        owner = advisor.profiles().stream().filter(Profile::selected).findFirst().orElseThrow(IOException::new);
        routes = approved == null ? StudioProviders.research(room, owner.id(), profile, id) : approved;
        network = room.network;
        rules = room.notebook.rules();
        selectionRevision = rules.selectionRevision();
        privateRules = rules.isPrivate();
    }

    boolean limited() {
        return advisor.profiles().stream().anyMatch(p -> p.id().equals(owner.id()) && p.usageLimited());
    }

    String description() {
        var text = new StringBuilder(routes.description());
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
                var input = new ResearchProvider.Request(request, message, choice.slug(), choice.effort(),
                        search, independent);
                reply = deliver(input, ticket);
            } catch (ResearchPilot.Unavailable failure) {
                ticket.finish(switch (failure.delivery()) {
                    case UNKNOWN -> Outcome.UNKNOWN;
                    case ACCEPTED -> Outcome.FAILED;
                    case REJECTED -> Outcome.REJECTED;
                });
                throw failure;
            }
        }
        // Actual usage has already been recorded. A revoked grant cannot submit the answer.
        if (!valid()) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.ACCEPTED);
        return reply;
    }

    private ResearchPilot.Response deliver(ResearchProvider.Request request, StudioBudget.Ticket ticket)
            throws IOException, InterruptedException {
        var control = new ResearchProvider.Control(this::valid, ticket::remaining);
        control.check();
        try (var opened = routes.open(request)) {
            synchronized (this) {
                if (closed || active != null) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                active = opened;
            }
            try {
                var result = opened.session().execute(control);
                if (request.search() && result.searchSources().stream().noneMatch(source -> !source.isBlank())) {
                    ticket.finish(new Usage(Outcome.FAILED, result.inputTokens(), result.outputTokens()));
                    throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.ACCEPTED);
                }
                ticket.finish(new Usage(Outcome.COMPLETED, result.inputTokens(), result.outputTokens()));
                return new ResearchPilot.Response(result.text(), result.searchSources());
            } finally {
                active = null;
            }
        }
    }

    @Override public void steer(String text) {
        var current = active;
        if (current == null || !current.steerable()) return;
        Thread.startVirtualThread(() -> {
            if (!valid() || current != active) return;
            try {
                current.session().steer(text);
            } catch (IOException | IllegalStateException ended) {
                // The instruction is already durable and the next round will receive it.
            }
        });
    }

    @Override public void close() {
        ResearchRoutes.Opened current;
        synchronized (this) {
            if (closed) return;
            closed = true;
            current = active;
        }
        if (current != null) current.close();
    }
}
