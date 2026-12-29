package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;

import java.lang.ref.WeakReference;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/** Run-local chat and draw counts for the current login. No transcripts or account labels are retained. */
final class StudioChatUsage {
    private final Map<UUID, Totals> registrations = new HashMap<>();

    private static final class Count {
        private BigInteger reported = BigInteger.ZERO;
        private long missing;

        private void add(long tokens) {
            if (tokens < 0) missing++;
            else reported = reported.add(BigInteger.valueOf(tokens));
        }

        private String detail(long turns, String unit) {
            if (missing == 0) return reported.toString();
            String unknown = missing + " " + unit + "未知";
            return missing == turns ? unknown : "已报 " + reported + "，" + unknown;
        }
    }

    private static final class Usage {
        private final Count input = new Count(), output = new Count();
        private long turns;

        void add(long sent, long received) {
            turns++;
            input.add(sent);
            output.add(received);
        }

        String detail(String source, String unit) {
            return "本次运行 · 当前登录" + source + " " + turns + " " + unit + "\n输入 token  "
                    + input.detail(turns, unit) + "  ·  输出 token  " + output.detail(turns, unit);
        }

        boolean known() { return input.missing < turns || output.missing < turns; }
        boolean partial() { return input.missing > 0 || output.missing > 0; }
        BigInteger reported() { return input.reported.add(output.reported); }
    }

    private static final class Totals {
        private final WeakReference<Account> login;
        private final Usage chat = new Usage(), draw = new Usage();

        private Totals(Account identity) {
            login = new WeakReference<>(identity);
        }
    }

    // As with usage windows, compare login instances. Equal labels and the same registration UUID
    // do not identify the same login after signing out and back in.
    private Totals registration(Profile approved, List<Profile> current) {
        var login = approved.identity().orElse(null);
        if (login == null || current.stream().noneMatch(row -> row.id().equals(approved.id())
                && row.identity().orElse(null) == login)) return null;
        return registrations.compute(approved.id(), (id, prior) ->
                prior != null && prior.login.refersTo(login) ? prior : new Totals(login));
    }

    synchronized void completed(Profile approved, List<Profile> current, long input, long output) {
        var totals = registration(approved, current);
        if (totals != null) totals.chat.add(input, output);
    }

    // A background draw can finish while the game thread is replacing a registration's login.
    synchronized void drawCompleted(Profile approved, Supplier<List<Profile>> current, long input, long output) {
        var totals = registration(approved, current.get());
        if (totals != null) totals.draw.add(input, output);
    }

    private Totals current(Profile profile) {
        var totals = registrations.get(profile.id());
        return totals != null && profile.identity().isPresent() && totals.login.refersTo(profile.identity().get())
                ? totals : null;
    }

    synchronized String detail(Profile profile) {
        var totals = current(profile);
        if (totals == null) return "";
        String chat = totals.chat.turns == 0 ? "" : totals.chat.detail("已完成聊天", "轮");
        if (totals.draw.turns == 0) return chat;
        return chat + (chat.isEmpty() ? "" : "\n") + totals.draw.detail("已收到抽卡回复", "次");
    }

    synchronized String card(Profile profile) {
        var totals = current(profile);
        if (totals == null) return "";
        if (!totals.chat.known() && !totals.draw.known()) return "未知";
        var amount = totals.chat.reported().add(totals.draw.reported());
        return totals.chat.partial() || totals.draw.partial() ? "已报 " + amount : amount.toString();
    }
}
