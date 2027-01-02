package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.TokenUse;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexCapabilities;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexNetwork;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatMaterials;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** One isolated server. Only a new authorized request may import a verified native checkpoint. */
interface ResearchSession extends AutoCloseable {
    /** Separating token refresh from process creation permits a deadline check between them. */
    @FunctionalInterface
    interface Provider {
        Launcher authorize() throws IOException, InterruptedException;
        default Launcher authorizeResearch() throws IOException, InterruptedException { return authorize(); }
    }

    @FunctionalInterface
    interface Launcher {
        ResearchSession open(Path directory) throws IOException, InterruptedException;

        default ResearchSession open(Path directory, CodexMcpServices services, CodexCapabilities capabilities)
                throws IOException, InterruptedException {
            return open(directory);
        }
    }

    /** Recheck the same local grant, without refreshing tokens or reusing a newer login. */
    boolean authorized();
    default boolean connected() { return true; }
    /** Used only between completed turns. An active turn must still be able to receive its result. */
    default boolean reusable() { return true; }
    default void questions(Consumer<com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Card> display,
                           com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Guard guard) { }
    default void enableChatCitations() {}
    default void enableStageReply() { }
    default void enableResearchTools(ResearchTools tools) throws IOException {
        throw new IOException("此连接不支持论文工作区工具。");
    }
    default void observeRateLimits(Consumer<JsonNode> observer) {}
    void startThread(String model) throws IOException;
    void startRoundThread(String model, String instructions) throws IOException;
    default void startChatThread(String model, String instructions, long contextWindow, long autoCompactTokenLimit)
            throws IOException {
        startRoundThread(model, instructions);
    }
    default void injectChatHistory(List<Turn> history) throws IOException {
        throw new IOException("此连接不支持载入聊天历史。");
    }
    default void startCoordinatorThread(String model, long contextWindow, long autoCompactTokenLimit) throws IOException {
        throw new IOException("此连接不支持主笔连续研究。");
    }
    default void startCoordinatorTurn(String instructions, String text, String effort, ResearchTools tools)
            throws IOException {
        throw new IOException("此连接不支持主笔连续研究。");
    }
    void startTurn(String text, String effort) throws IOException;
    default void startChatTurn(String text, String effort, ChatMaterials materials) throws IOException {
        throw new IOException("此连接不支持聊天附件。");
    }
    default Optional<CodexAppServer.PendingTurn> pendingTurn() { return Optional.empty(); }
    default boolean canAwait(CodexAppServer.PendingTurn turn) { return false; }
    CodexAppServer.Completion awaitCompletion(Duration timeout, Consumer<String> delta) throws IOException;
    default CodexAppServer.Completion awaitCompletion(Duration timeout, Consumer<String> delta,
                                                       BooleanSupplier continuation) throws IOException {
        return awaitCompletion(timeout, delta);
    }
    default void markUsageLimited() throws IOException {}
    void steer(String text) throws IOException;
    void interrupt() throws IOException;
    @Override void close();

    static Function<CodexNetwork, Provider> authorized(ChatGptAuth auth, Path executable) {
        return authorized(auth, executable, false);
    }

    static Function<CodexNetwork, Provider> authorized(ChatGptAuth auth, Path executable, boolean webSearch) {
        return authorized(auth::account, auth::accessTokenFor, auth::tokenValidity, executable, () -> {}, webSearch);
    }

    static Function<CodexNetwork, Provider> authorized(ChatGptAccounts accounts, UUID owner, Path executable) {
        return authorized(accounts, owner, executable, false);
    }

    static Function<CodexNetwork, Provider> authorized(ChatGptAccounts accounts, UUID owner, Path executable,
                                                       boolean webSearch) {
        return authorized(() -> accounts.profiles().stream()
                        .filter(p -> p.id().equals(owner) && p.selected() && !p.usageLimited())
                        .findFirst().flatMap(ChatGptAccounts.Profile::identity),
                use -> accounts.accessToken(owner, use), (issued, use) -> accounts.tokenValidity(owner, issued, use),
                executable, () -> accounts.markUsageLimited(owner), webSearch);
    }

    @FunctionalInterface
    interface TokenSource {
        String accessToken(TokenUse use) throws IOException, InterruptedException;
    }

