package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.DrawUsage;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntFunction;

/** One initial search and isolated, separately metered checks of failed candidates. */
final class StudioDrawSearch implements TopicDraw.PinnedSearch {
    @FunctionalInterface
    interface Sender {
        String send(StudioDrawRequest trace, String request, String digest) throws IOException, InterruptedException;
    }

    private final IntFunction<StudioDrawRequest> traces;
    private final Consumer<DrawUsage> meter;
    private final Sender sender;
    private final BooleanSupplier canSend, keepReviewed;
    private final int limit;
    private final Set<UUID> sent = new HashSet<>();
    private String initialDigest;
    private StudioDrawRequest latest;
    private boolean saveFailed;
    final StudioDrawRequest initial;

    StudioDrawSearch(int count, int limit, BooleanSupplier canSend, BooleanSupplier keepReviewed,
                     IntFunction<StudioDrawRequest> traces, Consumer<DrawUsage> meter, Sender sender) {
        this.traces = traces;
        this.meter = meter;
        this.sender = sender;
        this.canSend = canSend;
        this.keepReviewed = keepReviewed;
        this.limit = limit;
        initial = traces.apply(count);
    }

    void bind(UUID id) { initial.bind(id, meter); }

    // A usage stop can retire the login's dispatch grant while the initial result is being reviewed.
    // Retention never permits a new request, a reconnect, or sending on another account.
    boolean authorized() {
        return canSend.getAsBoolean() || initialDigest != null && keepReviewed.getAsBoolean();
    }

    @Override public String draw(String request, String digest) throws IOException, InterruptedException {
        if (initial.clientRequestId() == null || !sent.add(initial.clientRequestId()))
            throw new IOException("本批已发起检索。");
        String answer = send(initial, request, digest);
        initialDigest = digest;
        return answer;
    }

    @Override public boolean canSupplement() { return true; }

    @Override public String supplement(UUID id, String request, String digest) throws IOException, InterruptedException {
        latest = null;
        if (initialDigest == null || !initialDigest.equals(digest) || id == null
                || limit > 0 && sent.size() >= limit || !sent.add(id)) throw new IOException("不能重复或超额补查。");
        var trace = traces.apply(1);
        trace.bind(id, meter);
        TopicDraw.Stop stop = null;
        try {
            return send(trace, request, digest);
        } catch (IOException | InterruptedException failed) {
            var problem = failed instanceof TopicDraw.SearchNotice notice ? notice.drawProblem()
                    : failed instanceof InterruptedException ? TopicDraw.DrawProblem.CANCELLED : TopicDraw.DrawProblem.UNKNOWN;
            stop = new TopicDraw.Stop(TopicDraw.Stage.SEARCH, problem);
            throw failed;
        } finally {
            trace.finish(stop);
            saveFailed |= trace.saveFailed();
        }
    }

    private String send(StudioDrawRequest trace, String request, String digest) throws IOException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (!canSend.getAsBoolean()) throw new IOException("本次抽卡的授权或用量已变化。");
        String answer = sender.send(trace, request, digest);
        latest = trace;
        return answer;
    }

    TopicDraw.Sources sources() {
        return latest == null ? new TopicDraw.Sources(List.of(), List.of())
                : new TopicDraw.Sources(latest.searchSources(), latest.searchReferences());
    }

    boolean saveFailed() { return saveFailed || initial.saveFailed(); }
}
