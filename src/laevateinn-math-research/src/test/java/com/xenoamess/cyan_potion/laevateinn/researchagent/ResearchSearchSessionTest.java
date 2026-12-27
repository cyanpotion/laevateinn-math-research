package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.Completion;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.FailureKind;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class ResearchSearchSessionTest {
    private static final Message QUESTION = new Message("Review", "Check the claim");
    private static final Duration LIMIT = Duration.ofSeconds(10);
    private static final String TEXT = "Draft cites https://example.org/unverified";
    private static final String SOURCE = "https://example.org/verified";
    @TempDir Path home;

    private static class Session implements ResearchSession {
        boolean authorized = true;
        int sends;
        List<String> sources = List.of(SOURCE);
        @Override public boolean authorized() { return authorized; }
        @Override public void startThread(String model) { fail(); }
        @Override public void startRoundThread(String model, String instructions) {
            assertEquals(QUESTION.instructions(), instructions);
        }
        @Override public void startTurn(String text, String effort) {
            assertEquals(QUESTION.input(), text);
            sends++;
        }
        @Override public Completion awaitCompletion(Duration timeout, Consumer<String> delta) {
            return new Completion("completed", TEXT, FailureKind.NONE, 0, 13, 4, false, sources);
        }
        @Override public void steer(String text) { fail(); }
        @Override public void interrupt() { fail(); }
        @Override public void close() { }
    }

    private ResearchAgent search(Session session, Runnable release) {
        return new ResearchAgent(home, UUID.randomUUID(), new RuleLoader(home), "chosen", "high",
                ignored -> release.run(), network -> () -> directory -> session, null, System::nanoTime, true);
    }

    private static final class Preview implements ResponseActivity {
        final List<Phase> phases = new ArrayList<>();
        final List<String> text = new ArrayList<>();
        @Override public void accept(String part) { text.add(part); }
        @Override public void activity(Phase phase) { phases.add(phase); }
    }

    @Test void activityStaysSeparateFromTextAndEndsWithItsOwnSession() throws Exception {
        var preview = new Preview();
        var session = new Session() {
            ResponseActivity stream;
            @Override public Completion awaitCompletion(Duration timeout, Consumer<String> delta) {
                stream = assertInstanceOf(ResponseActivity.class, delta);
                stream.activity(Phase.SEARCHING);
                stream.activity(Phase.SEARCHED);
                assertTrue(preview.text.isEmpty());
                stream.accept("Draft");
                return super.awaitCompletion(timeout, delta);
            }
        };
        try (var agent = search(session, () -> {})) {
            var response = agent.executeMeteredRound(QUESTION, LIMIT, preview);
            assertEquals(new ResearchAgent.MeteredRound(TEXT, 13, 4, List.of(SOURCE)), response);
        }
        var next = new Session() {
            @Override public Completion awaitCompletion(Duration timeout, Consumer<String> delta) {
                assertFalse(delta instanceof ResponseActivity);
                session.stream.activity(Phase.HEARTBEAT);
                session.stream.accept("late");
                return super.awaitCompletion(timeout, delta);
            }
        };
        try (var agent = search(next, () -> {})) {
            agent.executeMeteredRound(QUESTION, LIMIT, ignored -> fail());
        }
        assertEquals(List.of(Phase.SEARCHING, Phase.SEARCHED), preview.phases);
        assertEquals(List.of("Draft"), preview.text);
    }

    @Test void statusNotificationsCannotChangeTheDeliveryReceipt() {
        for (var kind : List.of(FailureKind.MODEL, FailureKind.TEMPORARY)) {
            var preview = new Preview();
            var session = new Session() {
                @Override public Completion awaitCompletion(Duration timeout, Consumer<String> delta) {
                    var stream = assertInstanceOf(ResponseActivity.class, delta);
                    stream.activity(Phase.ACCEPTED);
                    stream.activity(Phase.SEARCHING);
                    return new Completion("failed", "", kind, 0);
                }
            };
            try (var agent = search(session, () -> {})) {
                var failure = assertThrows(ResearchAgent.RoundFailure.class,
                        () -> agent.executeMeteredRound(QUESTION, LIMIT, preview));
                assertEquals(kind == FailureKind.MODEL ? ResearchAgent.Delivery.REJECTED
                        : ResearchAgent.Delivery.UNKNOWN, failure.delivery());
                assertEquals(List.of(Phase.ACCEPTED, Phase.SEARCHING), preview.phases);
                assertTrue(preview.text.isEmpty());
                assertEquals(1, session.sends);
            }
        }
    }

    @Test void failedStatusDisplayAndRevokedGrantDoNotEraseAnAcceptedReceipt() {
        var session = new Session() {
            @Override public Completion awaitCompletion(Duration timeout, Consumer<String> delta) {
                var stream = assertInstanceOf(ResponseActivity.class, delta);
                stream.activity(Phase.CONNECTED);
                authorized = false;
                stream.activity(Phase.SEARCHING);
                return super.awaitCompletion(timeout, delta);
            }
        };
        var phases = new ArrayList<Phase>();
        var display = new ResponseActivity() {
            @Override public void accept(String text) { fail(); }
            @Override public void activity(Phase phase) {
                phases.add(phase);
                throw new IllegalStateException("Display closed");
            }
        };
        try (var agent = search(session, () -> {})) {
            var failure = assertThrows(ResearchAgent.RoundFailure.class,
                    () -> agent.executeMeteredRound(QUESTION, LIMIT, display));
            assertEquals(ResearchAgent.Delivery.ACCEPTED, failure.delivery());
            assertEquals(13, failure.inputTokens());
            assertEquals(4, failure.outputTokens());
            assertEquals(List.of(Phase.CONNECTED), phases);
        }
    }

    @Test void sourcesStayWithOneApprovedTurnAndNeverComeFromProse() throws Exception {
        var live = new Session();
        var old = new Session();
        var missing = new Session();
        missing.sources = List.of();
        try (var search = search(live, () -> {});
             var plain = new ResearchAgent(home, UUID.randomUUID(), new RuleLoader(home), "chosen", "high",
                     directory -> old, ignored -> {});
             var noSources = search(missing, () -> {})) {
            assertThrows(ResearchAgent.Notice.class, () -> search.run(1, "discussion", LIMIT, ignored -> fail()));
            assertEquals(0, live.sends);
            var response = search.executeMeteredRound(QUESTION, LIMIT, ignored -> fail());
            assertEquals(new ResearchAgent.MeteredRound(TEXT, 13, 4, List.of(SOURCE)), response);
            assertThrows(UnsupportedOperationException.class, response.searchSources()::clear);
            assertFalse(response.toString().contains("example.org"));
            var noEvidence = new ResearchAgent.MeteredRound(TEXT, 13, 4);
            assertEquals(noEvidence, plain.executeMeteredRound(QUESTION, LIMIT, ignored -> fail()));
            assertEquals(noEvidence, noSources.executeMeteredRound(QUESTION, LIMIT, ignored -> fail()));
            assertThrows(ResearchAgent.RoundFailure.class, () -> search.executeMeteredRound(QUESTION, LIMIT, ignored -> fail()));
            assertEquals(1, live.sends);
        }
        var original = new ArrayList<>(List.of(SOURCE));
        var copied = new ResearchAgent.MeteredRound(TEXT, 13, 4, original);
        original.clear();
        assertEquals(List.of(SOURCE), copied.searchSources());
    }

    @Test void revokedSearchWithholdsSourcesAndTextButKeepsVerifiedUsage() {
        var session = new Session();
        try (var agent = search(session, () -> session.authorized = false)) {
            var failure = assertThrows(ResearchAgent.RoundFailure.class,
                    () -> agent.executeMeteredRound(QUESTION, LIMIT, ignored -> fail()));
            assertEquals(ResearchAgent.Delivery.ACCEPTED, failure.delivery());
            assertEquals(13, failure.inputTokens());
            assertEquals(4, failure.outputTokens());
            assertFalse(failure.toString().contains("example.org"));
            assertNull(failure.getCause());
            assertEquals(1, session.sends);
        }
    }
}
