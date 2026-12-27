package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexNetwork;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** A fresh server and thread for exactly one authorized proposal. No resume or retry path. */
interface ResearchSession extends AutoCloseable {
    /** Separating token refresh from process creation permits a deadline check between them. */
    @FunctionalInterface
    interface Provider {
        Launcher authorize() throws IOException, InterruptedException;
    }

    @FunctionalInterface
    interface Launcher {
        ResearchSession open(Path directory) throws IOException, InterruptedException;
    }

    /** Recheck the same local grant, without refreshing tokens or reusing a newer login. */
    boolean authorized();
    default void observeRateLimits(Consumer<JsonNode> observer) {}
    void startThread(String model) throws IOException;
    void startRoundThread(String model, String instructions) throws IOException;
    void startTurn(String text, String effort) throws IOException;
    CodexAppServer.Completion awaitCompletion(Duration timeout, Consumer<String> delta) throws IOException;
    void steer(String text) throws IOException;
    void interrupt() throws IOException;
    @Override void close();

    static Provider authorized(ChatGptAuth auth, Path executable, CodexNetwork network) {
        return () -> {
            String token = auth.accessToken();
            var grant = grant(auth::account);
            return directory -> new Native(CodexAppServer.open(executable, directory, token, network), () -> {}, grant);
        };
    }

    static Provider authorized(ChatGptAccounts accounts, UUID owner, Path executable, CodexNetwork network) {
        return () -> {
            String token = accounts.accessToken(owner);
            var grant = grant(() -> accounts.profiles().stream()
                    .filter(p -> p.id().equals(owner) && p.selected() && !p.usageLimited())
                    .findFirst().flatMap(ChatGptAccounts.Profile::identity));
            return directory -> new Native(CodexAppServer.open(executable, directory, token, network),
                    () -> accounts.markUsageLimited(owner), grant);
        };
    }

    static BooleanSupplier grant(Supplier<Optional<ChatGptAuth.Account>> current) throws IOException {
        var original = current.get().filter(ChatGptAuth.Account::planEnabled)
                .orElseThrow(() -> new IOException("本次研究的 ChatGPT 授权已失效。"));
        // Login and token replacement each create a new account object, even for the same label.
        return () -> current.get().orElse(null) == original;
    }

    @FunctionalInterface
    interface UsageStop {
        void mark() throws IOException;
    }

    record Native(CodexAppServer server, UsageStop usageStop, BooleanSupplier grant) implements ResearchSession {
        @Override public boolean authorized() {
            return grant.getAsBoolean();
        }

        @Override public void observeRateLimits(Consumer<JsonNode> observer) {
            server.observeRateLimits(observer);
        }

        @Override public void startThread(String model) throws IOException {
            server.startThread(model);
        }

        @Override public void startRoundThread(String model, String instructions) throws IOException {
            server.startRoundThread(model, instructions);
        }

        @Override public void startTurn(String text, String effort) throws IOException {
            server.startTurn(text, effort);
        }

        @Override public CodexAppServer.Completion awaitCompletion(Duration timeout, Consumer<String> delta)
                throws IOException {
            var completion = server.awaitCompletion(timeout, delta);
            if (completion.failureKind() == CodexAppServer.FailureKind.USAGE_LIMIT) {
                usageStop.mark();
            }
            return completion;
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
