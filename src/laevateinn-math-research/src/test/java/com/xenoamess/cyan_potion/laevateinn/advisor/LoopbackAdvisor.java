package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProjectSessions;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/** Bind each synthetic desktop delegation to a native process owned by CodexRoundProbeTest. */
public final class LoopbackAdvisor {
    public record Route(LoopbackAdvisor binding, CodexAppServer server) { }

    private final AtomicReference<UUID> requestId = new AtomicReference<>();
    private volatile ResearchAgent agent;

    public UUID requestId() { return requestId.get(); }

    public boolean running() {
        return agent != null && agent.running();
    }

    public Advisor open(ChatGptAccounts accounts, UUID owner, Path installed, RuleLoader rules, CodexAppServer server)
            throws IOException {
        return open(accounts, owner, installed, rules, paper -> new Route(this, server));
    }

    public static Advisor open(ChatGptAccounts accounts, UUID owner, Path installed, RuleLoader rules,
                               Function<String, Route> byPaper) throws IOException {
        var client = LoopbackResponses.open(0);
        Advisor.CodexFactory factory = (roster, id, binary, state, request, loader, model, effort, release) -> {
            var parent = state.getParent();
            var key = parent.getFileName().toString();
            if (parent.endsWith(ProjectSessions.RUNTIME)) {
                String directory = parent.getParent().getParent().getFileName().toString();
                assertTrue(directory.startsWith("paper-"), directory);
                key = directory.substring("paper-".length());
            }
            var route = byPaper.apply(key);
            assertNotNull(route, key);
            assertTrue(route.binding.requestId.compareAndSet(null, request), "Unexpected second research dispatch");
            assertEquals(owner, id);
            assertEquals(installed, binary);
            assertEquals("gpt-5.4", model);
            assertEquals("high", effort);
            route.binding.agent = assertDoesNotThrow(() ->
                    SyntheticDiscussion.bind(roster, id, state, request, loader, route.server));
            return route.binding.agent;
        };
        var advisor = new Advisor(rules, accounts, id -> new AdvisorService.Registered(accounts, id, client),
                false, factory);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-5.4", "Test", List.of("high"))));
        advisor.select("gpt-5.4", "high");
        return advisor;
    }
}
