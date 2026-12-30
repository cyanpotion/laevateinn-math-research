package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.codex.SyntheticCodexPipe;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Request;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.nio.file.Path;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Keep the account grant intact while expiring just the token of one idle process. */
public final class IdleWriterProbe {
    private IdleWriterProbe() {}

    public static ResearchAgent bind(Path home, ChatGptAccounts accounts, UUID owner, Request request,
                                     SyntheticCodexPipe pipe, String events, BooleanSupplier reusableToken) {
        return new ResearchAgent(home.resolve("state"), request.id(), new RuleLoader(home), request.model(),
                request.effort(), ignored -> {}, network -> () -> directory -> {
                    var grant = ResearchSession.grant(() -> accounts.profiles().stream()
                            .filter(p -> owner.equals(p.id()) && p.selected() && !p.usageLimited())
                            .findFirst().flatMap(ChatGptAccounts.Profile::identity));
                    return new ResearchSession.Native(pipe.open(directory, events, request.search()),
                            () -> accounts.markUsageLimited(owner), grant, reusableToken);
                }, accounts, System::nanoTime, request.search());
    }
}
