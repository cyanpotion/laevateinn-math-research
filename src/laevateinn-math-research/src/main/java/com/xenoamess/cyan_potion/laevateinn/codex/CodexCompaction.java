package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.HashSet;
import java.util.Set;
import java.util.function.BiConsumer;

/** Turn-local receipts. An estimate during compaction cannot account for an answer. */
final class CodexCompaction {
    private final BiConsumer<String, String> display;
    private final Set<String> pending = new HashSet<>(), completed = new HashSet<>();
    private boolean uncertain, legacy;
    private long last;

    CodexCompaction(BiConsumer<String, String> display) {
        this.display = display;
    }

    long last() { return last; }
    boolean pending() { return uncertain || !pending.isEmpty(); }

    void item(JsonNode item, boolean start, long sequence, boolean visible) {
        var id = item.path("id").textValue();
        if (id == null || id.isBlank()) {
            uncertain = true;
            return;
        }
        if (completed.contains(id)) return;
        if (start) {
            if (pending.add(id) && visible && display != null) display.accept("压缩上下文", "开始");
        } else {
            pending.remove(id);
            completed.add(id);
            last = sequence;
            if (!legacy && visible && display != null) display.accept("压缩上下文", "结束");
            legacy = false;
        }
    }

    void legacy(long sequence) {
        // Deprecated thread/compacted has no item ID. Paired notifications
        // cannot advance the boundary twice or identify an unrelated item.
        if (legacy || pending.isEmpty() && !completed.isEmpty()) return;
        legacy = true;
        last = sequence;
        if (display != null) display.accept("压缩上下文", "结束");
    }

    void snapshot(JsonNode item, long sequence) {
        if (!"contextCompaction".equals(item.path("type").textValue())) return;
        if (completed.contains(item.path("id").textValue())) return;
        // The terminal snapshot proves that compaction took place, but not
        // where its estimate ended relative to the latest token receipt.
        uncertain = true;
        item(item, false, sequence, true);
    }
}
