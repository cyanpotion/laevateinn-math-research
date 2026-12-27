package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;

import java.io.IOException;
import java.nio.file.Path;

/** Exercise desktop registration, catalog and Responses routing on loopback only. */
public final class SyntheticAdvisor {
    private SyntheticAdvisor() { }

    public static Advisor open(Path home, Path profile, int port) throws IOException {
        var accounts = SyntheticAccounts.open(profile);
        var client = LoopbackResponses.open(port);
        return new Advisor(home, accounts, id -> new AdvisorService.Registered(accounts, id, client));
    }

    /** Only exercise registration and login. No model catalog or Responses endpoint is started. */
    public static Advisor open(Path home, Path profile, SyntheticAccounts.Login login) throws IOException {
        var accounts = SyntheticAccounts.open(profile, login);
        var client = LoopbackResponses.open(0);
        return new Advisor(home, accounts, id -> new AdvisorService.Registered(accounts, id, client));
    }
}
