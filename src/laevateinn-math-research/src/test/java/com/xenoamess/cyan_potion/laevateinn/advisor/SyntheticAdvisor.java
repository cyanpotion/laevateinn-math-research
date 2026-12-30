package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Function;

/** Exercise desktop registration, catalog and Responses routing on loopback only. */
public final class SyntheticAdvisor {
    private SyntheticAdvisor() { }

    public static Advisor open(Path home, Path profile, int port) throws IOException {
        var accounts = SyntheticAccounts.open(profile);
        var client = LoopbackResponses.open(port);
        return new Advisor(home, accounts, id -> new AdvisorService.Registered(accounts, id, client));
    }

    /** Simulate a remembered desktop sign-in, including a fresh roster on every open. */
    public static Advisor remembered(Path home, Path profile, int port) throws IOException {
        return remembered(home, profile, port, id -> SyntheticAccounts.Refresh.OK);
    }

    public static Advisor remembered(Path home, Path profile, int port,
                                     Function<UUID, SyntheticAccounts.Refresh> refresh) throws IOException {
        var accounts = SyntheticAccounts.restore(profile, refresh);
        var client = LoopbackResponses.open(port);
        return new Advisor(home, accounts, id -> new AdvisorService.Registered(accounts, id, client), true);
    }

    /** Only exercise registration and login. No model catalog or Responses endpoint is started. */
    public static Advisor open(Path home, Path profile, SyntheticAccounts.Login login) throws IOException {
        var accounts = SyntheticAccounts.open(profile, login);
        var client = LoopbackResponses.open(0);
        return new Advisor(home, accounts, id -> new AdvisorService.Registered(accounts, id, client));
    }
}
