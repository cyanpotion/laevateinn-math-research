package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains.Catalog;

import java.io.IOException;
import java.net.ProxySelector;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;

/** One metadata check per launch. It never occupies the foreground task or modifies a paper. */
final class StudioLeanReleases implements AutoCloseable {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm");
    private Thread worker;
    private volatile boolean closed;
    private boolean checking, unsaved;

    @FunctionalInterface interface Query {
        Catalog fetch(ProxySelector network) throws IOException, InterruptedException;
    }

    record Result(Catalog catalog, boolean saved) { }

    boolean checking() { return checking; }

    void start(Path profile, ProxySelector network, Query query, Consumer<Result> post) {
        if (closed || worker != null) return;
        checking = true;
        worker = Thread.startVirtualThread(() -> {
            Catalog fresh;
            try {
                fresh = query.fetch(network);
                if (fresh.latestStable().isEmpty()) throw new IOException();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                if (!closed) post.accept(new Result(null, false));
                return;
            } catch (IOException | RuntimeException unavailable) {
                if (!closed) post.accept(new Result(null, false));
                return;
            }
            if (closed) return;
            boolean saved = false;
            try {
                LeanToolchains.saveCache(profile, fresh);
                saved = true;
            } catch (IOException | RuntimeException unavailable) {
                // A read-only profile can still use the release verified for this session.
            }
            if (!closed) post.accept(new Result(fresh, saved));
        });
    }

    /** Publish both the status and result on the game thread. Ignore queued completions after close. */
    boolean accept(Result result) {
        if (closed) return false;
        checking = false;
        unsaved = result.catalog() != null && !result.saved();
        return true;
    }

    String description(StudioCanvas c, Catalog catalog) {
        if (!c.language.english()) return description(catalog);
        if (catalog.verified()) {
            return c.format("lean.latest", "version", catalog.latestStable().orElseThrow())
                    + (unsaved ? c.tr("lean.unsaved") : "");
        }
        String status = c.tr(checking ? "lean.checking" : "lean.unverified");
        return status + (catalog.versions().isEmpty() ? c.tr("lean.manual")
                : c.format("lean.cached", "version", catalog.versions().getFirst(),
                        "time", TIME.format(catalog.checkedAt().atZone(ZoneId.systemDefault()))));
    }

    String description(Catalog catalog) {
        if (catalog.verified()) {
            return "最新正式版 " + catalog.latestStable().orElseThrow() + (unsaved ? " · 未能保存" : "");
        }
        String status = checking ? "正在核对" : "本次未确认";
        if (catalog.versions().isEmpty()) return status + " · 可手填确切版本";
        return status + " · 上次确认 " + catalog.versions().getFirst() + "（"
                + TIME.format(catalog.checkedAt().atZone(ZoneId.systemDefault())) + "）";
    }

    @Override public void close() {
        closed = true;
        if (worker != null) worker.interrupt();
    }
}
