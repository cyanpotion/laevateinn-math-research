package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.databind.JsonNode;

import java.net.URI;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;

/** Display-only progress from one draw stream. Never added to the answer, evidence or reconnect draft. */
final class ResponseDrawPreview {
    private final ResponseActivity listener;
    private final Set<String> closedIds = new HashSet<>();
    private final Set<Integer> closedIndices = new HashSet<>();

    ResponseDrawPreview(ResponseActivity listener) {
        this.listener = listener;
    }

    // Keep both identities for private items and for items already shown. The terminal
    // snapshot may omit an ID. Different items can legitimately repeat the same words.
    private void close(int index, String id) {
        if (id != null && !id.isBlank()) closedIds.add(id);
        if (index >= 0) closedIndices.add(index);
    }

    void item(int index, JsonNode item, boolean done) {
        String id = item.path("id").textValue();
        String type = item.path("type").textValue();
        boolean search = "web_search_call".equals(type);
        if (!search && !("message".equals(type) && "assistant".equals(item.path("role").textValue()))) {
            close(index, id);
            return;
        }
        if (!done || closedIds.contains(id) || closedIndices.contains(index)
                || !"completed".equals(item.path("status").textValue()) || ResponseTransport.invalidItem(item)) return;
        if (search) {
            if (action(item.path("action"))) close(index, id);
        } else if ("commentary".equals(item.path("phase").textValue()) && item.path("content").isArray()) {
            var text = new StringBuilder();
            for (var part : item.path("content")) {
                if (!"output_text".equals(part.path("type").textValue()) || ResponseTransport.invalidItem(part)
                        || !part.path("text").isTextual()) return;
                text.append(part.path("text").textValue());
            }
            ResponsesClient.publicProgress(text.toString()).ifPresent(comment -> {
                close(index, id);
                listener.drawCommentary(comment);
            });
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
