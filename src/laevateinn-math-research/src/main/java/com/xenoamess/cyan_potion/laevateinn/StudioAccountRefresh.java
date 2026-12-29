package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Game-thread scheduler for per-login model catalogs and optional response meters. */
final class StudioAccountRefresh implements AutoCloseable {
    static final long PERIOD = Duration.ofMinutes(4).toNanos();
    private static final int PARALLEL = 2;

    private static final class Check {
        final Profile owner;
        Thread worker;
        List<Model> models = List.of();
        long next;
        String status = "等待刷新";

        Check(Profile owner, long now) {
            this.owner = owner;
            next = now;
        }

        void complete(List<Model> fresh, long now) {
            worker = null;
            next = now + PERIOD;
            status = fresh == null ? "刷新失败，稍后重试" : "模型已更新 · 无用量数据";
            models = fresh == null ? List.of() : List.copyOf(fresh);
        }

        boolean matches(Profile row) {
            return row.id().equals(owner.id()) && row.availableForNewTask()
                    && row.identity().orElse(null) == owner.identity().orElse(null);
        }
    }

    private record Result(Check check, List<Model> models) { }
    private final Map<UUID, Check> checks = new HashMap<>();
    private final ConcurrentLinkedQueue<Result> results = new ConcurrentLinkedQueue<>();
    private List<Profile> seen = List.of();
    private boolean pending, closed;
    private long nextSweep;
    private Instant lastDisplayTime, nextDisplayChange;

    String status(UUID id) {
        Check check = checks.get(id);
        return check == null ? "" : check.status;
    }

    // A completed manual lookup supersedes the older poll for this login only.
    void manualFinished(Profile owner, List<Model> models) {
        if (closed || owner == null || !owner.availableForNewTask()) return;
        Check old = checks.get(owner.id());
        if (old != null && !old.matches(owner)) return;
        if (old != null && old.worker != null) old.worker.interrupt();
        long now = System.nanoTime();
        var next = new Check(owner, now);
        next.complete(models, now);
        checks.put(owner.id(), next);
    }

    boolean tick(ResearchSession room, long now) {
        return tick(room, now, InstantSource.system());
    }

    boolean tick(ResearchSession room, long now, InstantSource clock) {
        if (closed) return false;
        Advisor advisor = room.advisor;
        var rows = advisor.profiles();
        boolean changed = rows != seen;
        if (changed) pending = true;
        boolean switched = false;
        if (pending && !room.researchInProgress()) {
            switched = advisor.followPriority();
            if (switched) {
                room.reply = "";
                room.replyPage = room.replyPages = 0;
                room.chat.sync(room);
                rows = advisor.profiles();
                changed = true;
            }
            // A request or Codex handle can outlive the room's last task. Its release won't change the roster.
            int preferred = StudioAccounts.chatPosition(rows);
            // Keep an enabled, paused login selected for recovery, but retry clearing a disabled one.
            pending = preferred > 0 ? !rows.get(preferred - 1).selected()
                    : rows.stream().anyMatch(row -> row.selected() && !row.enabled());
        }
        boolean redraw = metersChanged(room.screen, rows, clock);
        if (!changed && results.isEmpty() && now - nextSweep < 0) return redraw;
        seen = rows;
        nextSweep = now + PERIOD;
        if (changed) {
            checks.values().removeIf(check -> {
                if (seen.stream().anyMatch(check::matches)) return false;
                if (check.worker != null) check.worker.interrupt();
                return true;
            });
        }
        Result result;
        while ((result = results.poll()) != null) {
            Check check = result.check();
            if (checks.get(check.owner.id()) != check) continue;
            check.complete(result.models(), now);
            advisor.seedModels(check.owner, check.models);
            changed = true;
        }
        int active = 0;
        for (Check check : checks.values()) if (check.worker != null) active++;
        for (Profile row : rows) {
            if (!row.availableForNewTask()) continue;
            Check check = checks.computeIfAbsent(row.id(), ignored -> new Check(row, now));
            if (switched && row.selected()) advisor.seedModels(row, check.models);
            if (check.worker != null) continue;
            if (now - check.next < 0) {
                if (check.next - nextSweep < 0) nextSweep = check.next;
            } else if (active < PARALLEL) {
                active++;
                check.status = "正在刷新模型…";
                check.worker = Thread.ofVirtual().name("Account catalog").start(() -> inspect(advisor, check));
                changed = true;
            }
        }
        return changed || redraw;
    }

    // Reset times use wall time. Expiring a reading must never move the monotonic catalog deadline.
    private boolean metersChanged(ResearchSession.Screen screen, List<Profile> rows, InstantSource clock) {
        if (screen != ResearchSession.Screen.ACCOUNTS && screen != ResearchSession.Screen.RESOURCES
                && screen != ResearchSession.Screen.SETTINGS) {
            lastDisplayTime = null;
            return false;
        }
        Instant time = clock.instant();
        boolean redraw = lastDisplayTime != null
                && (time.isBefore(lastDisplayTime) || !time.isBefore(nextDisplayChange));
        if (lastDisplayTime == null || rows != seen || redraw) {
            nextDisplayChange = rows.stream().flatMap(row -> row.windows().stream())
                    .flatMap(meter -> meter.nextChangeAfter(time).stream())
                    .min(Instant::compareTo).orElse(Instant.MAX);
        }
        lastDisplayTime = time;
        return redraw;
    }

    private void inspect(Advisor advisor, Check check) {
        List<Model> models = null;
        try {
            models = advisor.inspectModels(check.owner);
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException ignored) {
            // A failed check is not evidence of a zero balance. Keep the last verified sample until expiry.
        } finally {
            results.add(new Result(check, models));
        }
    }

    @Override public void close() {
        closed = true;
        for (Check check : checks.values()) if (check.worker != null) check.worker.interrupt();
        checks.clear();
        seen = List.of();
    }
}
