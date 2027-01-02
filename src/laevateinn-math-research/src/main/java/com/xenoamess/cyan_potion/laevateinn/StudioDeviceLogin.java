package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexDeviceLogin;

import java.awt.Color;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;

/** A private, single-worker rendezvous. No code, email or service URL enters chat or a saved form. */
final class StudioDeviceLogin {
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x925723);
    private final AtomicReference<Visit> active = new AtomicReference<>();
    // A worker can finish while the desktop is rendering. Keep the privacy mask until the next game-thread update.
    private Visit shown;

    private static final class Visit {
        final Thread worker = Thread.currentThread();
        final CompletableFuture<Boolean> decision = new CompletableFuture<>();
        CodexDeviceLogin.Code code;
        CodexDeviceLogin.Account account;
    }

    CodexDeviceLogin request(ResearchSession s) {
        return new CodexDeviceLogin(code -> show(s, code), account -> confirm(s, account));
    }

    void show(ResearchSession s, CodexDeviceLogin.Code code) {
        if (code == null) {
            var visit = active.get();
            if (visit != null && visit.worker == Thread.currentThread()) retire(s, visit);
            return;
        }
        var visit = new Visit();
        if (!active.compareAndSet(null, visit)) throw new IllegalStateException("Already authorizing");
        s.accountUpdate(() -> {
            if (active.get() != visit) return;
            visit.code = code;
            shown = visit;
        });
    }

    boolean confirm(ResearchSession s, CodexDeviceLogin.Account account) {
        var visit = new Visit();
        if (Thread.currentThread().isInterrupted() || !active.compareAndSet(null, visit)) return false;
        s.accountUpdate(() -> {
            if (active.get() != visit) return;
            visit.account = account;
            shown = visit;
        });
        try {
            return visit.decision.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException failed) {
            return false;
        } finally {
            retire(s, visit);
        }
    }

    private void retire(ResearchSession s, Visit visit) {
        active.compareAndSet(visit, null);
        s.accountUpdate(() -> {
            if (shown == visit) shown = null;
            visit.account = null;
            visit.code = null;
        });
    }

    boolean showing() { return shown != null; }

    void close() {
        shown = null;
        Visit visit = active.getAndSet(null);
        if (visit == null) return;
        visit.code = null;
        visit.account = null;
        visit.decision.complete(false);
        visit.worker.interrupt();
    }

    void press(String id) {
        Visit visit = shown;
        if ("device_cancel".equals(id) && visit != null && active.get() == visit) { close(); return; }
        if ("device_confirm".equals(id) && visit != null && visit.account != null && active.compareAndSet(visit, null)) {
            shown = null;
            visit.account = null;
            visit.decision.complete(true);
        }
    }

    void paint(StudioCanvas c) {
        Visit visit = shown;
        c.controls.clear();
        c.g.setColor(new Color(0x102e29));
        c.g.fillRect(0, 0, 1440, 900);
        c.g.setColor(new Color(0xfff9eb));
        c.g.fillRoundRect(250, 168, 940, 556, 34, 34);
        if (visit == null) return;
        c.title(c.tr("media.device.title"), 310, 247, 32, INK);
        c.g.setColor(new Color(0xcdb586));
        c.g.drawLine(309, 271, 1130, 271);
        if (visit.code != null) {
            c.lines(c.tr("media.device.instructions"), 310, 325, 815, 21, 3, INK);
            c.boundedText(visit.code.verificationUrl(), 310, 436, 26, 810, GOLD);
            c.boundedTitle(visit.code.userCode(), 310, 504, 42, 810, INK);
            c.lines(c.tr("media.device.private"), 310, 555, 810, 19, 2, GOLD);
        } else if (visit.account != null) {
            c.lines(c.tr("media.device.check"), 310, 333, 815, 21, 3, INK);
            c.boundedTitle(visit.account.maskedEmail() + "   ·   " + visit.account.planType(), 310, 450, 34, 810, INK);
            c.lines(c.tr("media.device.duration"), 310, 520, 815, 19, 3, GOLD);
            c.button("device_confirm", c.tr("media.device.confirm"), 757, 624, 370, 56, true, true);
        }
        c.button("device_cancel", c.tr("media.cancel"), 310, 624, 190, 56, false, true);
    }
}