    private static Function<CodexNetwork, Provider> authorized(Supplier<Optional<ChatGptAuth.Account>> current,
                                                                TokenSource source, BiFunction<String, TokenUse, BooleanSupplier> validity,
                                                                Path executable, UsageStop stop,
                                                                boolean webSearch) {
        // Queued papers retain the login approved for them, even if the same registration signs in again.
        var approved = current.get().orElse(null);
        return network -> new Provider() {
            @Override public Launcher authorize() throws IOException, InterruptedException {
                return prepare(TokenUse.STANDARD);
            }

            @Override public Launcher authorizeResearch() throws IOException, InterruptedException {
                return prepare(TokenUse.RESEARCH);
            }

            private Launcher prepare(TokenUse use) throws IOException, InterruptedException {
                var grant = grant(() -> current.get().filter(login -> login == approved));
                String token = source.accessToken(use);
                var reusableToken = validity.apply(token, use);
                return new Launcher() {
                    @Override public ResearchSession open(Path directory) throws IOException {
                        return open(directory, null, CodexCapabilities.NONE);
                    }

                    @Override public ResearchSession open(Path directory, CodexMcpServices services,
                                                         CodexCapabilities capabilities) throws IOException {
                        if (!grant.getAsBoolean()) throw new IOException("本次研究的 ChatGPT 授权已失效。");
                        capabilities.requireValid();
                        var server = services == null
                                ? CodexAppServer.open(executable, directory, token, network, webSearch, capabilities)
                                : services.open(executable, directory, token, network, webSearch, capabilities);
                        return new Native(server, capabilities.deviceLogin() ? () -> {} : stop, grant, reusableToken);
                    }
                };
            }
        };
    }

    static BooleanSupplier grant(Supplier<Optional<ChatGptAuth.Account>> current) throws IOException {
        var original = current.get().filter(ChatGptAuth.Account::planEnabled)
                .orElseThrow(() -> new IOException("本次研究的 ChatGPT 授权已失效。"));
        // A new login replaces the account object. An unchanged token refresh preserves it.
        return () -> current.get().orElse(null) == original;
    }

    @FunctionalInterface
    interface UsageStop {
        void mark() throws IOException;
    }

    record Native(CodexAppServer server, UsageStop usageStop, BooleanSupplier grant,
                  BooleanSupplier reusableToken) implements ResearchSession {
        Native(CodexAppServer server, UsageStop usageStop, BooleanSupplier grant) {
            this(server, usageStop, grant, () -> true);
        }

        @Override public boolean reusable() { return reusableToken.getAsBoolean(); }

        @Override public boolean authorized() {
            return grant.getAsBoolean();
        }

        @Override public boolean connected() { return server.connected(); }

        @Override public void questions(Consumer<com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Card> display,
                                        com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Guard guard) {
            server.questions(display, guard);
        }

        @Override public void enableChatCitations() { server.enableChatCitations(); }

        @Override public void enableStageReply() { server.enableStageReply(); }
        @Override public void enableResearchTools(ResearchTools tools) { server.enableResearchTools(tools); }

        @Override public void observeRateLimits(Consumer<JsonNode> observer) {
            server.observeRateLimits(observer);
        }

        @Override public void startThread(String model) throws IOException {
            server.startThread(model);
        }

        @Override public void startRoundThread(String model, String instructions) throws IOException {
            server.startRoundThread(model, instructions);
        }

        @Override public void startChatThread(String model, String instructions, long contextWindow,
                                              long autoCompactTokenLimit) throws IOException {
            server.startChatThread(model, instructions, contextWindow, autoCompactTokenLimit);
        }

        @Override public void injectChatHistory(List<Turn> history) throws IOException {
            server.injectChatHistory(history);
        }

        @Override public void startCoordinatorThread(String model, long contextWindow, long autoCompactTokenLimit)
                throws IOException {
            server.startCoordinatorThread(model, contextWindow, autoCompactTokenLimit);
        }

        @Override public void startCoordinatorTurn(String instructions, String text, String effort, ResearchTools tools)
                throws IOException {
            server.startCoordinatorTurn(instructions, text, effort, tools);
        }

        @Override public void startTurn(String text, String effort) throws IOException {
            server.startTurn(text, effort);
        }

        @Override public void startChatTurn(String text, String effort, ChatMaterials materials) throws IOException {
            server.startChatTurn(text, effort, materials);
        }

        @Override public Optional<CodexAppServer.PendingTurn> pendingTurn() {
            return server.pendingTurn();
        }

        @Override public boolean canAwait(CodexAppServer.PendingTurn turn) {
            return server.canAwait(turn);
        }

        @Override public CodexAppServer.Completion awaitCompletion(Duration timeout, Consumer<String> delta)
                throws IOException {
            return server.awaitCompletion(timeout, delta);
        }

        @Override public CodexAppServer.Completion awaitCompletion(Duration timeout, Consumer<String> delta,
                                                                  BooleanSupplier continuation) throws IOException {
            return server.awaitCompletion(timeout, delta, continuation);
        }

        @Override public void markUsageLimited() throws IOException {
            usageStop.mark();
        }

        @Override public void steer(String text) throws IOException {
            server.steer(text);
        }

        @Override public void interrupt() throws IOException {
            server.interrupt();
        }

        @Override public void close() {
            server.close();
        }
    }
}
