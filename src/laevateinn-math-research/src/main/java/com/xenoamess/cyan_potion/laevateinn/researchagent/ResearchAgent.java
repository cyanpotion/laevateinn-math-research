package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.UsageWindows;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexCapabilities;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Binding;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexNetwork;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRpcError;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatMaterials;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Isolated Codex requests, including a live chat or approved paper coordinator.
 * Use a worker for run and another for steer or cancel.
 * Keep the request ID with the task across restarts. Never recreate it on a connection error.
 */
public final class ResearchAgent implements AutoCloseable {
    /** No user or scheduler deadline. Codex still owns stream timeouts and cancellation. */
    public static final Duration UNTIL_COMPLETION = Duration.ofNanos(Long.MAX_VALUE);

    /** Only locally fixed messages may be shown in place of a generic discussion failure. */
    public static final class Notice extends IOException {
        @java.io.Serial private static final long serialVersionUID = 1L;
        private Notice(String message) { super(message); }
    }

    /** A local turn ID alone cannot establish that the model service accepted a request. */
    public enum Delivery { REJECTED, ACCEPTED, UNKNOWN }

    /** No payloads or identifiers. Delivery remains the only evidence of whether to charge a workflow attempt. */
    public sealed interface FailureDiagnostic extends java.io.Serializable {
        enum Local implements FailureDiagnostic { DEADLINE, CANCELLED, OTHER }

        record Exchange(CodexExchangeException.Stage stage, CodexExchangeException.Reason reason, CodexRpcError rpcError)
                implements FailureDiagnostic {
            public Exchange(CodexExchangeException.Stage stage, CodexExchangeException.Reason reason) {
                this(stage, reason, CodexRpcError.NONE);
            }

            public Exchange(CodexExchangeException.Stage stage, CodexExchangeException.Reason reason, boolean inputTooLong) {
                this(stage, reason, inputTooLong ? CodexRpcError.INPUT_TOO_LONG : CodexRpcError.NONE);
            }

            public boolean inputTooLong() { return rpcError == CodexRpcError.INPUT_TOO_LONG; }
        }

        record Turn(CodexAppServer.FailureKind kind, CodexAppServer.ConnectionFailure connection, int httpStatus)
                implements FailureDiagnostic {
            public Turn {
                if (httpStatus < 100 || httpStatus > 599) httpStatus = 0;
            }
        }
    }

    /** Usage for this proposal only. Missing token counts are -1. No account balance is implied. */
    public record MeteredRound(String text, long inputTokens, long outputTokens, List<String> searchSources) {
        public MeteredRound(String text, long inputTokens, long outputTokens) {
            this(text, inputTokens, outputTokens, List.of());
        }
        public MeteredRound { searchSources = List.copyOf(searchSources); }
        @Override public String toString() { return "MeteredRound[research]"; }
    }

    /** Safe to display. Never retain a server payload, player material or a transport exception. */
    public static final class RoundFailure extends IOException {
        @java.io.Serial private static final long serialVersionUID = 1L;
        private final Delivery delivery;
        private final CodexAppServer.FailureKind failureKind;
        private final FailureDiagnostic diagnostic;
        private final long inputTokens;
        private final long outputTokens;

        private RoundFailure(RoundState round, String message) {
            super(message);
            delivery = round.delivery;
            failureKind = round.failureKind;
            diagnostic = round.diagnostic;
            inputTokens = round.inputTokens;
            outputTokens = round.outputTokens;
        }

        public Delivery delivery() { return delivery; }
        public FailureDiagnostic diagnostic() { return diagnostic; }
        public boolean usageLimited() { return failureKind == CodexAppServer.FailureKind.USAGE_LIMIT; }
        /** Verified per-turn counts from a successful completion, or -1 when unavailable. */
        public long inputTokens() { return inputTokens; }
        public long outputTokens() { return outputTokens; }

        /** A structured rate limit alone cannot establish that the registration exhausted its quota. */
        public boolean rateLimited() { return failureKind == CodexAppServer.FailureKind.RATE_LIMIT; }
    }

    /** Monotonic reads and watchdog waits share one time source. */
    @FunctionalInterface
    interface RoundClock {
        long nanoTime();

        default boolean completedWithin(CountDownLatch finished, long nanos) throws InterruptedException {
            return finished.await(nanos, TimeUnit.NANOSECONDS);
        }
    }

    // Per invocation, so an attempted second submission cannot overwrite an active turn's evidence.
    private static final class RoundState {
        final long started;
        final ResearchTools tools;
        final boolean stageReply;
        final Runnable turnApproval;
        BooleanSupplier continuation = () -> true;
        final UUID coordinatorRequest;
        final List<Turn> initialHistory;
        final Stage idleStage;
        final ChatMaterials chatMaterials;
        final CountDownLatch finished = new CountDownLatch(1);
        Thread watchdog;
        volatile boolean interruptedByDeadline;
        Delivery delivery = Delivery.REJECTED;
        BiConsumer<Delivery, FailureDiagnostic> failureObserver;
        CodexAppServer.FailureKind failureKind;
        FailureDiagnostic diagnostic = FailureDiagnostic.Local.OTHER;
        long inputTokens = -1, outputTokens = -1;
        boolean pauseWriteFailed;
        boolean borrowedCoordinator;

        RoundState(long started, ResearchTools tools) {
            this(started, tools, false);
        }

        RoundState(long started, ResearchTools tools, boolean stageReply) {
            this(started, tools, stageReply, null, null, List.of(), null, null);
        }

        RoundState(long started, ResearchTools tools, boolean stageReply, Runnable turnApproval, UUID coordinatorRequest,
                   List<Turn> initialHistory, Stage idleStage, ChatMaterials chatMaterials) {
            this.started = started;
            this.chatMaterials = chatMaterials;
            this.tools = chatMaterials == null ? tools : chatMaterials.tools();
            this.stageReply = stageReply;
            this.turnApproval = turnApproval;
            this.coordinatorRequest = coordinatorRequest;
            this.initialHistory = List.copyOf(initialHistory);
            this.idleStage = idleStage;
        }

        // Join even on cancellation. A late timer must never interrupt the caller's next job.
        void stopWatchdog() {
            finished.countDown();
            if (watchdog == null) return;
            boolean restore = false;
            while (watchdog.isAlive()) {
                try {
                    watchdog.join();
                } catch (InterruptedException stopped) {
                    restore = true;
                }
            }
            if (interruptedByDeadline) Thread.interrupted();
            else if (restore) Thread.currentThread().interrupt();
        }

        void reportFailure(RoundFailure failure) {
            if (failureObserver == null) return;
            try {
                failureObserver.accept(failure.delivery(), failure.diagnostic());
            } catch (RuntimeException ignored) {
                // A diagnostic sink cannot replace the original delivery decision.
            }
        }

