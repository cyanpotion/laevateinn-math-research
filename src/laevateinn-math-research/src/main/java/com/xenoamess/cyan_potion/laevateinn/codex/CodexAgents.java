package com.xenoamess.cyan_potion.laevateinn.codex;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.UsageWindows;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * Explicit player dispatch. Every child has a dedicated native process, home, thread and collector.
 * A caller gets an opaque local handle, never the ability to select an arbitrary native thread.
 */
public final class CodexAgents implements AutoCloseable {
    public enum State { STARTING, RUNNING, INTERRUPTING, INTERRUPTED, READY, FAILED, DISCONNECTED, CLOSED }
    public enum Action { SEND, INTERRUPT, RESUME, WAIT, CLOSE }
    public record View(UUID id, UUID registration, UUID paper, State state, String answer,
                       Set<Action> actions, long revision) {
        public View { actions = Set.copyOf(actions); }
        public View(UUID id, UUID registration, UUID paper, State state, String answer, Set<Action> actions) {
            this(id, registration, paper, state, answer, actions, 0);
        }
        @Override public String toString() { return "Agent[" + state + "]"; }
    }

    record Connection(CodexAppServer server, BooleanSupplier reusable) implements AutoCloseable {
        @Override public void close() { server.close(); }
    }

    @FunctionalInterface
    interface Launcher {
        Connection open(Path directory) throws IOException, InterruptedException;
    }

    private static final String RULES = """
            Work only on the player's explicit task in this conversation. You have no access to the
            main conversation, another agent, the paper workspace or independent review materials.
            Return your own final answer to the player. Do not publish, contact others or use tools.
            """;
    private final UUID registration;
    private final UUID paper;
    private final Path directory;
    private final String model;
    private final String effort;
    private final BooleanSupplier grant;
    private final Launcher launcher;
    private final ChatGptAccounts accounts;
    private final Map<UUID, Child> children = new LinkedHashMap<>();
    private final AtomicBoolean revoked = new AtomicBoolean();
    private boolean closed;

    public CodexAgents(ChatGptAccounts accounts, UUID registration, UUID paper, Path executable, Path profile,
                       NetworkProxy network, String model, String effort, BooleanSupplier authorized) throws IOException {
        this(registration, paper, profile, model, effort, bind(accounts, registration, authorized),
                nativeLauncher(accounts, registration, executable, CodexNetwork.snapshot(network)), accounts);
        requireGrant();
    }

    CodexAgents(UUID registration, UUID paper, Path profile, String model, String effort,
                BooleanSupplier grant, Launcher launcher, ChatGptAccounts accounts) {
        this.registration = Objects.requireNonNull(registration);
        this.paper = Objects.requireNonNull(paper);
        this.directory = profile.toAbsolutePath().normalize().resolve("codex-agents")
                .resolve(registration.toString()).resolve(paper.toString());
        this.model = Objects.requireNonNull(model);
        this.effort = Objects.requireNonNull(effort);
        this.grant = Objects.requireNonNull(grant);
        this.launcher = Objects.requireNonNull(launcher);
        this.accounts = accounts;
    }

    private static Account selected(ChatGptAccounts accounts, UUID registration) {
        return accounts.profiles().stream().filter(p -> p.selected() && registration.equals(p.id())
                && p.availableForNewTask()).findFirst().flatMap(ChatGptAccounts.Profile::identity).orElse(null);
    }

    private static BooleanSupplier bind(ChatGptAccounts accounts, UUID registration, BooleanSupplier authorized)
            throws IOException {
        long revision = accounts.selectedGrantRevision();
        Account login = selected(accounts, registration);
        if (login == null) throw new IOException("No active Codex account");
        return () -> accounts.selectedGrantRevision() == revision && selected(accounts, registration) == login
                && authorized.getAsBoolean();
    }

    private static Launcher nativeLauncher(ChatGptAccounts accounts, UUID registration, Path executable,
                                           CodexNetwork network) {
        return directory -> {
            String token = accounts.accessToken(registration);
            var reusable = accounts.tokenValidity(registration, token);
            return new Connection(CodexAppServer.open(executable, directory, token, network), reusable);
        };
    }

    public boolean authorized() {
        if (revoked.get()) return false;
        try {
            if (grant.getAsBoolean()) return !revoked.get();
        } catch (RuntimeException ignored) {
            // A stale screen, login or model cannot inherit a previous grant.
        }
        revoked.set(true);
        return false;
    }

    private void requireGrant() throws IOException {
        if (!authorized()) throw new IOException("Agent authorization expired");
    }

