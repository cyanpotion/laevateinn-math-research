package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable.Issue;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexCapabilities;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

/** One paper delegation. All threads persist. Only the coordinator may reuse a live thread. */
final class CodexResearchProvider implements ResearchProvider {

    @FunctionalInterface
    interface Binding {
        ResearchAgent bind(Request request) throws IOException;
    }

    @FunctionalInterface
    interface State {
        Path directory() throws IOException;
        default void followUp(UUID firstRequest, UUID request, UUID thread, UUID turn) { }
        default void archive(UUID firstRequest) { }
    }

    private final Binding binding;
    private final State state;
    private final NetworkProxy network;
    private final boolean webSearch;
    private final String approvedRoute;
    private volatile boolean ended;
    private Turn writer;
    private Idle idle;

    // No workspace handlers, approval callbacks or player messages are retained here.
    private record Scope(String model, String effort, WebSearch search, boolean proofInventory,
                         boolean proofSubmission, List<ResearchTools.Definition> definitions) { }
    private record Idle(Scope scope, ResearchAgent agent) { }

    CodexResearchProvider(Advisor advisor, UUID owner, CodexRuntime runtime, Path stateRoot, NetworkProxy network) {
        this(advisor, owner, runtime, stateRoot, network, false);
    }

    CodexResearchProvider(Advisor advisor, UUID owner, CodexRuntime runtime, Path stateRoot, NetworkProxy network,
                          boolean webSearch) {
        this(advisor, owner, runtime, () -> stateRoot, network, webSearch);
    }

    CodexResearchProvider(Advisor advisor, UUID owner, CodexRuntime runtime, State state, NetworkProxy network,
                          boolean webSearch) {
        this(request -> {
            if (state instanceof StudioProviders.Manuscript paper && !owner.equals(paper.owner()))
                throw new IOException("本篇研究授权已失效。");
            var model = advisor.modelInfo(owner, request.model()).orElse(null);
            var agent = advisor.codex(owner, runtime.verified(), state.directory(), request.id(),
                    new Advisor.Choice(request.model(), request.effort()), request.search());
            try {
                if (!request.independent() && (request.tools() == null || !request.tools().readOnlyReview())
                        && state instanceof StudioProviders.Manuscript paper) {
                    agent.useMcp(new CodexMcpServices(paper.room().profile, owner));
                    agent.capabilities(extensions(paper));
                    agent.receiveQuestions(paper.room().questions.receive(paper.room(), owner, paper.id(), paper.store()));
                }
                if (model != null && request.tools() != null) {
                    agent.useChatContext(model.contextWindow(), model.autoCompactTokenLimit());
                }
                return agent;
            } catch (RuntimeException revoked) {
                agent.close();
                throw new IOException("本篇研究授权已失效。");
            }
        }, network, webSearch, true, state);
    }

    private static CodexCapabilities extensions(StudioProviders.Manuscript paper) {
        return paper.room().extensions.capabilities(paper.owner(), paper.id(), paper.store());
    }

    CodexResearchProvider(Binding binding, NetworkProxy network) {
        this(binding, network, false);
    }

    CodexResearchProvider(Binding binding, NetworkProxy network, boolean webSearch) {
        this(binding, network, webSearch, false);
    }

    /** A generic single-request binding has no paper identity and cannot retain a coordinator. */
    CodexResearchProvider(Binding binding, NetworkProxy network, boolean webSearch, boolean paperDelegation) {
        this(binding, network, webSearch, paperDelegation, null);
    }

    CodexResearchProvider(Binding binding, NetworkProxy network, boolean webSearch, boolean paperDelegation,
                          State state) {
        this.state = state;
        this.binding = binding;
        this.network = network;
        this.webSearch = webSearch;
        approvedRoute = paperDelegation ? network.setting() : null;
    }

    @Override public String id() { return "openai.codex"; }
    @Override public String label() { return "原版 Codex " + CodexAppServer.REQUIRED_VERSION; }
    @Override public Set<Capability> capabilities() {
        return webSearch ? Set.of(Capability.LIVE_STEER, Capability.WEB_SEARCH) : Set.of(Capability.LIVE_STEER);
    }

    @Override public Session open(Request request) throws Unavailable {
        if (ended || request.search() && !webSearch) throw new Unavailable(Delivery.REJECTED);
        return new Turn(request);
    }

    private synchronized Idle take(Turn turn) throws Unavailable {
        if (ended || writer != null) throw new Unavailable(Delivery.REJECTED);
        writer = turn;
        var previous = idle;
        idle = null;
        return previous;
    }

