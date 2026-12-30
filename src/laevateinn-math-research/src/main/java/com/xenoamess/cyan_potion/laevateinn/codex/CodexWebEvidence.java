package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;

import java.net.URI;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Web items in a native turn. Codex 0.180.0 reports even failed page opens as completed UI items. */
final class CodexWebEvidence {
    private enum Fault { NO_URL, FILTERED, BAD_STATUS, CONFLICT }

    private static final class Call {
        final long start;
        String page;
        String action;
        boolean raw;
        boolean completed;
        Fault fault;
        boolean pageAction;
        boolean uncertainLink;
        Set<String> shownQueries;
        String findPattern;
        long finish;
        Call(long start) { this.start = start; }
    }

    private final Map<String, Call> calls = new LinkedHashMap<>();
    private final Map<String, Call> settled = new LinkedHashMap<>();

    // An interrupted POST can report both web completions before failing. Only an earlier
    // tool round with its own usage increment is eligible. Do not retain queries or previews.
    CodexWebEvidence retry(long before) {
        var next = new CodexWebEvidence();
        next.settled.putAll(settled);
        if (before > 0) {
            calls.forEach((id, call) -> {
                if (call.fault == null && call.raw && call.completed && call.page != null
                        && call.start < call.finish && call.finish < before) {
                    next.settled.put(id, call);
                }
            });
        }
        return next;
    }

    List<String> withSettledPages(List<String> pages) {
        if (settled.isEmpty()) return pages;
        var prior = settled.values().stream().filter(c -> c.fault == null).map(c -> c.page);
        return java.util.stream.Stream.concat(prior, pages.stream()).distinct().toList();
    }

