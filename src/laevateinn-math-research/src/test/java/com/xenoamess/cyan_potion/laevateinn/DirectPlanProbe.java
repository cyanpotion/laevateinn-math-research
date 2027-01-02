package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Explicit local desktop check. No MCP bridge, game save, paper library or token argument. */
public final class DirectPlanProbe {
    private DirectPlanProbe() {}

    enum Result {
        INVALID_OPTIONS, NO_ROSTER, ACCOUNT_UNAVAILABLE, ACCOUNT_BUSY, ROUTE_UNAVAILABLE,
        CODEX_UNVERIFIED, LOCAL_READY, CATALOG_FAILED, MODEL_UNAVAILABLE, REPLY_UNCONFIRMED,
        WRONG_ANSWER, PASSED, DIRECT_PASSED_CODEX_UNCONFIRMED, DIRECT_PASSED_CODEX_WRONG_ANSWER, BOTH_PASSED
    }

    public static void main(String[] args) {
        Result result = run(System.getenv("LAEVATEINN_DIRECT_CHECK_PROFILE"), List.of(args),
                System.getenv("LAEVATEINN_COMPARE_GAME"));
        // Never print exceptions, paths, registration data or service output.
        System.out.println("DIRECT_PLAN " + result.name());
        if (result != Result.LOCAL_READY && result != Result.PASSED && result != Result.BOTH_PASSED) System.exit(1);
    }

    static Result run(String directory, List<String> options, String game) {
        boolean compare = options.size() == 2 && "--compare-codex".equals(options.getLast());
        if ((!compare && options.size() != 1) || directory == null || directory.isBlank())
            return Result.INVALID_OPTIONS;
        boolean send = "--send-example".equals(options.getFirst());
        if (!send && !"--local-only".equals(options.getFirst())) return Result.INVALID_OPTIONS;
        CodexRuntime codex;
        try {
            codex = compare ? new CodexRuntime(Path.of(game)) : null;
            // Reject a broken installation before consuming either turn. Verify again at launch.
            if (compare) codex.verified();
        } catch (IOException | RuntimeException unavailable) {
            return Result.CODEX_UNVERIFIED;
        }
        try {
            Path profile = Path.of(directory);
            if (!profile.isAbsolute() || !profile.equals(profile.normalize())) return Result.INVALID_OPTIONS;
            // Opening a new or legacy profile through the account picker would create a roster.
            if (!Files.isRegularFile(profile.resolve("accounts/roster.json"), NOFOLLOW_LINKS)) return Result.NO_ROSTER;
            var network = new NetworkProxy(profile);
            if (network.damaged()) return Result.ROUTE_UNAVAILABLE;
            Path home = Path.of(System.getProperty("user.home"));
            try (var advisor = Advisor.withAccounts(home, profile, network, true)) {
                Runnable verifyRoute = () -> {
                    var current = new NetworkProxy(profile);
                    if (current.damaged() || !current.setting().equals(network.setting()))
                        throw new CancellationException();
                };
                return check(advisor, send, verifyRoute, codex == null ? null : (owner, choice) -> {
                    var executable = codex.verified();
                    verifyRoute.run();
                    return advisor.checkCodexPlan(owner, choice, executable, home.resolve("codex-checks"), network);
                });
            }
        } catch (IOException | RuntimeException unavailable) {
            return Result.ACCOUNT_UNAVAILABLE;
        }
    }

    @FunctionalInterface
    interface Comparison {
        boolean check(Profile owner, Advisor.Choice choice) throws IOException, InterruptedException;
    }

    static Result check(Advisor advisor, boolean send, Runnable verifyRoute, Comparison compare) {
        advisor.followPriority();
        var profiles = advisor.profiles();
        var owner = profiles.stream().filter(Profile::selected).findFirst().orElse(null);
        if (owner == null || !owner.availableForNewTask() || !advisor.remembered(owner.id())) {
            return profiles.stream().anyMatch(Profile::restoreBusy) ? Result.ACCOUNT_BUSY : Result.ACCOUNT_UNAVAILABLE;
        }
        if (!send) return Result.LOCAL_READY;

        Result failure = Result.CATALOG_FAILED;
        try {
            long grant = advisor.selectedGrantRevision();
            verifyRoute.run();
            advisor.refreshModels();
            failure = Result.MODEL_UNAVAILABLE;
            var choice = advisor.resolveChoice(null);
            failure = Result.REPLY_UNCONFIRMED;
            // Same fixed example, grant checks and complete-answer comparison as StudioPlanCheck.
            if (!advisor.checkPlan(owner, choice, verifyRoute)) return Result.WRONG_ANSWER;
            if (compare == null) return Result.PASSED;
            failure = Result.DIRECT_PASSED_CODEX_UNCONFIRMED;
            if (advisor.selectedGrantRevision() != grant) return failure;
            return compare.check(owner, choice) ? Result.BOTH_PASSED : Result.DIRECT_PASSED_CODEX_WRONG_ANSWER;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return failure;
        } catch (IOException | RuntimeException rejected) {
            return failure;
        }
    }
}
