package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;

import java.net.URI;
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
        boolean uncertainLink;
        long finish;
        Call(long start) { this.start = start; }
    }

    private final Map<String, Call> calls = new LinkedHashMap<>();

    void observe(JsonNode item, String method, long sequence) {
        String id = item.path("id").textValue();
        if (id == null || id.isBlank()) return;
        if ("item/started".equals(method)) {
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
            type = switch (type) {
                case "open_page" -> "openPage";
                case "find_in_page" -> "findInPage";
                case "search" -> "search";
                case null, default -> null;
            };
        } else if ("item/completed".equals(method)) {
            if (call.completed) call.invalid = true;
            call.completed = true;
        }
        // The native server can emit the UI completion before the raw status or vice versa.
        // A terminal snapshot can veto the pair, but cannot supply either missing event.
        // Queries can support a chat citation. They never prove a page was opened.
        boolean query = "search".equals(type);
        String normalized = query ? null : ResponsesClient.publicPage(page).orElse(null);
        if (!query && (normalized == null || !("openPage".equals(type) || "findInPage".equals(type)))
                || call.action != null && (!call.action.equals(type) || !java.util.Objects.equals(call.page, normalized))) {
            call.invalid = true;
            return;
        }
        // A sanitized link may omit a query that selected the opened document.
        if (normalized != null && (URI.create(page).getRawQuery() != null
                || action.hasNonNull("error") || action.hasNonNull("incomplete_details")
                || action.has("status") && !"completed".equals(action.path("status").textValue()))) {
            call.uncertainLink = true;
        }
        if (!"turn/completed".equals(method)) {
            call.action = type;
            call.page = normalized;
            call.finish = sequence;
        }
    }

    private java.util.stream.Stream<Call> successful(long after, long answerStarted) {
        return calls.values().stream().filter(c -> !c.invalid && c.raw && c.completed
                && c.start > after && c.finish > c.start && c.finish < answerStarted);
    }

    boolean searched(long after, long answerStarted) {
        return successful(after, answerStarted).findAny().isPresent();
    }

    List<String> pages(long after, long answerStarted) {
        return successful(after, answerStarted).filter(c -> c.page != null)
                .map(c -> c.page).distinct().toList();
    }

    List<String> chatOpenedPages(long after, long answerStarted) {
        return successful(after, answerStarted).filter(c -> c.page != null && !c.uncertainLink)
                .map(c -> c.page).distinct().toList();
    }
}
