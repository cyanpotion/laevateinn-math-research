package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.function.Consumer;

/** A fresh server and thread for exactly one authorized proposal. No resume or retry path. */
interface ResearchSession extends AutoCloseable {
    @FunctionalInterface
    interface Launcher {
        ResearchSession open(Path directory) throws IOException, InterruptedException;
    }

    void startThread(String model) throws IOException;
    void startTurn(String text, String effort) throws IOException;
    CodexAppServer.Completion awaitCompletion(Duration timeout, Consumer<String> delta) throws IOException;
    void steer(String text) throws IOException;
    void interrupt() throws IOException;
    @Override void close();

    static Launcher authorized(ChatGptAuth auth, Path executable) {
        return directory -> new Native(CodexAppServer.open(executable, directory, auth.accessToken()));
    }

    record Native(CodexAppServer server) implements ResearchSession {
        @Override public void startThread(String model) throws IOException {
            server.startThread(model);
        }

        @Override public void startTurn(String text, String effort) throws IOException {
            server.startTurn(text, effort);
        }

        @Override public CodexAppServer.Completion awaitCompletion(Duration timeout, Consumer<String> delta)
                throws IOException {
            return server.awaitCompletion(timeout, delta);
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