    void observe(JsonNode item, String method, long sequence) {
        String id = item.path("id").textValue();
        if (id == null || id.isBlank()) return;
        if ("item/started".equals(method)) {
            settled.remove(id); // Reused IDs must qualify afresh.
            var previous = calls.putIfAbsent(id, new Call(sequence));
            if (previous != null && previous.fault == null) previous.fault = Fault.CONFLICT;
            return;
        }
        var call = calls.get(id);
        if (call == null) call = settled.get(id); // A contrary terminal snapshot can still veto a page.
        if (call == null || call.fault != null) return;
        JsonNode action = item.path("action");
        String type = action.path("type").textValue();
        String page = action.path("url").textValue();
        if (type != null && switch (type) {
            case "open_page", "openPage", "find_in_page", "findInPage" -> true;
            default -> false;
        }) call.pageAction = true;
        // A completed envelope can contain a failed search or page action. Reject the
        // call itself so neither research nor a later retry can use it as evidence.
        if (unsuccessful(item) || unsuccessful(action)) {
            call.fault = Fault.BAD_STATUS;
            return;
        } else if ("rawResponseItem/completed".equals(method)) {
            if (call.raw || !"completed".equals(item.path("status").textValue())) {
                call.fault = call.raw ? Fault.CONFLICT : Fault.BAD_STATUS;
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
            if (call.completed) {
                call.fault = Fault.CONFLICT;
                return;
            }
            call.completed = true;
        }
        // The native server can emit the UI completion before the raw status or vice versa.
        // A terminal snapshot can veto the pair, but cannot supply either missing event.
        // Queries can support a chat citation. They never prove a page was opened.
        boolean query = "search".equals(type);
        String normalized = query ? null : ResponsesClient.publicPage(page).orElse(null);
        if (!query && normalized == null) {
            call.fault = page == null || !page.contains("://") ? Fault.NO_URL : Fault.FILTERED;
            return;
        }
        if (!query && !("openPage".equals(type) || "findInPage".equals(type))
                || call.action != null && (!call.action.equals(type) || !java.util.Objects.equals(call.page, normalized))) {
            call.fault = Fault.CONFLICT;
            return;
        }
        // A sanitized link may omit a query that selected the opened document.
        if (normalized != null && (URI.create(page).getRawQuery() != null || action.path("status").isNull())) {
            call.uncertainLink = true;
        }
        if (!"turn/completed".equals(method)) {
            call.action = type;
            call.page = normalized;
            call.finish = sequence;
        }
    }

    // Report completion only when this frame finishes the same successful pair used for
    // evidence. The UI completion alone can describe a failure, and either frame may arrive first.
    Phase progress(JsonNode item, long sequence, long after) {
        var call = calls.get(item.path("id").textValue());
        if (call == null || call.fault != null || call.start <= after) return null;
        if (call.start == sequence) return Phase.SEARCHING;
        return call.raw && call.completed && call.finish == sequence ? Phase.SEARCHED : null;
    }

    private static boolean unsuccessful(JsonNode event) {
        return event.hasNonNull("error") || event.hasNonNull("incomplete_details")
                || event.hasNonNull("status") && !"completed".equals(event.path("status").textValue());
    }

    // Display only the UI's public search terms and paired page actions. Raw source lists, tool
    // results and arguments never become transcript text. This does not certify a final citation.
    void preview(JsonNode item, long after, CodexAppServer.DrawPreview draw, BiConsumer<String, String> chat) {
        var call = calls.get(item.path("id").textValue());
        if (call == null || call.fault != null || call.start <= after) return;
        var action = item.path("action");
        boolean ui = "webSearch".equals(item.path("type").textValue());
        // Either completion can arrive last. Only the public UI action may supply the pattern.
        if (chat != null && ui && call.completed && "findInPage".equals(call.action)) {
            call.findPattern = ResponsesClient.publicProgress(action.path("pattern").textValue()).orElse(null);
        }
        if (call.raw && call.completed && call.page != null && !call.uncertainLink) {
            if (draw != null) draw.openedPage(call.page);
            else if ("findInPage".equals(call.action)) {
                chat.accept("页内查找", call.findPattern == null ? call.page : call.findPattern + " · " + call.page);
            } else chat.accept("打开网页", call.page);
            return;
        }
        if (!ui
                || item.hasNonNull("action") && !"search".equals(action.path("type").textValue())
                || item.hasNonNull("error") || item.hasNonNull("incomplete_details")
                || action.hasNonNull("error") || action.hasNonNull("incomplete_details"))
            return;
        if (call.shownQueries == null) call.shownQueries = new HashSet<>();
        Consumer<String> display = draw != null ? draw::searchQuery : text -> chat.accept("检索", text);
        var queries = action.path("queries");
        if (queries.isArray() && !queries.isEmpty()) {
            for (var query : queries) showQuery(call, query, display);
        } else {
            showQuery(call, action.hasNonNull("query") ? action.get("query") : item.path("query"), display);
        }
    }

    private static void showQuery(Call call, JsonNode query, Consumer<String> display) {
        ResponsesClient.publicProgress(query.textValue()).filter(call.shownQueries::add).ifPresent(display);
    }

    private java.util.stream.Stream<Call> successful(long after, long answerStarted) {
        return calls.values().stream().filter(c -> c.fault == null && c.raw && c.completed
                && c.start > after && c.finish > c.start && c.finish < answerStarted);
    }

    // An opt-in local diagnostic. Never log a payload, address, query, identifier or model text.
    String counts(boolean retry, long after, long answerStarted) {
        int queries = 0, actions = 0, missing = 0, filtered = 0, status = 0, conflict = 0;
        int unpaired = 0, outside = 0, verified = 0;
        for (var call : calls.values()) {
            if (call.pageAction) actions++;
            if (call.fault != null) {
                switch (call.fault) {
                    case NO_URL -> missing++;
                    case FILTERED -> filtered++;
                    case BAD_STATUS -> status++;
                    case CONFLICT -> conflict++;
                }
            } else if (!call.raw || !call.completed) unpaired++;
            else if (call.start <= after || call.finish <= call.start || call.finish >= answerStarted) outside++;
            else if (call.page == null) queries++;
            else verified++;
        }
        return "searchEvidence attempt=" + (retry ? "retry" : "finished") + " started=" + calls.size()
                + " queries=" + queries + " pageActions=" + actions + " noUrl=" + missing + " filtered=" + filtered
                + " badStatus=" + status + " conflict=" + conflict + " unpaired=" + unpaired
                + " outside=" + outside + " verified=" + verified;
    }

    void diagnose(boolean retry, long after, long answerStarted) {
        if (Boolean.getBoolean("laevateinn.codex.searchDiagnostics")) {
            System.getLogger(CodexWebEvidence.class.getName()).log(System.Logger.Level.INFO,
                    counts(retry, after, answerStarted));
        }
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
