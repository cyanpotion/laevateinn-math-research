package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Delivery;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable.Issue;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;

/** One pinned, read-only native process per approved research request. */
final class CodexResearchProvider implements ResearchProvider {
    private static final Duration LIMIT = Duration.ofMinutes(30);

    @FunctionalInterface
    interface Binding {
        ResearchAgent bind(Request request) throws IOException;
    }

    private final Binding binding;
    private final NetworkProxy network;
    private final boolean webSearch;

    CodexResearchProvider(Advisor advisor, UUID owner, CodexRuntime runtime, Path stateRoot, NetworkProxy network) {
        this(advisor, owner, runtime, stateRoot, network, false);
    }

    CodexResearchProvider(Advisor advisor, UUID owner, CodexRuntime runtime, Path stateRoot, NetworkProxy network,
                          boolean webSearch) {
        this(request -> advisor.codex(owner, runtime.verified(), stateRoot, request.id(),
                new Advisor.Choice(request.model(), request.effort()), request.search()), network, webSearch);
    }

    CodexResearchProvider(Binding binding, NetworkProxy network) {
        this(binding, network, false);
    }

    CodexResearchProvider(Binding binding, NetworkProxy network, boolean webSearch) {
        this.binding = binding;
        this.network = network;
        this.webSearch = webSearch;
    }

    @Override public String id() { return "openai.codex"; }
    @Override public String label() { return "原版 Codex " + CodexAppServer.REQUIRED_VERSION; }
    @Override public Set<Capability> capabilities() {
        return webSearch ? Set.of(Capability.LIVE_STEER, Capability.WEB_SEARCH) : Set.of(Capability.LIVE_STEER);
    }

    @Override public Session open(Request request) throws Unavailable {
        if (request.search() && !webSearch) throw new Unavailable(Delivery.REJECTED);
        return new Turn(request);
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
                case DISCONNECTED, CLOSED -> Issue.DISCONNECTED;
                case WRITE_FAILED -> Issue.CONNECTION;
                case MISMATCH, OVERFLOW, MALFORMED -> Issue.PROTOCOL;
                case REJECTED -> Issue.UNKNOWN;
            };
            case ResearchAgent.FailureDiagnostic.Turn turn -> switch (turn.connection()) {
                case STREAM_DISCONNECTED -> Issue.DISCONNECTED;
                case HTTP_CONNECTION, STREAM_CONNECTION -> Issue.CONNECTION;
                case ATTEMPTS_EXHAUSTED -> Issue.SERVICE;
                case NONE -> turn.kind() == CodexAppServer.FailureKind.TEMPORARY ? Issue.SERVICE : Issue.UNKNOWN;
            };
        };
    }

    private record Active(ResearchAgent agent, Control control) {}

    private final class Turn implements Session {
        private final Request request;
        private volatile Active active;
        private volatile boolean closed;
        private Thread worker;
        private Unavailable denied;

        Turn(Request request) { this.request = request; }

        private Duration check(Control control) throws Unavailable {
            Duration remaining = control.check();
            if (closed || Thread.currentThread().isInterrupted()) throw new Unavailable(Delivery.REJECTED);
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

        @Override public Result execute(Control control) throws Unavailable, InterruptedException {
            synchronized (this) {
                if (closed || worker != null) throw new Unavailable(Delivery.REJECTED);
                worker = Thread.currentThread();
            }
            try {
                check(control);
                try (var agent = binding.bind(request)) {
                    agent.useNetwork(network);
                    try {
                        agent.verifyBeforeSend(() -> beforeSend(control));
                    } catch (IllegalStateException revoked) {
                        // Logout can close the registered handle before its first use.
                        throw new Unavailable(Delivery.REJECTED);
                    }
                    synchronized (this) {
                        if (closed) throw new Unavailable(Delivery.REJECTED);
                        active = new Active(agent, control);
                    }
                    Duration remaining = check(control);
                    var reply = agent.executeMeteredRound(request.message(),
                            remaining.compareTo(LIMIT) < 0 ? remaining : LIMIT, ignored -> {}, request.tools(),
                            request.stageReply());
                    return new Result(reply.text(), request.search() ? reply.searchSources() : List.of(),
                            reply.inputTokens(), reply.outputTokens());
                }
            } catch (Unavailable stopped) {
                throw stopped;
            } catch (ResearchAgent.RoundFailure failure) {
                if (denied != null) throw denied;
                var delivery = Delivery.valueOf(failure.delivery().name());
                if (failure.rateLimited()) throw Unavailable.rateLimited(delivery);
                if (delivery == Delivery.UNKNOWN) throw Unavailable.unconfirmed(issue(failure.diagnostic()));
                if (delivery == Delivery.ACCEPTED) {
                    var issue = issue(failure.diagnostic());
                    if (failure.inputTokens() >= 0 && failure.outputTokens() >= 0) {
                        throw Unavailable.withheld(failure.inputTokens(), failure.outputTokens(), issue);
                    }
                    throw Unavailable.accepted(issue);
                }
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

        @Override public void steer(String text) throws IOException {
            steerConfirmed(text);
        }

        @Override public boolean steerConfirmed(String text) throws IOException {
            var current = active;
            if (request.independent() || current == null || !current.agent().running()) return false;
            check(current.control());
            if (current != active || !current.agent().running()) return false;
            // ResearchAgent verifies the grant and the original turn's acknowledgement before returning.
            current.agent().steer(text);
            return !closed && current == active;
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