    @Override public void close() {
        Turn running;
        Idle previous;
        synchronized (this) {
            if (ended) return;
            ended = true;
            running = writer;
            previous = idle;
            idle = null;
        }
        if (running != null) running.close();
        if (previous != null) previous.agent().close();
    }

    // A live coordinator can outlast the first Turn. Resolve the acknowledged request from its
    // current lease, without keeping the first turn's message or control in the observer.
    private void observeCoordinator(ResearchAgent agent) {
        agent.observeTurn((thread, turn) -> {
            UUID request;
            synchronized (this) {
                Active active = writer == null ? null : writer.active;
                if (active == null || active.agent() != agent) return;
                request = writer.request.id();
            }
            UUID first = agent.nativeRequest();
            if (first != null && !first.equals(request))
                state.followUp(first, request, UUID.fromString(thread), UUID.fromString(turn));
        });
    }

    private static Issue issue(ResearchAgent.FailureDiagnostic diagnostic) {
        return switch (diagnostic) {
            case ResearchAgent.FailureDiagnostic.Local local -> switch (local) {
                case DEADLINE -> Issue.DEADLINE;
                case CANCELLED -> Issue.CANCELLED;
                case OTHER -> Issue.UNKNOWN;
            };
            case ResearchAgent.FailureDiagnostic.Exchange rpc -> switch (rpc.reason()) {
                case DEADLINE -> Issue.DEADLINE;
                case PROCESS_EXITED -> Issue.CODEX_PROCESS_EXITED;
                case DISCONNECTED, CLOSED, WRITE_FAILED -> Issue.CODEX_CHANNEL;
                case MISMATCH, OVERFLOW, MALFORMED -> Issue.PROTOCOL;
                case REJECTED -> switch (rpc.rpcError()) {
                    case INPUT_TOO_LONG -> Issue.INPUT_TOO_LONG;
                    case INVALID_REQUEST -> Issue.CODEX_INVALID_REQUEST;
                    case INVALID_PARAMS -> Issue.CODEX_BAD_REQUEST;
                    case METHOD_NOT_FOUND -> Issue.CODEX_METHOD_NOT_FOUND;
                    case INTERNAL_ERROR -> Issue.CODEX_INTERNAL_ERROR;
                    case SERVER_SHUTTING_DOWN -> Issue.CODEX_SHUTTING_DOWN;
                    case OVERLOADED -> Issue.CODEX_OVERLOADED;
                    case TURN_TRANSITION -> Issue.CODEX_TURN_TRANSITION;
                    case REVIEW, COMPACT, EXPECTED_TURN_MISMATCH, NO_ACTIVE_TURN -> Issue.CODEX_NOT_STEERABLE;
                    case UNKNOWN, NONE -> Issue.CODEX_RPC_UNKNOWN;
                };
            };
            case ResearchAgent.FailureDiagnostic.Turn turn -> switch (turn.connection()) {
                case STREAM_DISCONNECTED -> Issue.DISCONNECTED;
                case HTTP_CONNECTION, STREAM_CONNECTION -> Issue.CONNECTION;
                case ATTEMPTS_EXHAUSTED -> Issue.SERVICE;
                case NONE -> switch (turn.kind()) {
                    case TEMPORARY -> Issue.SERVICE;
                    case INTERRUPTED -> Issue.CODEX_INTERRUPTED;
                    case NO_FINAL_ANSWER -> Issue.CODEX_NO_ANSWER;
                    case UNEXPECTED_TOOL -> Issue.CODEX_TOOL_EVENT;
                    case RESTRICTED -> Issue.CODEX_RESTRICTED;
                    case CONTEXT_WINDOW_EXCEEDED -> Issue.CONTEXT_WINDOW_EXCEEDED;
                    case SESSION_BUDGET -> Issue.CODEX_SESSION_BUDGET;
                    case API_KEY_SPEND_LIMIT -> Issue.CODEX_API_KEY_SPEND_LIMIT;
                    case PROJECT_SPEND_LIMIT -> Issue.CODEX_PROJECT_SPEND_LIMIT;
                    case ORGANIZATION_SPEND_LIMIT -> Issue.CODEX_ORGANIZATION_SPEND_LIMIT;
                    case GATEWAY_SPEND_LIMIT -> Issue.CODEX_GATEWAY_SPEND_LIMIT;
                    case BAD_REQUEST -> Issue.CODEX_BAD_REQUEST;
                    case ROLLBACK_FAILED -> Issue.CODEX_ROLLBACK_FAILED;
                    case SANDBOX_ERROR -> Issue.CODEX_SANDBOX_ERROR;
                    case NOT_STEERABLE -> Issue.CODEX_NOT_STEERABLE;
                    case FAILED -> Issue.CODEX_TURN_FAILED;
                    default -> Issue.UNKNOWN;
                };
            };
        };
    }

