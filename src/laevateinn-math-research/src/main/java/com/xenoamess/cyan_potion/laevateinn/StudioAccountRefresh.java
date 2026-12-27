package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;

import java.io.IOException;
import java.time.Duration;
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

    String status(UUID id) {
        Check check = checks.get(id);
        return check == null ? "" : check.status;
    }

    boolean tick(ResearchSession room, long now) {
        if (closed) return false;
        Advisor advisor = room.advisor;
        var rows = advisor.profiles();
        boolean changed = rows != seen;
        if (changed) pending = true;
        boolean switched = false;
        if (pending && !room.researchInProgress()) {
            pending = false;
            switched = advisor.followPriority();
            if (switched) {
                room.reply = "";
                room.replyPage = room.replyPages = 0;
                room.chat.sync(room);
                rows = advisor.profiles();
                changed = true;
            }
        }
        if (!changed && results.isEmpty() && now - nextSweep < 0) return false;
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
            check.worker = null;
            check.next = now + PERIOD;
            check.status = result.models() == null ? "刷新失败，稍后重试" : "服务未返回用量";
            check.models = result.models() == null ? List.of() : result.models();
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
                check.status = "正在刷新用量…";
                check.worker = Thread.ofVirtual().name("Account catalog").start(() -> inspect(advisor, check));
                changed = true;
            }
        }
        return changed;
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
