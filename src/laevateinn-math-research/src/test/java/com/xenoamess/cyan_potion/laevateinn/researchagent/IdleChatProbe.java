package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.codex.SyntheticCodexPipe;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** One synthetic app-server process. Its token can age independently of the login. */
public final class IdleChatProbe {
    private IdleChatProbe() { }

    public static ResearchAgent open(Path state, UUID request, String model, String effort,
                                     Supplier<Optional<Account>> login, BooleanSupplier reusableToken,
                                     SyntheticCodexPipe pipe, String thread, String events) {
        return new ResearchAgent(state, request, new RuleLoader(state), model, effort, directory -> {
            var grant = ResearchSession.grant(login);
            var server = pipe.open(directory, events, false, thread, "A", "{\"id\":2,\"result\":{}}");
            return new ResearchSession.Native(server, () -> {}, grant, reusableToken);
        }, ignored -> {});
    }
}
