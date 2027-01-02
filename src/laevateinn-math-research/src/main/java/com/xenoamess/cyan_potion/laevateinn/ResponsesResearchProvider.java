package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable.Issue;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseQuestions;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.StreamObserver;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.StreamStop;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** One isolated research round on the approved registration, with a separate ticket for each POST. */
final class ResponsesResearchProvider implements ResearchProvider {
    private static final UUID NIL = new UUID(0, 0);

    // Bind each POST to its own budget entry. Stream fragments never enter the workflow.
    static final class Monitor implements StreamObserver, AutoCloseable {
        private final Path profile;
        private final boolean stageReply;
        private final boolean mayCarryDraft;
        private final Consumer<String> activity;
        private final Control control;
        private final ResponseQuestions.Channel questions;
        private final Set<UUID> used = new HashSet<>();
        private UUID id;
        private Receipt latest;
        private StreamStop stop;
        private long attempted;
        private boolean dirty;
        private Unavailable blocked;
        private boolean withdrawn;
        private String searchDraft;

        Monitor(Path profile, UUID id) {
            this(profile, id, null, NIL, null, null, null);
        }

        private Monitor(Path profile, UUID id, Request request, UUID owner, Control control, Consumer<String> activity,
                        ResponseQuestions.Channel channel) {
            this.questions = channel == null || request == null || request.independent() || request.tools() == null
                    || request.tools().readOnlyReview() || !request.stageReply() || control.posts() == null ? null
                    : channel.guarded(() -> {
                        if (!control.valid().getAsBoolean() || !mayContinue()) throw Unavailable.withdrawn();
                    });
            this.profile = profile;
            this.id = id;
            this.stageReply = request != null && request.stageReply();
            this.activity = stageReply && !request.independent() ? activity : null;
            this.mayCarryDraft = stageReply && !request.independent() && request.searchMode() == WebSearch.REQUIRED;
            this.control = control;
            used.add(owner);
            used.add(NIL);
            used.add(id);
        }

        @Override public ResponseQuestions.Channel questions() { return questions; }
        @Override public boolean stageReply() { return stageReply; }
        @Override public UUID clientRequestId() { return id; }
        @Override public void activity(Phase phase) { }
        @Override public void accept(String preview) { }

        @Override public void chatActivity(String action, String detail) {
            if (activity != null) StudioResearchPreview.show(activity, action, detail);
        }

        private boolean mayContinue() {
            if (!control.continuation().getAsBoolean()) withdrawn = true;
            return !withdrawn;
        }

        @Override public void withheldSearchDraft(String text) {
            if (mayCarryDraft) searchDraft = text;
        }

        private Unavailable attachDraft(Unavailable failure) {
            String draft = searchDraft;
            searchDraft = null;
            return draft != null && !Thread.currentThread().isInterrupted() && control.valid().getAsBoolean()
                    ? failure.withSearchDraft(draft) : failure;
        }

        private void switchRequest(UUID next) throws Unavailable {
            if (next == null || !used.add(next)) throw new Unavailable(Delivery.REJECTED);
            id = next;
            searchDraft = null;
            latest = null;
            stop = null;
            attempted = 0;
            dirty = false;
        }

        @Override public UUID beforeReconnect(UUID current, boolean accepted)
                throws IOException, InterruptedException {
            close();
            try {
                if (control == null || !id.equals(current)) throw new Unavailable(Delivery.REJECTED);
                control.check();
                if (!mayContinue()) throw Unavailable.withdrawn();
            } catch (Unavailable stop) {
                // The interrupted POST is still open until its budget owner takes it back.
                blocked = accepted && stop.budgetLimited() ? Unavailable.budget(Delivery.ACCEPTED)
                        : new Unavailable(accepted ? Delivery.ACCEPTED : Delivery.UNKNOWN);
                throw blocked;
            }
            if (control.posts() == null) return current;
            try {
                switchRequest(control.posts().reconnect(accepted));
                control.check();
                return id;
            } catch (Unavailable stop) {
                blocked = stop;
                throw stop;
            }
        }

