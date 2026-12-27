package com.xenoamess.cyan_potion.laevateinn.tracking;

import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Finding;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Last attempt, independent successful cursor and undelivered changes for one authorised source. */
public record WatchStatus(WatchTarget target, String source, long lastAttempt, long lastSuccess, String gap,
                          List<Finding> history, List<Finding> pending) {
    static final String PENDING = "上轮检查尚未确认结果。";
    static final String FAILED = "本轮未能完成，已保留上次成功记录。";

    public WatchStatus {
        history = List.copyOf(history);
        pending = List.copyOf(pending);
        if (target == null || !Set.of("crossref", "opencitations").contains(source)
                || target.kind() == LiteratureWatch.Kind.ACTIVE && !source.equals("crossref")
                || lastAttempt < 0 || lastSuccess < 0 || !Set.of("", PENDING, FAILED).contains(gap)
                || lastSuccess == 0 && !history.isEmpty()
                || !new HashSet<>(history).containsAll(pending)
                || new HashSet<>(pending).size() != pending.size()
                || history.stream().map(Finding::identity).distinct().count() != history.size()) {
            throw new IllegalArgumentException("追踪状态不完整。");
        }
    }

    WatchStatus withoutPending() {
        return pending.isEmpty() ? this : new WatchStatus(target, source, lastAttempt, lastSuccess, gap, history, List.of());
    }

    @Override public String toString() { return "WatchStatus[" + source + "]"; }
}
