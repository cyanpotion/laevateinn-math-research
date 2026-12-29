package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.sun.net.httpserver.HttpHandler;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexWebSearchProbeTest;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
class CodexIdleCoordinatorProbeTest {
    private static final Duration WAIT = Duration.ofSeconds(30);

    private static HttpHandler replies(ConcurrentLinkedQueue<String> posts, String answer) {
        return exchange -> {
            try (exchange) {
                posts.add(new String(exchange.getRequestBody().readAllBytes(), UTF_8));
                CodexRoundProbeTest.stream(exchange, CodexWebSearchProbeTest.chatResponse(answer, null, null));
            }
        };
    }

    @Test void lossDuringTheNextGrantLeavesExactlyOnePostPerClaim(@TempDir Path home) throws Exception {
        var prior = new ConcurrentLinkedQueue<String>();
        var current = new ConcurrentLinkedQueue<String>();
        var claims = new ArrayList<Path>();
        var state = home.resolve("claims");
        var releases = new AtomicInteger();
        UUID first = UUID.randomUUID(), next = UUID.randomUUID();
        var schema = JsonNodeFactory.instance.objectNode().put("type", "object");
        schema.putObject("properties");
        var tools = new ResearchTools(List.of(new ResearchTools.Definition("read_example", "Read fixture", schema)),
                (name, args) -> "Synthetic data.");
        CodexRoundProbeTest.runLocal(home.resolve("old"), replies(prior, "First reply."), old ->
                CodexRoundProbeTest.runLocal(home.resolve("new"), replies(current, "Next reply."), fresh -> {
                    try (var agent = new ResearchAgent(state, first, new RuleLoader(home), "gpt-6.3-astra", "medium",
                            directory -> {
                                claims.add(directory);
                                return new ResearchSession.Native(claims.size() == 1 ? old : fresh, () -> {}, () -> true);
                            }, ignored -> releases.incrementAndGet())) {
                        var start = new Message("First rules.", "First question.");
                        var followUp = new Message("Next rules.", "Next question with approved context.");
                        assertEquals("First reply.", agent.executeCoordinatorTurn(first, start, WAIT, tools, () -> {}).text());
                        assertTrue(agent.canContinueCoordinator());
                        assertEquals("Next reply.",
                                agent.executeCoordinatorTurn(next, followUp, WAIT, tools, old::close, true).text());
                        assertFalse(old.connected());
                        assertTrue(agent.canContinueCoordinator());
                        assertEquals(0, releases.get());
                    }
                }));
        assertEquals(1, releases.get());
        assertEquals(List.of(state.resolve(first.toString()), state.resolve(next.toString())), claims);
        assertEquals(1, prior.size());
        assertTrue(prior.element().contains("First question."));
        assertEquals(1, current.size());
        assertTrue(current.element().contains("Next question with approved context."));
        assertTrue(current.element().contains("Next rules."));
        assertFalse(current.element().contains("First question."));
    }
}
