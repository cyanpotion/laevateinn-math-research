package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;

/** Only app-server's public summary sections. Never consume reasoning content or raw model frames. */
final class CodexDrawSummaries {
    static final String PART = "item/reasoning/summaryPartAdded";
    static final String DELTA = "item/reasoning/summaryTextDelta";

    private final Consumer<String> display;
    private final Map<String, Section> open = new HashMap<>();
    private final Set<String> closed = new HashSet<>();
    private final Set<String> interrupted = new HashSet<>();

    private static final class Section {
        final TreeMap<Integer, StringBuilder> parts = new TreeMap<>();
        int shown = -1;
    }

    CodexDrawSummaries(Consumer<String> display) { this.display = display; }

    void retry() {
        interrupted.addAll(open.keySet());
        interrupted.addAll(closed);
        open.clear();
        closed.clear();
    }

    void start(JsonNode item) {
        String id = item.path("id").textValue();
        if (id == null || id.isBlank() || closed.contains(id)) return;
        interrupted.remove(id);
        if (!CodexAppServer.visibleProgress(item)) {
            open.remove(id);
            closed.add(id);
            return;
        }
        open.computeIfAbsent(id, ignored -> new Section());
    }

    void part(String method, JsonNode params, boolean allowMissingStart) {
        String id = params.path("itemId").textValue();
        if (id == null || id.isBlank() || interrupted.contains(id) || closed.contains(id)) return;
        var index = params.path("summaryIndex");
        if (!index.isIntegralNumber() || !index.canConvertToInt() || index.intValue() < 0) return;
        var section = allowMissingStart ? open.computeIfAbsent(id, ignored -> new Section()) : open.get(id);
        if (section == null || index.intValue() <= section.shown) return;
        int n = index.intValue();
        if (PART.equals(method)) {
            // The next section closes the previous one, even before the item completes.
            var earlier = section.parts.headMap(n, false);
            earlier.forEach((number, text) -> {
                emit(text.toString());
                section.shown = number;
            });
            earlier.clear();
        } else if (DELTA.equals(method) && params.path("delta").isTextual()) {
            section.parts.computeIfAbsent(n, ignored -> new StringBuilder()).append(params.path("delta").textValue());
        }
    }

    void complete(JsonNode item) {
        String id = item.path("id").textValue();
        if (id == null || id.isBlank() || interrupted.contains(id) || !closed.add(id)) return;
        Section section = open.remove(id);
        if (!CodexAppServer.visibleProgress(item)
                || item.hasNonNull("status") && !"completed".equals(item.path("status").textValue())) return;
        JsonNode summaries = item.path("summary");
        if (summaries.isArray() && !summaries.isEmpty()) {
            if (!summaries.valueStream().allMatch(JsonNode::isTextual)) return;
            for (int i = section == null ? 0 : section.shown + 1; i < summaries.size(); i++) {
                emit(summaries.get(i).textValue());
            }
        } else if (section != null && (summaries.isArray() || summaries.isMissingNode())) {
            section.parts.values().forEach(text -> emit(text.toString()));
        }
    }

    private void emit(String text) {
        // The public summary field can itself quote a diagnostic envelope or signed manuscript metadata.
        if (ResponsesClient.structuredProgress(text)) return;
        String visible = ResponsesClient.publicProgress(text).orElse(null);
        if (visible == null) return;
        try {
            OutboundMaterial.check(visible, true);
            display.accept(visible);
        } catch (IOException hidden) {
            // Never forward the original summary or the check's diagnostic.
        }
    }
}
