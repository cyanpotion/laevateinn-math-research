package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.databind.JsonNode;

import java.net.URI;
import java.util.HashSet;
import java.util.Set;

/** Display-only progress from one draw stream. Never added to the answer, evidence or reconnect draft. */
final class ResponseDrawPreview {
    private final ResponseActivity listener;
    private final Set<String> queries = new HashSet<>(), pages = new HashSet<>(), comments = new HashSet<>();
    private final Set<String> privateIds = new HashSet<>();
    private final Set<Integer> privateIndices = new HashSet<>();

    ResponseDrawPreview(ResponseActivity listener) {
        this.listener = listener;
    }

    // The terminal output may repeat a done item with or without an ID. Deduplicate the
    // public values, including query/queries overlap, without keeping the raw payloads.
    void item(int index, JsonNode item, boolean done) {
        String id = item.path("id").textValue();
        String type = item.path("type").textValue();
        boolean search = "web_search_call".equals(type);
        if (!search && !("message".equals(type) && "assistant".equals(item.path("role").textValue()))) {
            if (id != null && !id.isBlank()) privateIds.add(id);
            if (index >= 0) privateIndices.add(index);
            return;
        }
        if (!done || privateIds.contains(id) || privateIndices.contains(index)
                || !"completed".equals(item.path("status").textValue()) || ResponseTransport.invalidItem(item)) return;
        if (search) {
            action(item.path("action"));
        } else if ("commentary".equals(item.path("phase").textValue()) && item.path("content").isArray()) {
            var text = new StringBuilder();
            for (var part : item.path("content")) {
                if (!"output_text".equals(part.path("type").textValue()) || ResponseTransport.invalidItem(part)
                        || !part.path("text").isTextual()) return;
                text.append(part.path("text").textValue());
            }
            ResponsesClient.publicProgress(text.toString()).filter(comments::add).ifPresent(listener::drawCommentary);
        }
    }

    private void action(JsonNode action) {
        if (ResponseTransport.invalidItem(action)) return;
        switch (action.path("type").asText("")) {
            case "search" -> {
                query(action.path("query"));
                if (action.path("queries").isArray()) {
                    for (var term : action.path("queries")) query(term);
                }
            }
            case "open_page" -> {
                // Removing a query could name a different document. Do not present that as an opened page.
                String url = action.path("url").textValue();
                ResponsesClient.publicPage(url).filter(page -> URI.create(url).getRawQuery() == null)
                        .filter(pages::add).ifPresent(listener::openedPage);
            }
            default -> { }
        }
    }

    private void query(JsonNode term) {
        ResponsesClient.publicProgress(term.textValue()).filter(queries::add).ifPresent(listener::searchQuery);
    }
}
