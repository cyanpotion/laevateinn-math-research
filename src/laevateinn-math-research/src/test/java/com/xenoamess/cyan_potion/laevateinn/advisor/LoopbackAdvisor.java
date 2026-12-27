package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Bind a single synthetic desktop delegation to the native process owned by CodexRoundProbeTest. */
public final class LoopbackAdvisor {
    private final AtomicReference<UUID> requestId = new AtomicReference<>();
    private volatile ResearchAgent agent;

    public UUID requestId() { return requestId.get(); }

    public boolean running() {
        return agent != null && agent.running();
    }

    public Advisor open(ChatGptAccounts accounts, UUID owner, Path installed, RuleLoader rules, CodexAppServer server)
            throws IOException {
        var client = LoopbackResponses.open(0);
        Advisor.CodexFactory factory = (roster, id, binary, state, request, loader, model, effort, release) -> {
            assertTrue(requestId.compareAndSet(null, request), "Unexpected second research dispatch");
            assertEquals(owner, id);
            assertEquals(installed, binary);
            assertEquals("gpt-5.4", model);
            assertEquals("high", effort);
            agent = assertDoesNotThrow(() -> SyntheticDiscussion.bind(roster, id, state, request, loader, server));
            return agent;
        };
        var advisor = new Advisor(rules, accounts, id -> new AdvisorService.Registered(accounts, id, client),
                false, factory);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-5.4", "Test", List.of("high"))));
        advisor.select("gpt-5.4", "high");
        return advisor;
    }
}
