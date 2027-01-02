package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexApprovals;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Card;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** A desktop preference for this room only. Re-enabling never revives an old conversation. */
final class StudioApprovalAccess {
    private volatile Set<Runnable> sessions;

    boolean enabled() { return sessions != null; }

    // Only the game thread changes the preference. A collector can be blocked in
    // the native reader, so revocation also closes its process off the game thread.
    void set(boolean enabled) {
        if (enabled == enabled()) return;
        var old = sessions;
        sessions = enabled ? ConcurrentHashMap.newKeySet() : null;
        if (old != null) for (var stop : old) {
            if (old.remove(stop)) Thread.startVirtualThread(stop);
        }
    }

    CodexApprovals.Display display(Consumer<Card> display) {
        var granted = sessions;
        return new CodexApprovals.Display() {
            @Override public void accept(Card card) { display.accept(card); }

            @Override public boolean enabled() { return granted != null && granted == sessions; }

            @Override public void watch(Runnable stop) {
                if (granted == null) return;
                granted.add(stop);
                // Closing the preference can race with registration during native startup.
                if (!enabled() && granted.remove(stop)) Thread.startVirtualThread(stop);
            }

            @Override public void unwatch(Runnable stop) {
                if (granted != null) granted.remove(stop);
            }
        };
    }
}
