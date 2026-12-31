package com.xenoamess.cyan_potion.laevateinn.provider;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** An execution adapter bound to one approved connection. Never accepts credentials in a request. */
public interface ResearchProvider extends AutoCloseable {
    enum Capability { WEB_SEARCH, LIVE_STEER }

    enum WebSearch {
        DISABLED, OPTIONAL, REQUIRED;

        public static WebSearch forRequirement(boolean required) {
            return required ? REQUIRED : DISABLED;
        }
    }

    String id();
    String label();
    Set<Capability> capabilities();

    /** Create a new, isolated session. Do not dispatch a request before execute. */
    Session open(Request request) throws IOException;

    /** End this delegation, including any idle native thread retained between coordinator requests. */
    @Override default void close() { }

    /** Only a coordinator can edit a workspace. A peer reviewer may read a frozen evidence set. */
    record Request(UUID id, Message message, String model, String effort, WebSearch searchMode, boolean independent,
                   ResearchTools tools, boolean stageReply) {
        public Request(UUID id, Message message, String model, String effort, boolean search, boolean independent,
                       ResearchTools tools, boolean stageReply) {
            this(id, message, model, effort, WebSearch.forRequirement(search), independent, tools, stageReply);
        }

        public boolean search() { return searchMode != WebSearch.DISABLED; }

        public Request(UUID id, Message message, String model, String effort, boolean search, boolean independent,
                       ResearchTools tools) {
            this(id, message, model, effort, search, independent, tools, false);
        }

        public Request(UUID id, Message message, String model, String effort, boolean search, boolean independent) {
            this(id, message, model, effort, search, independent, null);
        }

        public Request {
            Objects.requireNonNull(id);
            Objects.requireNonNull(message);
            Objects.requireNonNull(model);
            Objects.requireNonNull(effort);
            Objects.requireNonNull(searchMode);
            if (independent && tools != null && !tools.readOnlyReview()) {
                throw new IllegalArgumentException("Independent reviews cannot access the research workspace");
            }
            if (searchMode == WebSearch.OPTIONAL && (independent || tools == null || !stageReply)) {
                throw new IllegalArgumentException("Optional search requires an approved coordinator workspace");
            }
        }
        @Override public String toString() { return "Research request " + id; }
    }

    record Result(String text, List<String> searchSources, long inputTokens, long outputTokens) {
        public Result {
            Objects.requireNonNull(text);
            searchSources = List.copyOf(searchSources);
        }
        @Override public String toString() { return "Research result"; }
    }

    /** Each POST after the initial reservation needs a separate grant before sending. */
    interface Posts {
        default int maxRequests() { return Integer.MAX_VALUE; }
        /** Settle the interrupted POST, then reserve a new request for the same work. */
        default UUID reconnect(boolean accepted) throws IOException, InterruptedException {
            throw new IOException("本次请求未获准自动重连。");
        }
        void beforeTool(long inputTokens, long outputTokens) throws IOException, InterruptedException;
        UUID next() throws IOException, InterruptedException;
    }

    /** A pause prevents new sends and tool calls. It does not invalidate a reply already received. */
    record Control(BooleanSupplier valid, Supplier<Duration> remaining, Posts posts, BooleanSupplier continuation) {
        public Control(BooleanSupplier valid, Supplier<Duration> remaining, Posts posts) {
            this(valid, remaining, posts, () -> true);
        }

        public Control(BooleanSupplier valid, Supplier<Duration> remaining) {
            this(valid, remaining, null);
        }

        public Duration check() throws ResearchPilot.Unavailable {
            if (!valid.getAsBoolean()) throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
            Duration time = remaining.get();
            if (!time.isPositive()) throw ResearchPilot.Unavailable.budget();
            return time;
        }
    }

    /** One request only. close must also cancel an in-flight request and tolerate repeat calls. */
    interface Session extends AutoCloseable {
        Result execute(Control control) throws IOException, InterruptedException;
        /** Ordered public activity. Independent reviews may report counts only, never queries or review material. */
        default Result execute(Control control, Consumer<String> activity) throws IOException, InterruptedException {
            return execute(control);
        }
        default void steer(String text) throws IOException { }
        /** A transport without an explicit turn acknowledgement cannot attest to delivery. */
        default boolean steerConfirmed(String text) throws IOException {
            steer(text);
            return false;
        }
        @Override void close();
    }
}
