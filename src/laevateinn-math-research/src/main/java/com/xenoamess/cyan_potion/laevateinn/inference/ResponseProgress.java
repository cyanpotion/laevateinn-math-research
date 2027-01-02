package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.databind.JsonNode;

import java.net.URI;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Display-only events from a single POST. Never used to assemble an answer, evidence or a reconnect draft. */
final class ResponseProgress {
    private final ResponseActivity listener;
    private final boolean draw;
    private final Set<String> closedIds = new HashSet<>();
    private final Set<Integer> closedIndices = new HashSet<>();
    private final Map<String, Integer> announced = new HashMap<>();
    private final Map<Integer, Summary> summaryByIndex = new HashMap<>();
    private final Map<String, Summary> summaryById = new HashMap<>();
    private final Summary withheld = new Summary();

    ResponseProgress(ResponseActivity listener, boolean draw) {
        this.listener = listener;
        this.draw = draw;
    }

    // Keep both identities for private items and for items already shown. The terminal
    // snapshot may omit an ID. Different items can legitimately repeat the same words.
    private void close(int index, String id) {
        if (id != null && !id.isBlank()) closedIds.add(id);
        if (index >= 0) closedIndices.add(index);
    }

    static boolean visible(JsonNode item) {
        if (!item.hasNonNull("moderation")) return true;
        var moderation = item.path("moderation");
        if (moderation.hasNonNull("display")) return "show".equals(moderation.at("/display/mode").textValue());
        return moderation.path("moderated").isBoolean() && !moderation.path("moderated").booleanValue();
    }

    void item(int index, JsonNode item, boolean done, boolean beforeTool) {
        String id = item.path("id").textValue();
        String type = item.path("type").textValue();
        if (!visible(item) || ResponseQuestions.outOfBand(item) || item.hasNonNull("error") || item.hasNonNull("incomplete_details")) {
            close(index, id);
            if (id != null) summaryById.put(id, withheld);
            if (index >= 0) summaryByIndex.put(index, withheld);
            return;
        }
        boolean reasoning = "reasoning".equals(type);
        if (reasoning && index >= 0 && id != null && !id.isBlank() && !item.hasNonNull("role")
                && (!item.has("status") || "completed".equals(item.path("status").textValue())
                || !done && "in_progress".equals(item.path("status").textValue()))) {
            close(index, id);
            var summary = summaryByIndex.get(index);
            if (summary == withheld || summary != summaryById.get(id)) return;
            if (summary == null) {
                summary = new Summary();
                summaryById.put(id, summary);
                summaryByIndex.put(index, summary);
            }
            if (done) summary.complete(item.path("summary"));
            return;
        }
        // An index or ID used by any other item cannot be relabelled as reasoning.
        if (id != null && !id.isBlank()) summaryById.put(id, withheld);
        if (index >= 0) summaryByIndex.put(index, withheld);
        boolean search = "web_search_call".equals(type);
        String phase = item.path("phase").textValue();
        boolean commentary = "commentary".equals(phase) || "partial_answer".equals(phase);
        if (!search && (!"message".equals(type) || !"assistant".equals(item.path("role").textValue())
                || item.hasNonNull("phase") && !commentary)) {
            close(index, id);
            return;
        }
        Integer start = announced.get(id);
        if (index < 0 && start != null) index = start;
        if (index < 0 && (id == null || id.isBlank()) || closedIds.contains(id) || closedIndices.contains(index)) return;
        if (!done) {
            if (commentary && index >= 0 && id != null && !id.isBlank()) announced.putIfAbsent(id, index);
            return;
        }
        if (!"completed".equals(item.path("status").textValue()) || ResponseTransport.invalidItem(item)) return;
        if (start != null && start != index) return;
        if (search) {
            if (draw && action(item.path("action"))) close(index, id);
        } else if ((commentary || start != null || beforeTool) && item.path("content").isArray()) {
            // Never infer a message phase from a text delta. The completed item supplies the full text.
            var text = new StringBuilder();
            for (var part : item.path("content")) {
                if (!"output_text".equals(part.path("type").textValue()) || ResponseTransport.invalidItem(part)
                        || !visible(part) || !part.path("text").isTextual()) return;
                text.append(part.path("text").textValue());
            }
            close(index, id);
            publish(text.toString(), false);
        }
    }