        Advisor.ToolBudget continuations() throws Unavailable {
            if (control.posts() == null) throw new Unavailable(Delivery.REJECTED);
            int maximum = control.posts().maxRequests();
            if (maximum <= 0) throw Unavailable.budget();
            return new Advisor.ToolBudget() {
                @Override public int maxRequests() { return maximum; }

                @Override public void beforeTool(long input, long output) throws IOException, InterruptedException {
                    close();
                    try {
                        control.posts().beforeTool(input, output);
                        if (!control.valid().getAsBoolean()) throw new Unavailable(Delivery.REJECTED);
                    } catch (Unavailable stop) {
                        blocked = stop;
                        throw stop;
                    }
                }

                @Override public Advisor.Reservation next() throws IOException, InterruptedException {
                    try {
                        if (!control.valid().getAsBoolean()) throw new Unavailable(Delivery.REJECTED);
                        if (!mayContinue()) throw Unavailable.withdrawn();
                        switchRequest(control.posts().next());
                        return new Advisor.Reservation(id, control.check());
                    } catch (Unavailable stop) {
                        blocked = stop;
                        throw stop;
                    }
                }
            };
        }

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

        @Override public void stopped(StreamStop value) {
            if (profile == null || !id.equals(value.request())) return;
            stop = value;
            dirty = true;
        }

        private void save() {
            try {
                if (latest == null) {
                    BudgetLog.checkpointResponseStop(profile, stop);
                } else {
                    attempted = latest.sequenceNumber();
                    BudgetLog.checkpointResponse(profile, latest, stop);
                }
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
    private final ResponseQuestions.Channel questions;

    ResponsesResearchProvider(Advisor advisor, UUID owner) {
        this(advisor, owner, null);
    }

    ResponsesResearchProvider(Advisor advisor, UUID owner, Path profile) {
        this(advisor, owner, profile, null);
    }

    ResponsesResearchProvider(Advisor advisor, UUID owner, Path profile, ResponseQuestions.Channel questions) {
        this.questions = questions;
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
            return execute(control, null);
        }

        @Override public Result execute(Control control, Consumer<String> activity) throws IOException, InterruptedException {
            synchronized (this) {
                if (closed || worker != null) throw new Unavailable(Delivery.REJECTED);
                worker = Thread.currentThread();
            }
            var monitor = new Monitor(profile, request.id(), request, owner, control, activity, questions);
            try (monitor) {
                if (owner.equals(request.id()) || NIL.equals(request.id())) throw new Unavailable(Delivery.REJECTED);
                var choice = new Advisor.Choice(request.model(), request.effort());
                var remaining = control.check();
                synchronized (this) {
                    if (closed) throw new Unavailable(Delivery.REJECTED);
                }
                var posts = request.tools() == null ? null : monitor.continuations();
                var round = advisor.executeMeteredRound(owner, request.message(), request.searchMode(),
                        monitor, choice, remaining, request.tools(), posts, monitor::mayContinue);
                return new Result(round.text(), round.searchSources(), round.inputTokens(), round.outputTokens());
            } catch (Advisor.RoundFailure failure) {
                // Advisor sanitizes service errors. Keep only the original local admission decision.
                if (monitor.blocked != null) throw monitor.blocked;
                var delivery = Delivery.valueOf(failure.delivery().name());
                if (monitor.withdrawn && delivery == Delivery.REJECTED) throw Unavailable.withdrawn();
                var issue = Issue.valueOf(failure.diagnostic().name());
                if (delivery == Delivery.ACCEPTED && failure.inputTokens() >= 0 && failure.outputTokens() >= 0) {
                    if (failure.budgetLimited()) throw Unavailable.budget(failure.inputTokens(), failure.outputTokens());
                    throw monitor.attachDraft(Unavailable.withheld(failure.inputTokens(), failure.outputTokens(), issue));
                }
                if (delivery != Delivery.UNKNOWN && failure.budgetLimited()) throw Unavailable.budget(delivery);
                if (delivery != Delivery.UNKNOWN && failure.rateLimited() && !failure.usageLimited()) {
                    throw Unavailable.rateLimited(delivery);
                }
                throw switch (delivery) {
                    case UNKNOWN -> Unavailable.unconfirmed(issue);
                    case ACCEPTED -> monitor.attachDraft(Unavailable.accepted(issue));
                    case REJECTED -> issue == Issue.INPUT_TOO_LONG
                            ? Unavailable.rejected(issue) : new Unavailable(delivery);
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
