package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One attempt only. Codex 0.180.0 reports even failed page opens as completed UI items. */
final class CodexWebEvidence {
    private static final class Call {
        final long start;
        String page;
        String action;
        boolean raw;
        boolean completed;
        boolean invalid;
        long finish;
        Call(long start) { this.start = start; }
    }

    private final Map<String, Call> calls = new LinkedHashMap<>();

    void observe(JsonNode item, String method, long sequence) {
        String id = item.path("id").asText("");
        if (!item.path("id").isTextual() || id.isBlank() || id.length() > 256) return;
        if ("item/started".equals(method)) {
            if (calls.size() >= 512 && !calls.containsKey(id)) return;
            var previous = calls.putIfAbsent(id, new Call(sequence));
            if (previous != null) previous.invalid = true;
            return;
        }
        var call = calls.get(id);
        if (call == null || call.invalid) return;
        JsonNode action = item.path("action");
        String type = action.path("type").textValue();
        String page = action.path("url").textValue();
        if (item.hasNonNull("error") || item.hasNonNull("incomplete_details")
                || item.hasNonNull("status") && !"completed".equals(item.path("status").textValue())) {
            call.invalid = true;
        } else if ("rawResponseItem/completed".equals(method)) {
            if (call.raw || !"completed".equals(item.path("status").textValue())) {
                call.invalid = true;
                return;
            }
            call.raw = true;
            type = "open_page".equals(type) ? "openPage" : "find_in_page".equals(type) ? "findInPage" : null;
        } else if ("item/completed".equals(method)) {
            if (call.completed) call.invalid = true;
            call.completed = true;
        }
        // The native server can emit the UI completion before the raw status or vice versa.
        // A terminal snapshot can veto the pair, but cannot supply either missing event.
        String normalized = ResponsesClient.publicPage(page).orElse(null);
        if (normalized == null || !("openPage".equals(type) || "findInPage".equals(type))
                || call.action != null && (!call.action.equals(type) || !call.page.equals(normalized))) {
            call.invalid = true;
            return;
        }
        if (!"turn/completed".equals(method)) {
            call.action = type;
            call.page = normalized;
            call.finish = sequence;
        }
    }

    List<String> pages(long after, long answerStarted) {
        return calls.values().stream()
                .filter(c -> !c.invalid && c.raw && c.completed && c.start > after
                        && c.finish > c.start && c.finish < answerStarted)
                .map(c -> c.page).distinct().limit(128).toList();
    }
}