    private void beforeSend() throws IOException {
        requireGrant();
        if (accounts != null && accounts.refreshUsagePause()) throw new IOException("Codex account paused");
        requireGrant();
    }

    private static void checkPrompt(String text) throws IOException {
        if (text == null || text.isBlank()) throw new IOException("Empty agent task");
        OutboundMaterial.check(text, false);
    }

    /** Runs on a worker. The returned handle remains valid across follow-ups and explicit resume. */
    public UUID spawn(String prompt) throws IOException {
        checkPrompt(prompt);
        requireGrant();
        var child = new Child();
        synchronized (this) {
            if (closed) throw new IOException("Closed agent session");
            if (children.isEmpty()) Thread.startVirtualThread(this::watchGrant);
            children.put(child.id, child);
        }
        child.open(prompt);
        return child.id;
    }

    private void watchGrant() {
        try {
            while (authorized()) Thread.sleep(250);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
        close();
    }

    private synchronized Child child(UUID id) {
        var child = children.get(id);
        if (child == null) throw new IllegalArgumentException("Unknown local agent");
        return child;
    }

    public List<View> list() {
        List<Child> snapshot;
        synchronized (this) { snapshot = List.copyOf(children.values()); }
        return snapshot.stream().map(Child::view).toList();
    }

    /** An in-flight message is a steer. It can never be retried as a follow-up on another turn. */
    public void send(UUID id, String prompt) throws IOException {
        send(child(id).view(), prompt);
    }

    /** Keep the exact player confirmation even if the turn changes between a click and worker dispatch. */
    public void send(View expected, String prompt) throws IOException {
        checkPrompt(prompt);
        requireGrant();
        child(expected.id()).send(expected, prompt);
    }

    public void interrupt(UUID id) throws IOException {
        requireGrant();
        child(id).interrupt();
    }

    /** Reconnect the same durable thread without posting a new inference request. */
    public void resume(UUID id) throws IOException {
        requireGrant();
        child(id).open(null);
    }

    public View await(UUID id) throws InterruptedException { return child(id).await(); }
    public void close(UUID id) { child(id).close(); }

    @Override public void close() {
        List<Child> snapshot;
        synchronized (this) {
            if (closed) return;
            revoked.set(true);
            closed = true;
            snapshot = List.copyOf(children.values());
        }
        snapshot.forEach(Child::close);
    }

    private final class Child {
        private final UUID id = UUID.randomUUID();
        private final Path home = directory.resolve(id.toString());
        // Controls share a turn boundary with the collector. A late steer must not reach the
        // next follow-up, even when turn/completed precedes the RPC acknowledgement.
        private final Object controls = new Object();
        private State state = State.STARTING;
        private String thread;
        private Connection connection;
        private String answer = "";
        private long revision;

        private Set<Action> actions() {
            return switch (state) {
                case STARTING, INTERRUPTING -> Set.of(Action.WAIT, Action.CLOSE);
                case RUNNING -> Set.of(Action.SEND, Action.INTERRUPT, Action.WAIT, Action.CLOSE);
                case READY -> Set.of(Action.SEND, Action.CLOSE);
                case FAILED, INTERRUPTED, DISCONNECTED -> thread == null
                        ? Set.of(Action.CLOSE) : Set.of(Action.RESUME, Action.CLOSE);
                case CLOSED -> Set.of();
            };
        }

        private synchronized View view() {
            if (!authorized()) return new View(id, registration, paper, State.CLOSED, "", Set.of(), revision);
            if (state == State.READY && (!connection.server().connected() || !connection.reusable().getAsBoolean()))
                return new View(id, registration, paper, State.DISCONNECTED, answer,
                        Set.of(Action.RESUME, Action.CLOSE), revision);
            return new View(id, registration, paper, state, answer, actions(), revision);
        }

        private synchronized View await() throws InterruptedException {
            while (actions().contains(Action.WAIT)) wait();
            return view();
        }

        private synchronized void require(Action action) throws IOException {
            requireGrant();
            if (!view().actions().contains(action)) throw new IOException("Unavailable agent action");
        }

        private void open(String prompt) throws IOException {
            boolean resume = prompt == null;
            Connection previous;
            synchronized (this) {
                if (resume) require(Action.RESUME);
                if (state == State.CLOSED) throw new IOException("Closed agent");
                state = State.STARTING;
                previous = connection;
                connection = null;
            }
            if (previous != null) previous.close();
            Connection next = null;
            try {
                requireGrant();
                if (!resume) {
                    try {
                        RecoveryFiles.attributes(directory);
                    } catch (NoSuchFileException missing) {
                        Files.createDirectories(directory);
                    }
                    if (!RecoveryFiles.attributes(directory).isDirectory()) throw new IOException();
                    Files.createDirectory(home);
                }
                if (!RecoveryFiles.attributes(home).isDirectory()) throw new IOException();
                next = launcher.open(home);
                synchronized (this) {
                    requireGrant();
                    if (state != State.STARTING || !next.reusable().getAsBoolean()) throw new IOException();
                    connection = next;
                }
                if (accounts != null) {
                    Account login = selected(accounts, registration);
                    next.server().observeRateLimits(params -> UsageWindows.fromNotification(params, Instant.now())
                            .ifPresent(windows -> {
                                if (authorized() && login != null) accounts.observeWindows(registration, login, windows);
                            }));
                }
                String acknowledged = resume ? next.server().resumeThread(thread, model)
                        : next.server().startRoundThread(model, RULES);
                synchronized (this) {
                    requireGrant();
                    if (state != State.STARTING || resume && !acknowledged.equals(thread)) throw new IOException();
                    thread = acknowledged;
                    if (resume) {
                        state = State.READY;
                        notifyAll();
                        return;
                    }
                }
                start(next, prompt);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                failed(next);
                throw new IOException("Agent startup interrupted");
            } catch (IOException | RuntimeException failure) {
                failed(next);
                throw new IOException("Unable to start agent");
            }
        }

        private void start(Connection current, String prompt) throws IOException {
            beforeSend();
            if (!current.reusable().getAsBoolean()) throw new IOException("Agent login expired");
            current.server().startTurn(prompt, effort);
            synchronized (this) {
                requireGrant();
                if (state == State.CLOSED) throw new IOException();
                state = State.RUNNING;
                revision++;
                Thread.startVirtualThread(() -> collect(current));
            }
        }

        private void send(View expected, String text) throws IOException {
            synchronized (controls) { deliver(expected, text); }
        }

        private void deliver(View expected, String text) throws IOException {
            Connection current;
            boolean steer;
            synchronized (this) {
                require(Action.SEND);
                if (!expected.equals(view())) throw new IOException("The confirmed agent turn changed");
                current = connection;
                steer = state == State.RUNNING;
                if (!steer) {
                    state = State.STARTING;
                    answer = "";
                }
            }
            if (steer) {
                beforeSend();
                if (!current.reusable().getAsBoolean()) throw new IOException("Agent login expired");
                try {
                    current.server().steer(text);
                } catch (IllegalStateException stale) {
                    throw new IOException("Agent turn already ended");
                }
                return;
            }
            try {
                start(current, text);
            } catch (IOException | RuntimeException failure) {
                failed(current);
                throw new IOException("Agent follow-up failed");
            }
        }

        private void interrupt() throws IOException {
            synchronized (controls) { requestInterrupt(); }
        }

        private void requestInterrupt() throws IOException {
            Connection current;
            synchronized (this) {
                require(Action.INTERRUPT);
                current = connection;
                state = State.INTERRUPTING;
            }
            try {
                current.server().interrupt();
            } catch (IOException | RuntimeException failure) {
                failed(current);
                throw new IOException("Agent interruption not acknowledged");
            }
        }

        private void collect(Connection current) {
            try {
                var result = current.server().awaitCompletion(Duration.ofNanos(Long.MAX_VALUE),
                        ignored -> {}, CodexAgents.this::authorized);
                if (accounts != null && result.failureKind() == CodexAppServer.FailureKind.USAGE_LIMIT && authorized())
                    accounts.markUsageLimited(registration);
                synchronized (controls) {
                    finish(current, result);
                }
            } catch (IOException | RuntimeException failure) {
                failed(current);
            }
        }

        private synchronized void finish(Connection current, CodexAppServer.Completion result) {
            if (connection != current || state == State.CLOSED) return;
            if (authorized() && state == State.RUNNING && result.successful()) {
                answer = result.text();
                state = State.READY;
            } else {
                state = state == State.INTERRUPTING || result.failureKind() == CodexAppServer.FailureKind.INTERRUPTED
                        ? State.INTERRUPTED : State.FAILED;
                connection = null;
                current.close();
            }
            notifyAll();
        }

        private void failed(Connection current) {
            if (current != null) current.close();
            synchronized (this) {
                if (state == State.CLOSED || connection != null && connection != current) return;
                connection = null;
                state = thread == null ? State.FAILED : State.DISCONNECTED;
                notifyAll();
            }
        }

        private void close() {
            Connection current;
            synchronized (this) {
                current = connection;
                connection = null;
                state = State.CLOSED;
                answer = "";
                notifyAll();
            }
            if (current != null) current.close();
        }
    }
}