    private void publish(String text, boolean summary) {
        ResponsesClient.publicProgress(text).ifPresent(visible -> {
            if (ResponsesClient.structuredProgress(visible)) return;
            if (!draw) listener.chatActivity(summary ? "公开摘要" : "进度说明", visible);
            else if (summary) listener.drawSummary(visible);
            else listener.drawCommentary(visible);
        });
    }

    void summary(String type, int index, JsonNode event) {
        var summary = summaryByIndex.get(index);
        int part = ResponseTransport.nonnegativeIndex(event.path("summary_index"));
        if (summary == null || summary == withheld || summary.finished || part < 0 || !visible(event)
                || summary != summaryById.get(event.path("item_id").textValue()) || ResponseTransport.invalidItem(event)
                || summary.shown.contains(part)) return;
        switch (type) {
            case "response.reasoning_summary_text.delta" -> {
                String delta = event.path("delta").textValue();
                if (delta != null) summary.drafts.computeIfAbsent(part, ignored -> new StringBuilder()).append(delta);
            }
            case "response.reasoning_summary_text.done" -> summary.show(part, event.path("text").textValue());
            case "response.reasoning_summary_part.added" -> {
                String text = summaryText(event.path("part"));
                if (text != null) summary.drafts.putIfAbsent(part, new StringBuilder(text));
                else summary.shown.add(part);
            }
            case "response.reasoning_summary_part.done" -> summary.show(part, summaryText(event.path("part")));
        }
    }

    private static String summaryText(JsonNode part) {
        return "summary_text".equals(part.path("type").textValue()) && visible(part) && !ResponseTransport.invalidItem(part)
                ? part.path("text").textValue() : null;
    }

    // Each public summary part can appear as deltas, text.done, part.done, item.done and
    // a terminal snapshot. Sanitize the whole part so split sensitive values stay hidden.
    private final class Summary {
        final Map<Integer, StringBuilder> drafts = new LinkedHashMap<>();
        final Set<Integer> shown = new HashSet<>();
        boolean finished;

        void show(int part, String text) {
            drafts.remove(part);
            if (text != null && !text.isBlank() && shown.add(part)) {
                publish(text, true);
            }
        }

        void complete(JsonNode parts) {
            finished = true;
            if (parts.isArray()) {
                int index = 0;
                for (var part : parts) show(index++, summaryText(part));
            }
            if (parts.isArray() || parts.isMissingNode()) {
                for (int part : List.copyOf(drafts.keySet())) show(part, drafts.get(part).toString());
            }
            drafts.clear();
        }
    }

    private boolean action(JsonNode action) {
        if (ResponseTransport.invalidItem(action)) return false;
        return switch (action.path("type").asText("")) {
            case "search" -> {
                var queries = new LinkedHashSet<String>();
                ResponsesClient.publicProgress(action.path("query").textValue()).ifPresent(queries::add);
                if (action.path("queries").isArray()) {
                    for (var term : action.path("queries")) {
                        ResponsesClient.publicProgress(term.textValue()).ifPresent(queries::add);
                    }
                }
                queries.forEach(listener::searchQuery);
                yield !queries.isEmpty();
            }
            case "open_page" -> {
                // Removing a query could name a different document. Do not present that as an opened page.
                String url = action.path("url").textValue();
                var page = ResponsesClient.publicPage(url).filter(value -> URI.create(url).getRawQuery() == null);
                page.ifPresent(listener::openedPage);
                yield page.isPresent();
            }
            default -> false;
        };
    }
}
