package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

/** Bind the loopback app-server to the selected synthetic login for one discussion. */
public final class SyntheticDiscussion {
    private SyntheticDiscussion() {}

    public static ResearchAgent bind(ChatGptAccounts accounts, UUID owner, Path state, UUID request,
                                     RuleLoader rules, CodexAppServer server) throws IOException {
        return bind(accounts, owner, state, request, rules, server, false);
    }

    public static ResearchAgent bind(ChatGptAccounts accounts, UUID owner, Path state, UUID request,
                                     RuleLoader rules, CodexAppServer server, boolean webSearch) throws IOException {
        var grant = ResearchSession.grant(() -> accounts.profiles().stream()
                .filter(p -> owner.equals(p.id()) && p.selected() && !p.usageLimited())
                .findFirst().flatMap(ChatGptAccounts.Profile::identity));
        return new ResearchAgent(state, request, rules, "gpt-5.4", "high", ignored -> {},
                network -> () -> directory -> new ResearchSession.Native(server,
                        () -> accounts.markUsageLimited(owner), grant), accounts, System::nanoTime, webSearch);
    }
}
