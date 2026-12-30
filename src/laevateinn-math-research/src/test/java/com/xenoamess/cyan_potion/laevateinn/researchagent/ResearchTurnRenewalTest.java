package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.Completion;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.FailureKind;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent.UNTIL_COMPLETION;
import static org.junit.jupiter.api.Assertions.*;

class ResearchTurnRenewalTest {
    private static final Message MESSAGE = new Message("Review", "Check the claim");
    @TempDir Path home;
    private final UUID first = UUID.randomUUID();
    private final List<String> events = new ArrayList<>();
    private Session current;

    private ResearchAgent agent(ResearchSession.Provider provider) {
        return new ResearchAgent(home, first, new RuleLoader(home), "test", "high", provider, ignored -> {});
    }

    private static ResearchTools tools() {
        var schema = JsonNodeFactory.instance.objectNode().put("type", "object");
        schema.putObject("properties");
        return new ResearchTools(List.of(new ResearchTools.Definition("read_example", "Read fixture", schema)),
                (name, args) -> fail("Unexpected tool call"));
    }

    @ParameterizedTest
    @CsvSource({"true,false", "true,true", "false,false", "false,true"})
    void stageReplySelectsResearchAuthorizationRegardlessOfTools(boolean stageReply, boolean workspace) throws Exception {
        try (var agent = agent(new Provider())) {
            var answer = agent.executeMeteredRound(MESSAGE, UNTIL_COMPLETION, ignored -> {},
                    workspace ? tools() : null, stageReply);
            assertEquals("final", answer.text());
        }
        assertEquals(List.of(stageReply ? "research" : "ordinary", "open", "send", "reply", "close"), events);
    }

    @Test void aProviderLambdaUsesItsExistingAuthorizationForStageReplies() throws Exception {
        var provider = new Provider();
        try (var agent = agent(provider::authorize)) {
            agent.executeMeteredRound(MESSAGE, UNTIL_COMPLETION, ignored -> {}, null, true);
        }
        assertEquals(List.of("ordinary", "open", "send", "reply", "close"), events);
    }

    @Test void borrowedCoordinatorRenewsOnlyWhenOpeningAReplacementBeforeTheNextSend() throws Exception {
        try (var agent = agent(new Provider())) {
            agent.executeCoordinatorTurn(first, MESSAGE, UNTIL_COMPLETION, tools(), () -> {});
            assertTrue(agent.canContinueCoordinator());
            agent.executeCoordinatorTurn(UUID.randomUUID(), MESSAGE, UNTIL_COMPLETION, tools(), () -> {}, true);
            assertEquals(List.of("research", "open", "send", "reply", "send", "reply"), events);
            assertTrue(agent.canContinueCoordinator());
            var borrowed = current;
            events.clear();
            // The old process becomes stale during the grant check, before the new turn is written.
            agent.executeCoordinatorTurn(UUID.randomUUID(), MESSAGE, UNTIL_COMPLETION, tools(),
                    () -> borrowed.reusable = false, true);
            assertEquals(List.of("close", "research", "open", "send", "reply"), events);
            assertNotSame(borrowed, current);
        }
    }

    @Test void deniedResearchAuthorizationCannotFallBackToOrdinaryAuthorization() {
        try (var agent = agent(new Provider() {
            @Override public ResearchSession.Launcher authorizeResearch() throws IOException {
                events.add("denied");
                throw new IOException("Synthetic refusal");
            }
        })) {
            var failure = assertThrows(ResearchAgent.RoundFailure.class,
                    () -> agent.executeMeteredRound(MESSAGE, UNTIL_COMPLETION, ignored -> {}, null, true));
            assertEquals(ResearchAgent.Delivery.REJECTED, failure.delivery());
            assertEquals(List.of("denied"), events);
        }
    }

    private class Provider implements ResearchSession.Provider {
        @Override public ResearchSession.Launcher authorize() {
            events.add("ordinary");
            return this::open;
        }

        @Override public ResearchSession.Launcher authorizeResearch() throws IOException {
            events.add("research");
            return this::open;
        }

        private ResearchSession open(Path directory) {
            events.add("open");
            current = new Session();
            return current;
        }
    }

    private final class Session implements ResearchSession {
        boolean reusable = true;
        @Override public boolean authorized() { return true; }
        @Override public boolean reusable() { return reusable; }
        @Override public void enableResearchTools(ResearchTools tools) {}
        @Override public void startThread(String model) { fail(); }
        @Override public void startRoundThread(String model, String instructions) {}
        @Override public void startCoordinatorThread(String model, long contextWindow, long autoCompactTokenLimit) {}
        @Override public void startCoordinatorTurn(String instructions, String text, String effort, ResearchTools tools) {
            assertTrue(reusable);
            events.add("send");
        }
        @Override public void startTurn(String text, String effort) { events.add("send"); }
        @Override public Completion awaitCompletion(Duration timeout, Consumer<String> delta) {
            events.add("reply");
            return new Completion("completed", "final", FailureKind.NONE, 0, 23, 17);
        }
        @Override public void steer(String text) { fail(); }
        @Override public void interrupt() { fail(); }
        @Override public void close() { events.add("close"); }
    }
}
