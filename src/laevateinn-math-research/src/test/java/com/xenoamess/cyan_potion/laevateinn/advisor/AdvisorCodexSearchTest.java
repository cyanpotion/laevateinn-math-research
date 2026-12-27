package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Only allocate and close request handles. No native process or network request is started. */
class AdvisorCodexSearchTest {
    @TempDir Path home;
    private ChatGptAccounts accounts;
    private UUID owner;
    private static final Advisor.Choice CHOICE = new Advisor.Choice("chosen", "high");

    @BeforeEach void open() throws Exception {
        accounts = SyntheticAccounts.open(home);
        owner = accounts.add("Synthetic");
        accounts.login(owner);
    }

    private void select(Advisor advisor) {
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("chosen", "Test", List.of("high"))));
        advisor.select(CHOICE.slug(), CHOICE.effort());
    }

    @Test void searchIsBoundSeparatelyForEachRequest() throws Exception {
        var client = LoopbackResponses.open(0);
        var modes = new ArrayList<Boolean>();
        Path state = home.resolve("state");
        Path executable = home.resolve("unused");
        Advisor.RequestCodexFactory factory = (list, id, binary, root, request, rules, model, effort, search, release) -> {
            assertEquals(owner, id);
            assertEquals(state.resolve(owner.toString()), root);
            assertEquals(CHOICE, new Advisor.Choice(model, effort));
            modes.add(search);
            return new ResearchAgent(list, id, binary, root, request, rules, model, effort, search, release);
        };
        try (var advisor = new Advisor(new RuleLoader(home), accounts,
                id -> new AdvisorService.Registered(accounts, id, client), false, factory)) {
            select(advisor);
            assertThrows(Advisor.Notice.class,
                    () -> advisor.codex(UUID.randomUUID(), executable, state, UUID.randomUUID(), CHOICE, true));
            try (var search = advisor.codex(owner, executable, state, UUID.randomUUID(), CHOICE, true);
                 var plain = advisor.codex(owner, executable, state, UUID.randomUUID(), CHOICE);
                 var discussion = advisor.codex(executable, state, UUID.randomUUID())) {
                assertEquals(List.of(true, false, false), modes);
                assertFalse(Files.exists(state));
            }
        }
    }

    @Test void legacyFactoryCannotClaimSearchSupport() throws Exception {
        var client = LoopbackResponses.open(0);
        Advisor.CodexFactory legacy = (list, id, binary, root, request, rules, model, effort, release) -> fail();
        try (var advisor = new Advisor(new RuleLoader(home), accounts,
                id -> new AdvisorService.Registered(accounts, id, client), false, legacy)) {
            select(advisor);
            var failed = assertThrows(Advisor.Notice.class,
                    () -> advisor.codex(owner, home.resolve("unused"), home, UUID.randomUUID(), CHOICE, true));
            assertTrue(failed.getMessage().contains("检索"));
        }
    }
}
