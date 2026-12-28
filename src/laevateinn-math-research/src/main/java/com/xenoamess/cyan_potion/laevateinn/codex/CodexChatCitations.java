package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Raw citations for one chat attempt. Only the matching visible answer can claim them. */
final class CodexChatCitations {
    private record Message(long sequence, String text, List<String> pages) {
        @Override public String toString() { return "Message[redacted]"; }
    }

    private final Map<String, Message> messages = new HashMap<>();
    // Bound the combined text and sanitized URLs across all candidates in this attempt.
    private int remainingChars = 4 << 20;

    void observe(JsonNode item, long sequence) {
        String id = item.path("id").textValue();
        if (id == null || id.length() > 256 || id.isBlank()) return;
        // Reserve even rejected IDs. A repeated completion cannot replace or revive one.
        if (messages.containsKey(id)) {
            messages.put(id, null);
            return;
        }
        if (messages.size() >= 512) return;
        messages.put(id, null);
        JsonNode content = item.path("content");
        if (!"message".equals(item.path("type").textValue())
                || !"assistant".equals(item.path("role").textValue())
                || !item.has("status") || invalid(item)
                || item.hasNonNull("phase") && !"final_answer".equals(item.path("phase").textValue())
                || !content.isArray() || content.isEmpty()) return;

        var text = new StringBuilder();
        var pages = new LinkedHashSet<String>();
        for (JsonNode part : content) {
            String value = part.path("text").textValue();
            if (!"output_text".equals(part.path("type").textValue()) || invalid(part)
                    || value == null || value.length() > remainingChars - text.length()) return;
            text.append(value);
            JsonNode annotations = part.path("annotations");
            if (!annotations.isArray()) continue;
            for (JsonNode entry : annotations) {
                if (pages.size() == 128) break;
                if ("url_citation".equals(entry.path("type").textValue()) && !invalid(entry)) {
                    ResponsesClient.publicPage(entry.path("url").textValue()).ifPresent(pages::add);
                }
            }
        }
        if (pages.isEmpty()) return;
        int chars = text.length() + pages.stream().mapToInt(String::length).sum();
        if (chars > remainingChars) return;
        remainingChars -= chars;
        messages.put(id, new Message(sequence, text.toString(), List.copyOf(pages)));
    }

    private static boolean invalid(JsonNode node) {
        return node.hasNonNull("error") || node.hasNonNull("incomplete_details")
                || node.has("status") && !"completed".equals(node.path("status").textValue());
    }

    List<String> pages(String answerId, String answer, long answerStarted) {
        Message message = messages.get(answerId);
        if (message == null || message.sequence() <= answerStarted
                || !message.text().equals(answer) || answer.isBlank()) return List.of();
        return message.pages();
    }
}
