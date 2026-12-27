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
import java.util.function.Supplier;

/** An execution adapter bound to one approved connection. Never accepts credentials in a request. */
public interface ResearchProvider {
    enum Capability { WEB_SEARCH, LIVE_STEER }

    String id();
    String label();
    Set<Capability> capabilities();

    /** Create a new, isolated session. Do not dispatch a request before execute. */
    Session open(Request request) throws IOException;

    record Request(UUID id, Message message, String model, String effort, boolean search, boolean independent) {
        public Request {
            Objects.requireNonNull(id);
            Objects.requireNonNull(message);
            Objects.requireNonNull(model);
            Objects.requireNonNull(effort);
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

    /** Call immediately before dispatch, including after any blocking local setup. */
    record Control(BooleanSupplier valid, Supplier<Duration> remaining) {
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
        default void steer(String text) throws IOException { }
        /** A transport without an explicit turn acknowledgement cannot attest to delivery. */
        default boolean steerConfirmed(String text) throws IOException {
            steer(text);
            return false;
        }
        @Override void close();
    }
}