    private record Active(ResearchAgent agent, Control control) {}

    /** Observe only complete public notifications. The stage envelope is private even before parsing. */
    private record DeskPreview(Consumer<String> display) implements ResponseActivity {
        @Override public boolean stageReply() { return true; }
        @Override public void activity(Phase phase) {
            if (phase == Phase.RETRYING) display.accept("原版 Codex 正在同轮接续。");
        }
        @Override public void accept(String delta) { }

        @Override public void chatActivity(String action, String detail) {
            StudioResearchPreview.show(display, action, detail);
        }
    }

    /** Count completed web operations, including repeated opens. No review content reaches the desk. */
    private static final class ReviewProgress implements ResponseActivity {
        private final Consumer<String> display;
        private int completed, reported;

        ReviewProgress(Consumer<String> display) { this.display = display; }

        @Override public boolean stageReply() { return true; }
        @Override public void accept(String delta) { }

        @Override public void activity(Phase phase) {
            if (phase != Phase.SEARCHED) return;
            completed++;
            if (completed == 1 || completed % 10 == 0) report();
        }

        void report() {
            if (reported == completed) return;
            reported = completed;
            try {
                display.accept("独立复核 · 已完成 " + completed + " 次网页操作");
            } catch (RuntimeException ignored) {
                // A closed desk must not invalidate a completed review.
            }
        }
    }

    private final class Turn implements Session {
        private final Request request;
        private final Scope scope;
        private volatile Active active;
        private volatile boolean closed;
        private Thread worker;
        private volatile Unavailable denied;

        Turn(Request request) {
            this.request = request;
            var tools = request.tools();
            scope = approvedRoute != null && !request.independent() && request.stageReply() && tools != null
                    && !tools.readOnlyReview()
                    ? new Scope(request.model(), request.effort(), request.searchMode(), tools.proofInventory(),
                            tools.proofSubmission(), tools.definitions()) : null;
        }

        private Duration check(Control control) throws Unavailable {
            Duration remaining = control.check();
            if (ended || closed || Thread.currentThread().isInterrupted()
                    || approvedRoute != null && (network.damaged() || !approvedRoute.equals(network.setting()))) {
                throw new Unavailable(Delivery.REJECTED);
            }
            return remaining;
        }

        // A grant or time budget can expire during token refresh or native startup.
        private void beforeSend(Control control) {
            try {
                check(control);
            } catch (Unavailable stopped) {
                denied = stopped;
                throw new CancellationException();
            }
        }

        private boolean mayContinue(Control control) {
            if (control.continuation().getAsBoolean()) return true;
            // Only an unsent turn can release the reservation. A tool request already proves acceptance.
            denied = Unavailable.withdrawn();
            return false;
        }

        @Override public Result execute(Control control) throws Unavailable, InterruptedException {
            return execute(control, null);
        }

        @Override public Result execute(Control control, Consumer<String> activity)
                throws Unavailable, InterruptedException {
            synchronized (this) {
                if (closed || worker != null) throw new Unavailable(Delivery.REJECTED);
                worker = Thread.currentThread();
            }
            try {
                return dispatch(control, activity);
            } catch (Unavailable stopped) {
                throw stopped;
            } catch (ResearchAgent.RoundFailure failure) {
                var delivery = Delivery.valueOf(failure.delivery().name());
                if (denied != null && delivery == Delivery.REJECTED) throw denied;
                if (failure.rateLimited()) throw Unavailable.rateLimited(delivery);
                if (delivery == Delivery.UNKNOWN) throw Unavailable.unconfirmed(issue(failure.diagnostic()));
                if (delivery == Delivery.ACCEPTED) {
                    var issue = issue(failure.diagnostic());
                    if (failure.inputTokens() >= 0 && failure.outputTokens() >= 0) {
                        throw Unavailable.withheld(failure.inputTokens(), failure.outputTokens(), issue);
                    }
                    throw Unavailable.accepted(issue);
                }
                var cause = issue(failure.diagnostic());
                if (cause == Issue.INPUT_TOO_LONG || cause == Issue.CONTEXT_WINDOW_EXCEEDED
                        || failure.diagnostic() instanceof ResearchAgent.FailureDiagnostic.Exchange exchange
                        && exchange.rpcError().refused())
                    throw Unavailable.rejected(cause);
                throw new Unavailable(delivery);
            } catch (IOException invalid) {
                throw new Unavailable(Delivery.REJECTED);
            } finally {
                synchronized (this) {
                    worker = null;
                    active = null;
                    closed = true;
                }
            }
        }

