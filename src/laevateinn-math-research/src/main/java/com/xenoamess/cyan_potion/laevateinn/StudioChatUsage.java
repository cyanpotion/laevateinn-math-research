package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;

import java.lang.ref.WeakReference;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Game-thread totals for accepted chat turns only. No transcripts or account labels are retained. */
final class StudioChatUsage {
    private final Map<UUID, Totals> registrations = new HashMap<>();

    private static final class Count {
        private BigInteger reported = BigInteger.ZERO;
        private long missing;

        private void add(long tokens) {
            if (tokens < 0) missing++;
            else reported = reported.add(BigInteger.valueOf(tokens));
        }

        private String detail(long turns) {
            if (missing == 0) return reported.toString();
            String unknown = missing + " 轮未知";
            return missing == turns ? unknown : "已报 " + reported + "，" + unknown;
        }
    }

    private static final class Totals {
        private final WeakReference<Account> login;
        private final Count input = new Count(), output = new Count();
        private long turns;

        private Totals(Account identity) {
            login = new WeakReference<>(identity);
        }
    }

    // As with usage windows, compare login instances. Equal labels and the same registration UUID
    // do not identify the same login after signing out and back in.
    void completed(Profile approved, List<Profile> current, long input, long output) {
        var login = approved.identity().orElse(null);
        if (login == null || current.stream().noneMatch(row -> row.id().equals(approved.id())
                && row.identity().orElse(null) == login)) return;
        var totals = registrations.compute(approved.id(), (id, prior) ->
                prior != null && prior.login.refersTo(login) ? prior : new Totals(login));
        totals.turns++;
        totals.input.add(input);
        totals.output.add(output);
    }

    private Totals current(Profile profile) {
        var totals = registrations.get(profile.id());
        return totals != null && profile.identity().isPresent() && totals.login.refersTo(profile.identity().get())
                ? totals : null;
    }

    String detail(Profile profile) {
        var totals = current(profile);
        if (totals == null) return "";
        return "本次运行 · 当前登录已完成聊天 " + totals.turns + " 轮\n输入 token  "
                + totals.input.detail(totals.turns) + "  ·  输出 token  " + totals.output.detail(totals.turns);
    }

    String card(Profile profile) {
        var totals = current(profile);
        if (totals == null) return "";
        if (totals.input.missing == totals.turns && totals.output.missing == totals.turns) return "未知";
        var amount = totals.input.reported.add(totals.output.reported);
        return totals.input.missing == 0 && totals.output.missing == 0 ? amount.toString() : "已报 " + amount;
    }
}
