package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexNetwork;
import com.xenoamess.cyan_potion.laevateinn.codex.SyntheticCodexPipe;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Consumer;

/** In-memory app-server with a controllable interval between thread/start and turn/start. */
public final class SyntheticCodexCheck {
    private final String threadId;
    private final String turnId;
    public String events;
    public String historyReply;
    public boolean approvals;
    public Runnable beforeHistory = () -> {};
    public Runnable beforeTurn = () -> {};
    public Runnable released = () -> {};
    public SyntheticCodexPipe pipe;
    public CodexNetwork route;

    public SyntheticCodexCheck() {
        this("T", "A");
    }

    public SyntheticCodexCheck(String threadId, String turnId) {
        this.threadId = threadId;
        this.turnId = turnId;
    }

    public ResearchAgent bind(ChatGptAccounts accounts, UUID owner, Path executable, Path state, UUID request,
                              RuleLoader rules, String model, String effort, Consumer<ResearchAgent> release) {
        return bindRequest(accounts, owner, executable, state, request, rules, model, effort, false, release);
    }

    public ResearchAgent bindRequest(ChatGptAccounts accounts, UUID owner, Path executable, Path state, UUID request,
                                     RuleLoader rules, String model, String effort, boolean webSearch,
                                     Consumer<ResearchAgent> release) {
        return new ResearchAgent(state, request, rules, model, effort, release.andThen(agent -> released.run()),
                network -> () -> directory -> {
                    route = network;
                    pipe = new SyntheticCodexPipe();
                    var grant = ResearchSession.grant(() -> accounts.profiles().stream()
                            .filter(p -> owner.equals(p.id()) && p.selected() && !p.usageLimited())
                            .findFirst().flatMap(ChatGptAccounts.Profile::identity));
                    boolean restore = historyReply != null;
                    return new ResearchSession.Native(pipe.open(directory, events, webSearch, threadId, turnId,
                            historyReply, approvals),
                            () -> accounts.markUsageLimited(owner),
                            new java.util.function.BooleanSupplier() {
                                private int checks;
                                @Override public boolean getAsBoolean() {
                                    checks++;
                                    if (restore && checks == 2) beforeHistory.run();
                                    if (checks == (restore ? 3 : 2)) beforeTurn.run();
                                    return grant.getAsBoolean();
                                }
                            });
                }, accounts, System::nanoTime, webSearch);
    }
}