        void terminal(CodexAppServer.Completion result) {
            failureKind = result.failureKind();
            if (!result.successful()) {
                diagnostic = new FailureDiagnostic.Turn(failureKind, result.connectionFailure(), result.httpStatus());
            }
            // A sibling can revoke the grant during shutdown. Retain only the verified counts,
            // never the completion or its answer, when reporting a subsequent local failure.
            if (result.successful()) {
                inputTokens = result.inputTokens();
                outputTokens = result.outputTokens();
            }
            if (result.acceptedBeforeFailure()) delivery = Delivery.ACCEPTED;
            if (delivery == Delivery.ACCEPTED) return;
            delivery = switch (result.failureKind()) {
                case NONE, NO_FINAL_ANSWER, RESTRICTED, UNEXPECTED_TOOL -> Delivery.ACCEPTED;
                case USAGE_LIMIT, AUTHORIZATION, RATE_LIMIT, MODEL, CONTEXT_WINDOW_EXCEEDED -> Delivery.REJECTED;
                case INTERRUPTED, TEMPORARY, FAILED,
                        SESSION_BUDGET, API_KEY_SPEND_LIMIT, PROJECT_SPEND_LIMIT,
                        ORGANIZATION_SPEND_LIMIT, GATEWAY_SPEND_LIMIT, BAD_REQUEST,
                        ROLLBACK_FAILED, SANDBOX_ERROR, NOT_STEERABLE -> Delivery.UNKNOWN;
            };
        }

        RoundFailure failure(String localMessage) {
            return new RoundFailure(this, delivery == Delivery.UNKNOWN
                    ? "本轮受理状态不明，请先核对原请求，不能直接重发。" : localMessage);
        }
    }

    private enum Stage { NEW, STARTING, RUNNING, CANCELLING, FINISHED, CHAT_IDLE, COORDINATOR_IDLE, CLOSED }

    private final RuleLoader rules;
    private boolean englishDiscussion;

    public void discussionLanguage(boolean english) {
        englishDiscussion = english;
    }
    private final Path stateRoot;
    private final UUID requestId;
    private volatile UUID nativeRequest;

    /** Initial request of the current native process, including a replacement for a disconnected writer. */
    public UUID nativeRequest() { return nativeRequest; }
    private final String model;
    private final String effort;
    private final boolean webSearch;
    private boolean chatCitations;
    private String chatInstructions;
    private Runnable chatApproval;
    private UUID steerRequest;
    private Consumer<CodexQuestions.Card> questions;
    private CodexMcpServices mcp;
    private CodexCapabilities capabilities = CodexCapabilities.NONE;
    private Binding checkpoint;
    private Stage checkpointRole;

    /** One explicit selection per native process, including any subsequent live turns. */
    public synchronized void capabilities(CodexCapabilities selected) {
        if (stage != Stage.NEW) throw new IllegalStateException("Conversation already started");
        capabilities = Objects.requireNonNull(selected);
    }

    /** Enabling extensions also retires idle chats that started without them. */
    public boolean accepts(CodexCapabilities next) {
        return capabilities.equals(next) && capabilities.valid();
    }

    public synchronized void useMcp(CodexMcpServices services) {
        if (stage != Stage.NEW) throw new IllegalStateException("Conversation already started");
        mcp = Objects.requireNonNull(services);
    }

    /** Only player-facing conversations opt in, never background reviews or account probes. */
    public synchronized void receiveQuestions(Consumer<CodexQuestions.Card> display) {
        if (stage != Stage.NEW) throw new IllegalStateException("Conversation already started");
        questions = Objects.requireNonNull(display);
    }

    private void bindQuestions(ResearchSession target, RoundState round) {
        if (questions == null) return;
        target.questions(questions, send -> {
            synchronized (controls) {
                if (!running() || session != target || round.finished.getCount() == 0) throw new IOException();
                try {
                    checkRequestGrant(target, round);
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Conversation stopped");
                }
                if (!running() || session != target || round.finished.getCount() == 0) throw new IOException();
                send.run();
            }
        });
    }
    private Runnable publicationApproval;
    private long contextWindow;
    private long autoCompactTokenLimit;
    private final Function<CodexNetwork, ResearchSession.Provider> provider;
    private final ChatGptAccounts accounts;
    private final long grantRevision;
    private CodexNetwork network = CodexNetwork.SYSTEM;
    private Consumer<UsageWindows> windowObserver;
    private BiConsumer<String, String> turnObserver;
    private CodexAppServer.PendingTurn pendingTurn;
    private BiConsumer<Delivery, FailureDiagnostic> failureObserver;
    private Runnable approvalCheck;
    private final Consumer<ResearchAgent> release;
    private final RoundClock clock;
    private final Object controls = new Object();
    private volatile Stage stage = Stage.NEW;
    private volatile boolean cancelRequested;
    private boolean invoked;
    // Published with RUNNING. A queued terminal frame may arrive after the local wait expires.
    private long deadline;
    private boolean automatic;
    private boolean sendingInstruction;
    private ResearchSession session;
    private Thread worker;

    /**
     * Bind a trusted native executable to the game's authenticated registration, its private state
     * root and the bundled public rules. The caller closes this handle on logout or account change.
     */
    public ResearchAgent(ChatGptAuth auth, Path executable, Path stateRoot, UUID requestId,
                         RuleLoader rules, String model, String effort, Consumer<ResearchAgent> release) {
        this(auth, executable, stateRoot, requestId, rules, model, effort, false, release);
    }

    public ResearchAgent(ChatGptAuth auth, Path executable, Path stateRoot, UUID requestId,
                         RuleLoader rules, String model, String effort, boolean webSearch, Consumer<ResearchAgent> release) {
        this(stateRoot, requestId, rules, model, effort, release,
                ResearchSession.authorized(auth, executable, webSearch), null, System::nanoTime, webSearch);
    }

    /** Bind the approved login now and obtain its token right before launching the process. */
    public ResearchAgent(ChatGptAccounts accounts, UUID owner, Path executable, Path stateRoot, UUID requestId,
                         RuleLoader rules, String model, String effort, Consumer<ResearchAgent> release) {
        this(accounts, owner, executable, stateRoot, requestId, rules, model, effort, false, release);
    }

    public ResearchAgent(ChatGptAccounts accounts, UUID owner, Path executable, Path stateRoot, UUID requestId,
                         RuleLoader rules, String model, String effort, boolean webSearch, Consumer<ResearchAgent> release) {
        this(stateRoot, requestId, rules, model, effort, release,
                ResearchSession.authorized(accounts, owner, executable, webSearch), accounts, System::nanoTime, webSearch);
    }

    ResearchAgent(Path stateRoot, UUID requestId, RuleLoader rules, String model, String effort,
                  ResearchSession.Launcher launcher, Consumer<ResearchAgent> release) {
        this(stateRoot, requestId, rules, model, effort, () -> launcher, release);
    }

    ResearchAgent(Path stateRoot, UUID requestId, RuleLoader rules, String model, String effort,
                  ResearchSession.Provider provider, Consumer<ResearchAgent> release) {
        this(stateRoot, requestId, rules, model, effort, release, ignored -> provider, null);
        Objects.requireNonNull(provider);
    }

    ResearchAgent(Path stateRoot, UUID requestId, RuleLoader rules, String model, String effort,
                  Consumer<ResearchAgent> release, Function<CodexNetwork, ResearchSession.Provider> provider,
                  ChatGptAccounts accounts) {
        this(stateRoot, requestId, rules, model, effort, release, provider, accounts, System::nanoTime);
    }