        private Result dispatch(Control control, Consumer<String> activity) throws IOException, InterruptedException {
            var previous = scope == null ? null : take(this);
            ResearchAgent agent = previous == null ? null : previous.agent();
            boolean retain = false;
            try {
                check(control);
                if (!mayContinue(control)) throw denied;
                if (previous != null && (!scope.equals(previous.scope()) || !agent.canContinueCoordinator()
                        || state instanceof StudioProviders.Manuscript paper && !agent.accepts(extensions(paper)))) {
                    agent.close();
                    agent = null;
                }
                boolean borrowed = agent != null;
                if (agent == null) {
                    agent = binding.bind(request);
                    agent.useNetwork(network);
                    if (scope != null && state != null) observeCoordinator(agent);
                }
                var checkpoint = scope != null && state instanceof StudioProviders.Manuscript paper
                        ? CoordinatorCheckpoint.prepare(paper, request, agent, borrowed) : null;
                if (scope == null) {
                    try {
                        agent.verifyBeforeSend(() -> beforeSend(control));
                    } catch (IllegalStateException revoked) {
                        throw new Unavailable(Delivery.REJECTED);
                    }
                }
                synchronized (this) {
                    if (closed) throw new Unavailable(Delivery.REJECTED);
                    active = new Active(agent, control);
                }
                Duration remaining = check(control);
                var limit = remaining.compareTo(ResearchAgent.UNTIL_COMPLETION) < 0
                        ? remaining : ResearchAgent.UNTIL_COMPLETION;
                Consumer<String> preview = ignored -> {};
                if (activity != null && request.stageReply()) {
                    preview = request.independent() ? new ReviewProgress(activity) : new DeskPreview(activity);
                }
                var reply = scope == null
                        ? agent.executeMeteredRound(request.message(), limit, preview, request.tools(),
                                request.stageReply(), () -> mayContinue(control))
                        : agent.executeCoordinatorTurn(request.id(), request.message(), limit, request.tools(),
                                () -> beforeSend(control), borrowed, () -> mayContinue(control), preview);
                if (preview instanceof ReviewProgress review) review.report();
                var result = new Result(reply.text(), request.search() ? reply.searchSources() : List.of(),
                        reply.inputTokens(), reply.outputTokens());
                if (scope != null) {
                    boolean reusable = (request.searchMode() != WebSearch.REQUIRED || !result.searchSources().isEmpty())
                            && agent.canContinueCoordinator();
                    if (reusable && checkpoint != null) checkpoint.save(agent);
                    // Retire the old control before the next request can borrow this agent.
                    synchronized (this) {
                        if (closed || ended || Thread.currentThread().isInterrupted()) {
                            if (reply.inputTokens() >= 0 && reply.outputTokens() >= 0)
                                throw Unavailable.withheld(reply.inputTokens(), reply.outputTokens(), Issue.CANCELLED);
                            throw Unavailable.accepted(Issue.CANCELLED);
                        }
                        active = null;
                        closed = true;
                        retain = reusable;
                    }
                }
                return result;
            } finally {
                if (scope != null) {
                    synchronized (CodexResearchProvider.this) {
                        writer = null;
                        retain &= !ended;
                        if (retain) idle = new Idle(scope, agent);
                    }
                }
                if (!retain && agent != null) agent.close();
                if (state != null && agent != null && agent.nativeRequest() != null)
                    state.archive(agent.nativeRequest());
            }
        }

        @Override public void steer(String text) throws IOException {
            steerConfirmed(text);
        }

        @Override public boolean steerConfirmed(String text) throws IOException {
            var current = active;
            if (request.independent() || current == null || !current.agent().running()) return false;
            check(current.control());
            if (current != active || !current.agent().running()) return false;
            // ResearchAgent verifies the grant and the original turn's acknowledgement before returning.
            return current.agent().steerIfAllowed(scope == null ? null : request.id(), text,
                    current.control().continuation()) && !closed && current == active;
        }

        @Override public void close() {
            Active current;
            synchronized (this) {
                if (closed) return;
                closed = true;
                current = active;
                active = null;
                if (worker != null && worker != Thread.currentThread()) worker.interrupt();
            }
            if (current != null) current.agent().close();
        }
    }
}
