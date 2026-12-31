package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/** Public narration of one writer turn. Never use a preview to assemble the stage reply. */
final class CodexResearchProgress {
    private final BiConsumer<String, String> display;
    private final Map<String, Draft> open = new HashMap<>();
    private final Set<String> closed = new HashSet<>();
    private final Set<String> interrupted = new HashSet<>();
    private final Set<String> anonymous = new HashSet<>();
    private String pending;

    private record Draft(String phase, StringBuilder text) { }

    CodexResearchProgress(BiConsumer<String, String> display) {
        this.display = display;
    }

    void reset() {
        interrupted.addAll(open.keySet());
        interrupted.addAll(closed);
        open.clear();
        closed.clear();
        pending = null;
    }

    private static boolean visible(JsonNode item) {
        return CodexAppServer.visibleProgress(item) && (!item.hasNonNull("phase") || item.path("phase").isTextual());
    }

    void start(JsonNode item) {
        String id = item.path("id").textValue();
        if (id == null || id.isBlank() || closed.contains(id)) return;
        interrupted.remove(id);
        if (!visible(item)) {
            closed.add(id);
            open.remove(id);
            return;
        }
        String phase = item.path("phase").textValue();
        open.putIfAbsent(id, new Draft(phase, new StringBuilder()));
    }

    void delta(String id, String text) {
        if (id == null || id.isBlank() || closed.contains(id) || interrupted.contains(id)) return;
        var draft = open.computeIfAbsent(id, ignored -> new Draft(null, new StringBuilder()));
        // A message first labelled on completion must supply its complete, public text there.
        if (publicPhase(draft.phase())) draft.text().append(text);
    }

    private static boolean publicPhase(String phase) {
        return "commentary".equals(phase) || "partial_answer".equals(phase);
    }

    void complete(JsonNode item) {
        String id = item.path("id").textValue();
        if (id != null && (id.isBlank() || interrupted.contains(id) || !closed.add(id))) return;
        var draft = open.remove(id);
        if (!visible(item) || item.hasNonNull("status") && !"completed".equals(item.path("status").textValue())) return;

        String phase = item.path("phase").textValue();
        if (draft != null && draft.phase() != null) {
            if (phase != null && !phase.equals(draft.phase())) return;
            phase = draft.phase();
        }
        if ("final_answer".equals(phase)) {
            continued();
            return;
        }
        String text = item.path("text").textValue();
        if (id == null && (text == null || !anonymous.add(text))) return;
        if (publicPhase(phase)) {
            // Complete text supersedes deltas. Only an explicit public start permits a stream fallback.
            if (!item.has("text") && draft != null && publicPhase(draft.phase())) text = draft.text().toString();
            show(text);
        } else if (phase == null && text != null && !text.isBlank()) {
            // A legacy message may itself be the private proposal, even if it is plain prose.
            continued();
            pending = text;
        }
    }

    /** Another answer or a tool proves that the previous unphased message was intermediate. */
    void continued() {
        if (pending == null) return;
        show(pending);
        pending = null;
    }

    private void show(String text) {
        if (text == null || text.isBlank()) return;
        display.accept("进度说明", ResponsesClient.publicProgress(text).orElse("已隐藏可能含有私人信息的内容。"));
    }
}