    ResearchAgent(Path stateRoot, UUID requestId, RuleLoader rules, String model, String effort,
                  Consumer<ResearchAgent> release, Function<CodexNetwork, ResearchSession.Provider> provider,
                  ChatGptAccounts accounts, RoundClock clock) {
        this(stateRoot, requestId, rules, model, effort, release, provider, accounts, clock, false);
    }

    ResearchAgent(Path stateRoot, UUID requestId, RuleLoader rules, String model, String effort,
                  Consumer<ResearchAgent> release, Function<CodexNetwork, ResearchSession.Provider> provider,
                  ChatGptAccounts accounts, RoundClock clock, boolean webSearch) {
        this.stateRoot = stateRoot.toAbsolutePath().normalize();
        this.requestId = Objects.requireNonNull(requestId);
        this.rules = Objects.requireNonNull(rules);
        this.model = Objects.requireNonNull(model);
        this.effort = Objects.requireNonNull(effort);
        this.webSearch = webSearch;
        this.provider = Objects.requireNonNull(provider);
        this.accounts = accounts;
        this.grantRevision = accounts == null ? 0 : accounts.selectedGrantRevision();
        this.release = Objects.requireNonNull(release);
        this.clock = Objects.requireNonNull(clock);
    }

    /** Include provider-attributed references in ordinary chat only. Research needs page evidence. */
    public synchronized void enableChatCitations() {
        if (!webSearch || stage != Stage.NEW) throw new IllegalStateException("需在联网聊天开始前启用来源。");
        chatCitations = true;
    }

    /** Pass the selected model's advertised limits to Codex. Zero denotes an omitted limit. */
    public synchronized void useChatContext(long contextWindow, long autoCompactTokenLimit) {
        if (stage != Stage.NEW) throw new IllegalStateException("需在聊天开始前设置上下文。");
        this.contextWindow = contextWindow;
        this.autoCompactTokenLimit = autoCompactTokenLimit;
    }

    /** Pin this player's route before dispatch. Invalid settings must never revert to a default route. */
    public synchronized void useNetwork(NetworkProxy settings) throws IOException {
        if (stage != Stage.NEW) throw new IOException("当前研究已启动或关闭，不能更改网络设置。");
        network = null;
        network = CodexNetwork.snapshot(settings);
    }

    /** Attach a display-only, nonblocking observer for this registration before dispatch. */
    public synchronized void observeWindows(Consumer<UsageWindows> observer) {
        if (stage != Stage.NEW) throw new IllegalStateException("当前研究已启动或关闭，不能更改用量观察器。");
        windowObserver = Objects.requireNonNull(observer);
    }

    /** Observe this request's native thread and turn IDs once. They do not prove delivery or authorize a retry. */
    public synchronized void observeTurn(BiConsumer<String, String> observer) {
        if (stage != Stage.NEW) throw new IllegalStateException("当前研究已启动或关闭，不能更改轮次观察器。");
        turnObserver = Objects.requireNonNull(observer);
    }

    /** Local liveness check only. Keep the original result consumer and the caller's own approval checks. */
    public boolean canAwaitTurn() {
        ResearchSession opened;
        CodexAppServer.PendingTurn pending;
        synchronized (this) {
            if (!running() || pendingTurn == null) return false;
            opened = session;
            pending = pendingTurn;
        }
        try {
            return authorized(opened) && opened.canAwait(pending) && running();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** A non-blocking state check for account scheduling. Does not establish permission to send. */
    public boolean idleChat() { return stage == Stage.CHAT_IDLE; }

    /** Select a local checkpoint before the next explicitly approved chat request. */
    public void resumeChat(Binding binding, String settings) throws IOException {
        resume(binding, settings, Stage.CHAT_IDLE);
    }

    public void resumeCoordinator(Binding binding, String settings) throws IOException {
        resume(binding, settings, Stage.COORDINATOR_IDLE);
    }

    private synchronized void resume(Binding binding, String settings, Stage role) throws IOException {
        if (stage != Stage.NEW || checkpoint != null || binding == null || !binding.settings().equals(settings))
            throw new IOException("Invalid conversation checkpoint");
        checkpoint = binding;
        checkpointRole = role;
    }

    /** Only permissions represented by the caller's durable settings can be checked across processes. */
    public boolean checkpointAllowed() {
        return !capabilities.enabled() && capabilities.valid();
    }

    /** Saving is optional. An unavailable native checkpoint cannot invalidate a completed answer. */
    public Binding chatBinding(String settings) throws IOException {
        return binding(settings, Stage.CHAT_IDLE);
    }

    public Binding coordinatorBinding(String settings) throws IOException {
        return binding(settings, Stage.COORDINATOR_IDLE);
    }

    private Binding binding(String settings, Stage role) throws IOException {
        ResearchSession opened;
        synchronized (this) {
            if (stage != role) return null;
            opened = session;
        }
        if (!(opened instanceof ResearchSession.Native local) || !canContinue(role) || !checkpointAllowed()) return null;
        var binding = role == Stage.CHAT_IDLE ? local.server().chatBinding(settings)
                : local.server().coordinatorBinding(settings);
        return canContinue(role) ? binding : null;
    }

    /** Local check only. Each new question still needs its own approval and a live grant. */
    public boolean canContinueChat() {
        return canContinue(Stage.CHAT_IDLE);
    }

    public boolean canContinueCoordinator() {
        return canContinue(Stage.COORDINATOR_IDLE);
    }

    private boolean canContinue(Stage idle) {
        ResearchSession opened;
        synchronized (this) {
            if (stage != idle || cancelRequested) return false;
            opened = session;
        }
        try {
            return opened.connected() && authorized(opened) && opened.reusable()
                    && stage == idle && !cancelRequested;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static boolean nativeId(String id) {
        // 0.180.0 assigns UUIDs. Do not pass arbitrary protocol strings to a local observer.
        return id.length() == 36 && id.matches("[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}");
    }

    /** Observe failed automatic rounds of this agent, including subsequent coordinator turns. No payloads. */
    public synchronized void observeFailures(BiConsumer<Delivery, FailureDiagnostic> observer) {
        if (stage != Stage.NEW) throw new IllegalStateException("当前研究已启动或关闭，不能更改失败观察器。");
        failureObserver = Objects.requireNonNull(observer);
    }

    /** Revalidate an explicit preview on the worker before both thread/start and turn/start. */
    public synchronized void verifyBeforeSend(Runnable check) {
        if (stage != Stage.NEW) throw new IllegalStateException("当前研究已启动或关闭，不能更改授权检查。");
        approvalCheck = Objects.requireNonNull(check);
    }

    /** True only while a steerable turn is awaiting its terminal event. */
    public boolean running() {
        return stage == Stage.RUNNING && !cancelRequested && !expired();
    }

    private boolean expired() {
        return clock.nanoTime() - deadline >= 0;
    }

    private static final class RoundTimeout extends IOException {
        @java.io.Serial private static final long serialVersionUID = 1L;
        private static final String MESSAGE = "Codex 讨论超时，未采用迟到回复。请核对原请求，未自动重投。";
        private RoundTimeout() { super(MESSAGE); }
    }

    /**
     * Run once with only the approved question and draft. The timeout bounds the completion wait.
     * Deltas are previews. The return value is a proposal, never a verification or a workflow decision.
     * An explicit usage stop or rate limit raises RoundFailure with this request's delivery evidence.
     */
    public String run(int step, String questionAndApprovedDraft, Duration timeout, Consumer<String> delta)
            throws IOException, InterruptedException {
        return run(step, questionAndApprovedDraft, timeout, delta, null);
    }

    /** Require the preview's rule digest for this request while retaining live checks after the reply. */
    public String run(int step, String questionAndApprovedDraft, Duration timeout, Consumer<String> delta, String digest)
            throws IOException, InterruptedException {
        if (webSearch) throw new Notice("只读讨论须使用未开启检索的独立会话。");
        if (step < 1 || step > 7) throw new IllegalArgumentException("请选择第 1 至 7 步。");
        return submit(step, null, questionAndApprovedDraft, timeout, delta,
                new RoundState(clock.nanoTime(), null), digest).text();
    }

    /**
     * Execute one already approved, role-specific message in a new read-only thread.
     * The caller binds its own rule revision and checks the unmodified final text. Streamed text is preview only.
     * The time limit includes authorization, server and thread startup, dispatch and completion.
     * Use a separate agent and request ID for each independent reviewer.
     */
    public String executeRound(ResearchInstructions.Message message, Duration timeout, Consumer<String> delta)
            throws IOException, InterruptedException {
        return executeMeteredRound(message, timeout, delta).text();
    }

    /** Same one-shot contract as executeRound, including any verified per-turn token counts. */
    public MeteredRound executeMeteredRound(ResearchInstructions.Message message, Duration timeout, Consumer<String> delta)
            throws IOException, InterruptedException {
        return executeMeteredRound(message, timeout, delta, null);
    }

    /** Only the coordinator's explicitly approved round may install its own workspace tools. */
    public MeteredRound executeMeteredRound(ResearchInstructions.Message message, Duration timeout, Consumer<String> delta,
                                            ResearchTools tools) throws IOException, InterruptedException {
        return executeMeteredRound(message, timeout, delta, tools, false);
    }

    /** An independent stage reply needs the full envelope even though the workspace is unavailable. */
    public MeteredRound executeMeteredRound(ResearchInstructions.Message message, Duration timeout, Consumer<String> delta,
                                            ResearchTools tools, boolean stageReply) throws IOException, InterruptedException {
        return executeMeteredRound(message, timeout, delta, tools, stageReply, () -> true);
    }

    public MeteredRound executeMeteredRound(ResearchInstructions.Message message, Duration timeout, Consumer<String> delta,
                                            ResearchTools tools, boolean stageReply, BooleanSupplier continuation)
            throws IOException, InterruptedException {
        var round = new RoundState(clock.nanoTime(), tools, stageReply);
        round.continuation = Objects.requireNonNull(continuation);
        try {
            return completeRound(message, timeout, delta, round);
        } catch (RoundFailure failure) {
            round.reportFailure(failure);
            throw failure;
        }
    }

    /**
     * Submit one approved question to a chat. Only a successful reply can leave its original
     * process and persistent thread available. The caller closes the agent when the chat ends.
     * Keep instructions fixed and pass only the new question on subsequent turns.
     */
    public MeteredRound executeChatTurn(ResearchInstructions.Message message, Duration timeout, Consumer<String> delta,
                                        Runnable approval) throws IOException, InterruptedException {
        return executeChatTurn(message, timeout, delta, approval, List.of());
    }

    /** Only the first question may restore previously approved, complete chat messages. */
    public MeteredRound executeChatTurn(ResearchInstructions.Message message, Duration timeout, Consumer<String> delta,
                                        Runnable approval, List<Turn> initialHistory)
            throws IOException, InterruptedException {
        return executeChatTurn(message, timeout, delta, approval, initialHistory, null);
    }

    /** An approved attachment grant and all inline images belong to one isolated question. */
    public MeteredRound executeChatTurn(ResearchInstructions.Message message, Duration timeout, Consumer<String> delta,
                                        Runnable approval, List<Turn> initialHistory, ChatMaterials materials)
            throws IOException, InterruptedException {
        var round = new RoundState(clock.nanoTime(), null, false, Objects.requireNonNull(approval), null,
                initialHistory, Stage.CHAT_IDLE, materials);
        return executeLiveTurn(message, timeout, delta, round);
    }

    /**
     * A reviewed submission or preprint exchange uses the chat context limits, but closes after one turn.
     * Only a steer addressed to this agent's request ID can add to the approved material.
     */
    public MeteredRound executePublicationTurn(ResearchInstructions.Message message, Duration timeout,
                                                Consumer<String> delta, Runnable approval) throws IOException {
        if (webSearch) throw new Notice("投稿与预印本对话须使用未开启检索的独立会话。");
        var round = new RoundState(clock.nanoTime(), null, false, Objects.requireNonNull(approval), null,
                List.of(), null, null);
        return completeRound(message, timeout, delta, round);
    }

    /** Each approved coordinator turn retains its own durable claim, grant, receipt and steer destination. */
    public MeteredRound executeCoordinatorTurn(UUID request, ResearchInstructions.Message message, Duration timeout,
                                                ResearchTools tools, Runnable approval)
            throws IOException, InterruptedException {
        return executeCoordinatorTurn(request, message, timeout, tools, approval, false);
    }

    /** Only the paper provider borrowing its own idle coordinator can replace a disconnected transport. */
    public MeteredRound executeCoordinatorTurn(UUID request, ResearchInstructions.Message message, Duration timeout,
                                                ResearchTools tools, Runnable approval, boolean borrowedCoordinator)
            throws IOException, InterruptedException {
        return executeCoordinatorTurn(request, message, timeout, tools, approval, borrowedCoordinator, () -> true);
    }

    public MeteredRound executeCoordinatorTurn(UUID request, ResearchInstructions.Message message, Duration timeout,
                                                ResearchTools tools, Runnable approval, boolean borrowedCoordinator,
                                                BooleanSupplier continuation) throws IOException, InterruptedException {
        return executeCoordinatorTurn(request, message, timeout, tools, approval, borrowedCoordinator, continuation,
                ignored -> {});
    }

    public MeteredRound executeCoordinatorTurn(UUID request, ResearchInstructions.Message message, Duration timeout,
                                                ResearchTools tools, Runnable approval, boolean borrowedCoordinator,
                                                BooleanSupplier continuation, Consumer<String> preview)
            throws IOException, InterruptedException {
        var round = new RoundState(clock.nanoTime(), Objects.requireNonNull(tools), true,
                Objects.requireNonNull(approval), Objects.requireNonNull(request), List.of(), Stage.COORDINATOR_IDLE, null);
        round.continuation = Objects.requireNonNull(continuation);
        round.borrowedCoordinator = borrowedCoordinator;
        try {
            return executeLiveTurn(message, timeout, preview, round);
        } catch (RoundFailure failure) {
            round.reportFailure(failure);
            throw failure;
        }
    }

    private MeteredRound executeLiveTurn(ResearchInstructions.Message message, Duration timeout, Consumer<String> delta,
                                         RoundState round) throws IOException {
        begin(round);
        boolean idle = false;
        try {
            if (round.coordinatorRequest == null && message != null) {
                if (chatInstructions != null && !round.initialHistory.isEmpty()) {
                    throw round.failure("已开始的聊天不能再次载入历史消息。");
                }
                if (chatInstructions != null && !chatInstructions.equals(message.instructions())) {
                    throw round.failure("聊天指令已变化，请重新开始聊天。");
                }
                chatInstructions = message.instructions();
            }
            var result = completeRound(message, timeout, delta, round);
            // completeRound has joined this turn's watchdog. Never let it interrupt the next question.
            synchronized (this) {
                if (stage != Stage.FINISHED || cancelRequested || Thread.currentThread().isInterrupted()) {
                    throw round.failure("本轮请求已停止。");
                }
                // Close even after success. Neither the native images nor the tool grant may reach a later turn.
                if (round.chatMaterials != null || capabilities.media() != null) return result;
                pendingTurn = null;
                chatApproval = null;
                steerRequest = null;
                worker = null;
                stage = round.idleStage;
                idle = true;
            }
            return result;
        } finally {
            if (!idle) {
                try {
                    shutdown();
                } catch (IOException cleanup) {
                    throw round.failure(cleanup.getMessage());
                }
            }
        }
    }

    private MeteredRound completeRound(ResearchInstructions.Message message, Duration timeout, Consumer<String> delta,
                                       RoundState round) throws RoundFailure {
        if (message == null || message.instructions() == null || message.instructions().isBlank()
                || !validInput(message.input(), timeout, delta)) {
            throw round.failure("请核对本轮研究指令、资料、时限和回复接收器。");
        }
        try {
            var result = submit(0, message.instructions(), message.input(), timeout, delta, round, null);
            if (expired()) throw new RoundTimeout();
            return result;
        } catch (InterruptedException stopped) {
            if (round.interruptedByDeadline) {
                round.diagnostic = FailureDiagnostic.Local.DEADLINE;
                throw round.failure(RoundTimeout.MESSAGE);
            }
            round.diagnostic = FailureDiagnostic.Local.CANCELLED;
            Thread.currentThread().interrupt();
            throw round.failure("本轮研究已停止。");
        } catch (IOException failure) {
            if (failure instanceof RoundTimeout && !(round.diagnostic instanceof FailureDiagnostic.Exchange)) {
                round.diagnostic = FailureDiagnostic.Local.DEADLINE;
            }
            throw round.failure(failure.getMessage());
        } catch (RuntimeException failure) {
            throw round.failure("本轮研究未完成，请先核对本机记录。");
        } finally {
            round.stopWatchdog();
        }
    }

    private void watchDeadline(RoundState round) {
        try {
            long left = deadline - clock.nanoTime();
            if (left > 0 && clock.completedWithin(round.finished, left)) return;
            shutdown(round);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException ignored) {
            // The worker is already stopped. Its response is discarded even if cleanup failed.
        }
    }

    private void beforeRequest() throws InterruptedException, IOException {
        checkOpen();
        if (automatic && expired()) throw new RoundTimeout();
    }

    private void checkRequestGrant(ResearchSession target, RoundState round) throws InterruptedException, IOException {
        beforeRequest();
        requireSendGrant(target);
        if (approvalCheck != null) approvalCheck.run();
        if (round.turnApproval != null) round.turnApproval.run();
        // A hold prevents new work. It does not revoke the receipt of an already completed answer.
        if (!round.continuation.getAsBoolean()) throw new IOException("本轮研究已暂停，未发送。");
        if (round.borrowedCoordinator && accounts != null && accounts.selectedGrantRevision() != grantRevision) {
            throw new IOException("主笔授权已变化，本轮未发送。");
        }
        capabilities.requireValid();
        beforeRequest(); // Even a local grant lookup may have waited on a concurrent token refresh.
    }

    private void requireSendGrant(ResearchSession target) throws IOException {
        // Read other windows' usage stops at send boundaries, never on every streamed delta.
        if (accounts != null && accounts.refreshUsagePause()) {
            throw new IOException("此账号已达 ChatGPT 用量上限，请在「管理用量」核对。");
        }
        requireGrant(target);
    }

    private static boolean validInput(String input, Duration timeout, Consumer<String> delta) {
        return input != null && !input.isBlank() && timeout != null && timeout.isPositive()
                && timeout.compareTo(Duration.ofNanos(Long.MAX_VALUE)) <= 0 && delta != null;
    }

    private synchronized void begin(RoundState round) throws RoundFailure {
        if (stage != Stage.NEW && stage != round.idleStage) {
            if (invoked) round.delivery = Delivery.UNKNOWN;
            throw round.failure("本次研究请求已经使用或取消，不能重复提交。");
        }
        if (round.chatMaterials != null) {
            if (stage != Stage.NEW || round.tools == null || !round.tools.chatAttachments())
                throw round.failure("聊天附件需要本轮独立的只读授权。");
        } else if (round.tools != null && (round.tools.chatAttachments() || chatCitations)) {
            throw round.failure("聊天附件和论文工作区不能共用授权。");
        }
        if (round.borrowedCoordinator && (stage != Stage.COORDINATOR_IDLE || session == null)) {
            throw round.failure("本轮没有可借用的空闲主笔。");
        }
        if (stage == Stage.NEW && round.coordinatorRequest != null && !requestId.equals(round.coordinatorRequest)) {
            throw round.failure("本次主笔授权与请求不符。");
        }
        if (checkpoint != null && (round.idleStage != checkpointRole
                || round.chatMaterials != null || !round.initialHistory.isEmpty())) {
            throw round.failure("已开始的聊天不能再次载入历史消息。");
        }
        // Publication, blind reviews and account probes have no extension or MCP grant.
        if ((capabilities.enabled() || mcp != null) && round.idleStage != Stage.CHAT_IDLE
                && (questions == null || round.turnApproval != null && round.coordinatorRequest == null
                    || round.tools != null && round.tools.readOnlyReview())) {
            throw round.failure("本轮授权或所选账号已改变，未采用回复。");
        }
        if (network == null) throw round.failure("请先修复本档案的网络设置。");
        invoked = true;
        // Only the invocation claiming this agent may report its outcome.
        round.failureObserver = failureObserver;
        // A retained coordinator uses the same agent for one paper delegation only.
        if (round.coordinatorRequest == null) failureObserver = null;
        chatApproval = round.idleStage == Stage.CHAT_IDLE ? round.turnApproval : null;
        publicationApproval = round.idleStage == null ? round.turnApproval : null;
        steerRequest = publicationApproval == null ? round.coordinatorRequest : requestId;
        worker = Thread.currentThread();
        stage = Stage.STARTING;
    }

    private MeteredRound submit(int discussionStep, String instructions, String input, Duration timeout,
                                Consumer<String> delta, RoundState round, String digest)
            throws IOException, InterruptedException {
        if (!validInput(input, timeout, delta)) {
            throw new IllegalArgumentException("请提供研究资料、正数时限和回复接收器。");
        }
        if (round.idleStage == null) begin(round);
        String proposal;
        CodexAppServer.Completion result;
        ResearchSession completed;
        try {
            automatic = instructions != null;
            if (automatic) {
                deadline = round.started + timeout.toNanos();
                beforeRequest();
                if (!UNTIL_COMPLETION.equals(timeout)) {
                    round.watchdog = Thread.ofVirtual().name("research-round-deadline").start(() -> watchDeadline(round));
                }
            }
            beforeRequest();
            // Only interactive discussions need the local prompt. Automatic rounds already include their
            // own approved rules, and adding coordinator material here would contaminate a blind review.
            ResearchPrompt.Round discussion = null;
            if (instructions == null) {
                try {
                    var source = digest == null ? rules : rules.requiringDigest(digest);
                    discussion = ResearchPrompt.prepareRound(source, discussionStep, false);
                } catch (IOException | SecurityException unavailable) {
                    // The discussion ledger can safely release this request. No process has been started.
                    throw round.failure("本步规范不可用或已变化，未发送。请重新预览。");
                }
            }
            String text = discussion == null ? input : discussion.prompt().localized(englishDiscussion).instructions()
                    + "\n本轮仅作只读讨论，不能使用工具。以下是本篇获准的问题与资料。\n" + input;
            result = execute(instructions, text, timeout, delta, round);
            checkOpen();
            if (expired()) throw new RoundTimeout();
            synchronized (controls) {
                synchronized (this) {
                    checkOpen();
                    if (expired()) throw new RoundTimeout();
                    completed = session;
                    stage = Stage.FINISHED;
                }
                if (round.failureKind == CodexAppServer.FailureKind.USAGE_LIMIT) {
                    throw round.failure(round.pauseWriteFailed
                            ? "此账号已达 ChatGPT 用量上限，暂停状态未写入本机档案，请在「管理用量」核对。"
                            : "此账号已达 ChatGPT 用量上限，请在「管理用量」核对。");
                }
                if (round.failureKind == CodexAppServer.FailureKind.RATE_LIMIT) {
                    throw round.failure("Codex 请求受限，无法确认账号用量是否耗尽。请核对用量，未自动重发。");
                }
                if (result.failureKind() == CodexAppServer.FailureKind.CONTEXT_WINDOW_EXCEEDED) {
                    throw new Notice("本轮已超出模型的上下文窗口，未取得完整答复。");
                }
                if (result.failureKind() == CodexAppServer.FailureKind.AUTHORIZATION) {
                    throw new IOException("本次研究的 ChatGPT 授权已失效，未采用回复。");
                }
                if (result.failureKind() == CodexAppServer.FailureKind.RESTRICTED) {
                    throw new Notice("服务限制了本轮请求，未采用回复，未自动重投。");
                }
                if (result.failureKind() == CodexAppServer.FailureKind.UNEXPECTED_TOOL) {
                    throw new Notice("本机无法核准本轮工具事件，未采用回复，未自动重投。");
                }
                if (!result.successful() || result.text() == null || result.text().isBlank()) {
                    throw new IOException("Codex 未返回完整答复，未采用预览文字。");
                }
                proposal = result.text();
            }
            if (discussion != null) {
                proposal = discussion.revisionNotice(rules) + "Codex 只读讨论 · 本轮未联网检索\n"
                        + discussion.prompt().header() + proposal;
            }
        } finally {
            if (round.idleStage == null) shutdown();
        }
        // Closing the process and releasing the advisor may race with logout or cancellation.
        requireGrant(completed);
        if (round.turnApproval != null) round.turnApproval.run();
        if (cancelRequested || Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("本轮研究已停止。");
        }
        return new MeteredRound(proposal, result.inputTokens(), result.outputTokens(),
                webSearch ? result.searchSources() : List.of());
    }

    // Follow-up coordinator requests each claim a fresh ID even though the original process stays live.
    private Path claimDirectory(RoundState round) throws IOException {
        try {
            // Validate existing ancestors before creating anything below a restored player profile.
            try {
                RecoveryFiles.attributes(stateRoot);
            } catch (NoSuchFileException missing) {
                Files.createDirectories(stateRoot);
            }
            if (!RecoveryFiles.attributes(stateRoot).isDirectory()) throw new IOException();
            UUID request = round.coordinatorRequest == null ? requestId : round.coordinatorRequest;
            Path claim = Files.createDirectory(stateRoot.resolve(request.toString()));
            if (!RecoveryFiles.attributes(claim).isDirectory()) throw new IOException();
            return claim;
        } catch (FileAlreadyExistsException duplicate) {
            round.delivery = Delivery.UNKNOWN;
            throw new IOException("此请求编号已有记录，可能已经送达。请核对记录，未重复提交。");
        } catch (IOException | RuntimeException error) {
            throw new IOException("无法建立独立的 Codex 研究目录，请检查本地档案设置。");
        }
    }

    private ResearchSession openSession(Path directory, String instructions, RoundState round)
            throws IOException, InterruptedException {
        beforeRequest();
        capabilities.requireValid();
        if (checkpoint != null && !checkpointAllowed()) throw new IOException("Invalid conversation checkpoint");
        var source = provider.apply(network);
        var launcher = round.stageReply ? source.authorizeResearch() : source.authorize();
        beforeRequest();
        capabilities.requireValid();
        ResearchSession opened = launcher.open(directory, questions == null ? null : mcp, capabilities);
        nativeRequest = round.coordinatorRequest == null ? requestId : round.coordinatorRequest;
        synchronized (this) {
            if (stage == Stage.CLOSED) {
                opened.close();
                throw new InterruptedException();
            }
            session = opened;
        }
        checkRequestGrant(opened, round);
        if (windowObserver != null && !capabilities.deviceLogin()) {
            opened.observeRateLimits(params -> UsageWindows.fromNotification(params, Instant.now()).ifPresent(value -> {
                if (!running() || !authorized(opened)) return;
                if (running() && !Thread.currentThread().isInterrupted()) windowObserver.accept(value);
            }));
        }
        bindQuestions(opened, round);
        if (chatCitations) opened.enableChatCitations();
        if (round.stageReply) opened.enableStageReply();
        if (round.tools != null) opened.enableResearchTools(round.tools);
        if (checkpoint != null) {
            if (!(opened instanceof ResearchSession.Native local) || !checkpointAllowed())
                throw new IOException("Invalid conversation checkpoint");
            var selected = checkpoint;
            checkpoint = null;
            if (round.coordinatorRequest != null) {
                local.server().resumeCoordinator(selected, model, contextWindow, autoCompactTokenLimit);
            } else {
                local.server().resumeChat(selected, model, instructions, contextWindow, autoCompactTokenLimit);
            }
        } else if (instructions == null) opened.startThread(model);
        else if (round.coordinatorRequest != null) {
            opened.startCoordinatorThread(model, contextWindow, autoCompactTokenLimit);
        } else if (round.turnApproval != null) {
            opened.startChatThread(model, instructions, contextWindow, autoCompactTokenLimit);
            if (!round.initialHistory.isEmpty()) {
                checkRequestGrant(opened, round);
                opened.injectChatHistory(round.initialHistory);
            }
        } else opened.startRoundThread(model, instructions);
        return opened;
    }

    /** Keep the claim, worker, deadline and steering target. Only the native session belongs to the old turn. */
    private ResearchSession replaceIdleCoordinator(ResearchSession old, Path directory, String instructions,
                                                   RoundState round) throws IOException, InterruptedException {
        synchronized (this) {
            beforeRequest();
            if (stage != Stage.STARTING || session != old || !round.borrowedCoordinator
                    || round.delivery != Delivery.REJECTED) throw new IOException("无法确认空闲主笔状态。");
            session = null;
        }
        old.close();
        // The grant is independent of the closed transport. Check it before any new token lookup.
        checkRequestGrant(old, round);
        return openSession(directory, instructions, round);
    }

    private CodexAppServer.Completion execute(String instructions, String text, Duration timeout,
                                              Consumer<String> delta, RoundState round)
            throws IOException, InterruptedException {
        ResearchSession opened;
        synchronized (this) {
            beforeRequest();
            opened = session;
        }
        Path directory = opened == null || round.coordinatorRequest != null ? claimDirectory(round) : null;
        boolean attempted = false;
        try {
            if (opened == null) opened = openSession(directory, instructions, round);
            checkRequestGrant(opened, round);
            // A concurrent catalog refresh may rotate the token while we check the new grant.
            // No turn/start has been written yet. Keep the claim and use its complete input.
            boolean borrowed = round.borrowedCoordinator;
            if (borrowed && !opened.reusable()) {
                opened = replaceIdleCoordinator(opened, directory, instructions, round);
                checkRequestGrant(opened, round);
                borrowed = false;
            }
            attempted = true;
            round.delivery = Delivery.UNKNOWN;
            if (round.coordinatorRequest != null) {
                try {
                    opened.startCoordinatorTurn(instructions, text, effort, round.tools);
                } catch (CodexExchangeException failure) {
                    if (!borrowed || failure.completedTool()
                            || failure.stage() != CodexExchangeException.Stage.BEFORE_WRITE
                            || failure.reason() != CodexExchangeException.Reason.DISCONNECTED) throw failure;
                    // The old transport confirmed no write. A failure on the fresh one must escape.
                    attempted = false;
                    round.delivery = Delivery.REJECTED;
                    opened = replaceIdleCoordinator(opened, directory, instructions, round);
                    checkRequestGrant(opened, round);
                    attempted = true;
                    round.delivery = Delivery.UNKNOWN;
                    opened.startCoordinatorTurn(instructions, text, effort, round.tools);
                }
            } else if (round.chatMaterials != null) opened.startChatTurn(text, effort, round.chatMaterials);
            else opened.startTurn(text, effort);
            bindQuestions(opened, round);
            var pending = opened.pendingTurn().orElse(null);
            Duration remaining;
            synchronized (this) {
                beforeRequest();
                if (!automatic) deadline = clock.nanoTime() + timeout.toNanos();
                remaining = automatic ? Duration.ofNanos(deadline - clock.nanoTime()) : timeout;
                if (!remaining.isPositive()) throw new RoundTimeout();
                pendingTurn = pending;
                stage = Stage.RUNNING;
            }
            if (turnObserver != null && pending != null
                    && nativeId(pending.threadId()) && nativeId(pending.turnId()) && canAwaitTurn()) {
                try {
                    turnObserver.accept(pending.threadId(), pending.turnId());
                } catch (RuntimeException ignored) {
                    // A local observer cannot alter the delivery decision or trigger a new dispatch.
                }
                beforeRequest();
                remaining = Duration.ofNanos(deadline - clock.nanoTime());
                if (!remaining.isPositive()) throw new RoundTimeout();
            }
            var result = opened.awaitCompletion(remaining, preview(opened, delta, round), round.continuation);
            // A failed local pause write cannot undo the server's receipt or turn it into a disconnect.
            round.terminal(result);
            // A device grant has its own quota. It cannot pause the game's subscription or trigger handoff.
            if (round.failureKind == CodexAppServer.FailureKind.USAGE_LIMIT && capabilities.deviceLogin()) {
                round.failureKind = CodexAppServer.FailureKind.RATE_LIMIT;
            }
            if (round.failureKind == CodexAppServer.FailureKind.USAGE_LIMIT) {
                try {
                    opened.markUsageLimited();
                } catch (IOException | RuntimeException failed) {
                    round.pauseWriteFailed = true;
                }
            }
            return result;
        } catch (InterruptedException stopped) {
            throw new InterruptedException("本轮研究已停止。");
        } catch (IOException | RuntimeException error) {
            var reply = error instanceof CodexExchangeException failure ? failure : null;
            if (reply != null) {
                round.diagnostic = new FailureDiagnostic.Exchange(reply.stage(), reply.reason(), reply.rpcError());
                if (reply.completedTool()) round.delivery = Delivery.ACCEPTED;
                else if (attempted && stage == Stage.STARTING && reply.stage() == CodexExchangeException.Stage.BEFORE_WRITE) {
                    round.delivery = Delivery.REJECTED;
                    throw new Notice("本机 Codex 已断开，本轮请求未发出。请核对连接后再继续。");
                }
            }
            boolean rejected = attempted && stage == Stage.STARTING && reply != null
                    && reply.stage() == CodexExchangeException.Stage.REPLY
                    && reply.reason() == CodexExchangeException.Reason.REJECTED && !reply.completedTool()
                    && (reply.rpcError() == CodexRpcError.NONE || reply.rpcError().refused());
            if (rejected) round.delivery = Delivery.REJECTED;
            beforeRequest();
            if (stage == Stage.RUNNING && (expired() || reply != null
                    && reply.reason() == CodexExchangeException.Reason.DEADLINE)) throw new RoundTimeout();
            if (reply != null && reply.rpcError() != CodexRpcError.NONE && !reply.inputTooLong())
                throw new Notice(reply.rpcError().notice());
            if (rejected) {
                if (reply.inputTooLong()) {
                    throw new Notice("本轮输入超过 Codex 可接收的长度，未发给模型。");
                }
                throw new Notice("Codex 已明确拒绝启动本轮讨论，未自动重投。请核对模型和请求设置。");
            }
            if (instructions != null && round.delivery == Delivery.ACCEPTED) {
                throw new IOException("本轮已受理，但未取得完整答复，未采用预览文字。");
            }
            throw new IOException(attempted
                    ? "Codex 请求可能已送达，未确认完整结果。请核对记录，未自动重投。"
                    : "无法启动研究会话，请检查 ChatGPT 方案授权和 Codex 配置。");
        }
    }

    private Consumer<String> preview(ResearchSession opened, Consumer<String> delta, RoundState round) {
        Consumer<String> text = part -> {
            if (part != null && !part.isEmpty()) round.delivery = Delivery.ACCEPTED;
            if (previewAllowed(opened, round)) delta.accept(part);
        };
        if (!(delta instanceof ResponseActivity listener)) return text;
        class Preview implements CodexAppServer.SteerPreview {
            @Override public boolean resetOnSteer() { return publicationApproval != null; }
            @Override public boolean stageReply() { return round.stageReply && listener.stageReply(); }
            @Override public void accept(String part) { text.accept(part); }

            @Override public void chatOpenedPages(List<String> pages) {
                if (chatCitations && previewAllowed(opened, round)) listener.chatOpenedPages(pages);
            }

            @Override public void nativeQueue(BooleanSupplier clear) {
                if (round.idleStage == Stage.CHAT_IDLE) listener.nativeQueue(clear);
            }

            @Override public void chatActivity(String action, String detail) {
                if (round.idleStage == Stage.CHAT_IDLE || stageReply())
                    progress(() -> listener.chatActivity(action, detail));
            }

            void progress(Runnable display) {
                try {
                    if (previewAllowed(opened, round)) display.run();
                } catch (RuntimeException ignored) {
                    // Optional progress cannot establish acceptance or interrupt collection of the receipt.
                }
            }

            @Override public void activity(Phase phase) { progress(() -> listener.activity(phase)); }
        }
        if (!(listener instanceof CodexAppServer.DrawPreview)) return new Preview();
        class Draw extends Preview implements CodexAppServer.DrawPreview {
            @Override public void searchQuery(String query) {
                progress(() -> listener.searchQuery(query));
            }
            @Override public void openedPage(String url) {
                progress(() -> listener.openedPage(url));
            }
            @Override public void drawCommentary(String text) {
                progress(() -> listener.drawCommentary(text));
            }

            @Override public void drawSummary(String text) {
                progress(() -> listener.drawSummary(text));
            }
        }
        return new Draw();
    }

    private boolean previewAllowed(ResearchSession opened, RoundState round) {
        // This process can already be running the next chat question when an old listener fires.
        if (!running() || round.finished.getCount() == 0 || Thread.currentThread().isInterrupted()) return false;
        if (!authorized(opened)) throw new IllegalStateException("研究授权已变更。");
        return running() && round.finished.getCount() != 0 && !Thread.currentThread().isInterrupted();
    }

    /** Only the exact callback installed for this live chat turn may extend it. A reused
     * Codex process, a paper request or the next chat turn never inherit this capability. */
    public boolean steerChat(Runnable approval, String text, Runnable acknowledged) throws IOException {
        if (approval == null || text == null || text.isBlank()) throw new IllegalArgumentException();
        synchronized (controls) {
            ResearchSession target;
            synchronized (this) {
                if (!running() || approval != chatApproval || Thread.currentThread().isInterrupted()) return false;
                target = session;
                sendingInstruction = true;
            }
            try {
                approval.run();
                requireSendGrant(target);
                target.steer(text);
                requireGrant(target);
                approval.run();
                // Completion takes controls before publishing the turn. Publish the receipt first.
                acknowledged.run();
                return true;
            } finally {
                synchronized (this) { sendingInstruction = false; }
            }
        }
    }

    /** Send a separately approved instruction to this turn only. Delivery does not imply adoption. */
    public void steer(String approvedText) throws IOException {
        steer(null, approvedText);
    }

    /** A delayed instruction from a previous request must never reach a newer turn on the same agent. */
    public void steer(UUID request, String approvedText) throws IOException {
        steerIfAllowed(request, approvedText, () -> true);
    }

    /** A paused request can still receive a final answer while refusing a new instruction. */
    public boolean steerIfAllowed(UUID request, String approvedText, BooleanSupplier continuation) throws IOException {
        if (approvedText == null || approvedText.isBlank()) {
            throw new IllegalArgumentException("补充说明不能为空。");
        }
        synchronized (controls) {
            ResearchSession target;
            synchronized (this) {
                if (!running() || chatInstructions != null || !Objects.equals(request, steerRequest)) {
                    throw new IOException("当前没有可补充说明的研究请求。");
                }
                if (Thread.currentThread().isInterrupted()) throw new IOException("本次补充说明已取消，未发送。");
                target = session;
                sendingInstruction = true;
            }
            try {
                requireSendGrant(target);
                if (publicationApproval != null) publicationApproval.run();
                if (!continuation.getAsBoolean()) return false;
                if (!running()) throw new IOException();
                // A sender interrupted while waiting for the controls or grant has sent nothing.
                // Leave the paper running so it can receive a later approved instruction.
                if (!Thread.currentThread().isInterrupted()) {
                    target.steer(approvedText);
                    if (!running()) throw new IOException();
                    requireGrant(target);
                    if (publicationApproval != null) publicationApproval.run();
                    // The grant lookup may have waited while the turn was cancelled or expired.
                    if (!running()) throw new IOException();
                    return true;
                }
            } catch (CodexExchangeException error) {
                // A matched refusal settles only this supplement. The original grant and turn stay in force.
                if (!error.rpcError().refused()) shutdown();
                throw error;
            } catch (IOException | RuntimeException error) {
                shutdown();
                throw new IOException("补充说明送达情况不明，本轮已停止，未自动重投。");
            } finally {
                synchronized (this) {
                    sendingInstruction = false;
                }
            }
            throw new IOException("本次补充说明已取消，未发送。");
        }
    }

    /** Request interruption of a running turn, then stop its isolated process. Idempotent. */
    public void cancel() throws IOException {
        boolean blocked;
        synchronized (this) {
            if (cancelRequested) return;
            cancelRequested = true;
            blocked = stage == Stage.RUNNING && sendingInstruction;
        }
        // A pending steer holds controls until its acknowledgement. Closing directly stops
        // both receivers without waiting for that lock.
        if (blocked) {
            shutdown();
            throw new IOException("已停止本机进程，未确认服务端中断。");
        }
        synchronized (controls) {
            ResearchSession target;
            synchronized (this) {
                if (stage == Stage.CLOSED || stage == Stage.FINISHED) {
                    return;
                }
                target = stage == Stage.RUNNING ? session : null;
                stage = Stage.CANCELLING;
            }
            try {
                if (target != null && (!automatic || !expired())) {
                    target.interrupt();
                }
            } catch (IOException | RuntimeException error) {
                throw new IOException("已停止本机进程，未确认服务端中断。");
            } finally {
                shutdown();
            }
        }
    }

    private boolean authorized(ResearchSession target) {
        return target.authorized() && capabilities.valid();
    }

    private void requireGrant(ResearchSession target) throws IOException {
        if (!authorized(target)) {
            throw new IOException("本轮授权或所选账号已改变，未采用回复。");
        }
    }

    private void checkOpen() throws InterruptedException {
        if (cancelRequested || stage == Stage.CLOSED || stage == Stage.CANCELLING
                || Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("本轮研究已停止。");
        }
    }

    /** Hard-stop pending work, including startup. Retain the private request directory for reconciliation. */
    @Override public void close() {
        // The worker sets CLOSED before releasing the process and advisor. A caller closing
        // during that release must still veto delivery of the completed proposal.
        cancelRequested = true;
        try {
            shutdown();
        } catch (IOException failed) {
            throw new IllegalStateException(failed.getMessage());
        }
    }

    private void shutdown() throws IOException {
        shutdown(null);
    }

    private void shutdown(RoundState timedOut) throws IOException {
        ResearchSession target;
        synchronized (this) {
            if (stage == Stage.CLOSED) {
                return;
            }
            stage = Stage.CLOSED;
            if (worker != null && worker != Thread.currentThread()) {
                if (timedOut != null && !cancelRequested && !worker.isInterrupted()) {
                    timedOut.interruptedByDeadline = true;
                }
                worker.interrupt();
            }
            worker = null;
            pendingTurn = null;
            failureObserver = null;
            target = session;
            session = null;
        }
        try {
            try {
                if (target != null) target.close();
            } finally {
                release.accept(this);
            }
        } catch (RuntimeException failed) {
            throw new IOException("未确认本机 Codex 进程已关闭。请核对原请求，未自动重投。");
        }
    }
}
