package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class CodexWebEvidenceTest {
    private static final String FIRST = "https://papers.example.test/first";
    private static final String SECOND = "https://papers.example.test/second";
    private static final String START = "item/started";
    private static final String UI = "item/completed";
    private static final String RAW = "rawResponseItem/completed";
    private static final String SNAPSHOT = "turn/completed";
    private final CodexWebEvidence evidence = new CodexWebEvidence();
    private long sequence;

    private static ObjectNode start(String id) {
        return JsonNodeFactory.instance.objectNode().put("type", "webSearch").put("id", id);
    }

    private static ObjectNode ui(String id, String url) {
        var item = start(id);
        item.putObject("action").put("type", "openPage").put("url", url);
        return item;
    }

    private static ObjectNode raw(String id, String url) {
        var item = start(id).put("type", "web_search_call").put("status", "completed");
        item.putObject("action").put("type", "open_page").put("url", url);
        return item;
    }

    private void observe(String method, ObjectNode item) {
        evidence.observe(item, method, ++sequence);
    }

    @Test void retryKeepsOnlyPagesBeforeSettlementAndNeverPromotesTheInterruptedPost() {
        page("first", FIRST);
        long paid = ++sequence;
        page("second", SECOND);
        var retry = evidence.retry(paid);
        assertEquals(List.of(), retry.pages(0, Long.MAX_VALUE));
        assertEquals(List.of(), retry.chatOpenedPages(0, Long.MAX_VALUE));
        assertFalse(retry.searched(0, Long.MAX_VALUE));
        assertEquals(List.of(FIRST), retry.withSettledPages(List.of()));
        assertEquals(List.of(FIRST, SECOND), retry.retry(0).withSettledPages(List.of(FIRST, SECOND)));
    }

    @Test void terminalConflictOrReusedIdVoidsTheEarlierReceipt() {
        page("first", FIRST);
        page("second", SECOND);
        var retry = evidence.retry(++sequence);
        retry.observe(ui("first", SECOND), SNAPSHOT, ++sequence);
        assertEquals(List.of(SECOND), retry.withSettledPages(List.of()));
        retry.observe(start("second"), START, ++sequence);
        assertTrue(retry.withSettledPages(List.of()).isEmpty());
        retry.observe(raw("second", FIRST), RAW, ++sequence);
        retry.observe(ui("second", FIRST), UI, ++sequence);
        assertEquals(List.of(FIRST), retry.pages(0, Long.MAX_VALUE));
    }

    private void page(String id, String url) {
        observe(START, start(id));
        observe(UI, ui(id, url));
        observe(RAW, raw(id, url));
    }

    @Test void aggregateDiagnosticsContainOnlyCountsAndCannotPromoteAMissingSource() {
        page("private-id", FIRST);
        long boundary = sequence;
        page("internal", "turn0search0");
        page("filtered", "http://localhost/private");
        observe(START, start("failed"));
        observe(RAW, raw("failed", SECOND).put("status", "failed"));
        observe(START, start("changed"));
        observe(UI, ui("changed", FIRST));
        observe(RAW, raw("changed", SECOND));
        observe(START, start("query"));
        var query = raw("query", SECOND);
        query.withObject("/action").put("type", "search").put("query", "private query");
        observe(RAW, query);
        observe(UI, query);
        observe(START, start("waiting"));
        page("verified", SECOND);
        String counts = " started=8 queries=1 pageActions=6 noUrl=1 filtered=1 badStatus=1 conflict=1"
                + " unpaired=1 outside=1 verified=1";
        assertEquals("searchEvidence attempt=finished" + counts, evidence.counts(false, boundary, sequence + 1));
        assertEquals("searchEvidence attempt=retry" + counts, evidence.counts(true, boundary, sequence + 1));
        assertEquals(List.of(SECOND), evidence.pages(boundary, sequence + 1));
        assertEquals(List.of(FIRST, SECOND), evidence.pages(0, sequence + 1));
    }

    @Test void eitherOrderMatchesOnThePublicPageAndPreservesFirstSeenOrder() {
        observe(START, start("one"));
        observe(START, start("two"));
        observe(RAW, raw("two", SECOND + "#abstract"));
        observe(UI, ui("two", SECOND + "#abstract"));
        observe(UI, ui("one", "HTTPS://Papers.Example.Test:443/first?q=test"));
        observe(RAW, raw("one", FIRST));
        page("duplicate", FIRST + "#another");
        observe(SNAPSHOT, ui("one", FIRST));
        assertEquals(List.of(FIRST, SECOND + "#abstract"), evidence.pages(0, sequence + 1));
    }

    @Test void bothConfirmationsMustBeAfterTheSameStartAndBeforeTheAnswer() {
        page("before", FIRST);
        page("across", SECOND);
        assertEquals(List.of(FIRST), evidence.pages(0, 6));
        assertEquals(List.of(SECOND), evidence.pages(3, 7));
        assertTrue(evidence.pages(4, 7).isEmpty());
        assertTrue(evidence.pages(5, 7).isEmpty());
    }

    @Test void eitherWireSpellingCanConfirmAccessButAnAddressOrResultListCannot(@TempDir Path root)
            throws Exception {
        var stream = new StringBuilder(TURN);
        for (String id : List.of("opened", "found", "query", "unknown")) {
            var address = switch (id) {
                case "opened" -> FIRST;
                case "found" -> SECOND;
                default -> FIRST + "/unread";
            };
            var visible = ui(id, address);
            var nativeItem = raw(id, address);
            for (var frame : List.of(visible, nativeItem)) {
                var action = frame.withObject("/action");
                action.put("type", switch (id) {
                    case "opened" -> "open_page";
                    case "found" -> "findInPage";
                    case "query" -> "search";
                    default -> "unknown";
                });
                if (id.equals("query")) action.putArray("sources").addObject().put("type", "url").put("url", address);
            }
            stream.append(frame(START, start(id))).append(frame(RAW, nativeItem)).append(frame(UI, visible));
        }
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, stream + PENDING_ANSWER + SUMMARY, true)) {
            server.startRoundThread("chosen", "Check the source.");
            server.startTurn("Read the public material.", "high");
            var result = server.awaitCompletion(Duration.ofSeconds(5), ignored -> {});
            assertTrue(result.successful());
            assertEquals(List.of(FIRST, SECOND), result.searchSources());
        }
    }

    @Test void missingOrCrossedEventsCannotBeFilledByATerminalSnapshot() {
        observe(UI, ui("orphan", FIRST));
        observe(RAW, raw("orphan", FIRST));
        observe(START, start("one"));
        observe(START, start("two"));
        observe(UI, ui("one", FIRST));
        observe(RAW, raw("two", FIRST));
        observe(SNAPSHOT, ui("one", FIRST));
        observe(SNAPSHOT, ui("two", FIRST));
        assertTrue(evidence.pages(0, sequence + 1).isEmpty());
    }

    @Test void aConflictingSnapshotUrlActionOrRepeatedEventInvalidatesOnlyThatCall() {
        page("veto", FIRST);
        observe(SNAPSHOT, ui("veto", SECOND));
        observe(START, start("different"));
        observe(RAW, raw("different", FIRST));
        observe(UI, ui("different", SECOND));
        observe(START, start("action"));
        var find = raw("action", FIRST);
        find.withObject("/action").put("type", "find_in_page");
        observe(RAW, find);
        observe(UI, ui("action", FIRST));
        page("reused", FIRST);
        observe(START, start("reused"));
        page("repeated", FIRST);
        observe(RAW, raw("repeated", FIRST));
        page("valid", SECOND);
        assertEquals(List.of(SECOND), evidence.pages(0, sequence + 1));
    }

    @Test void aRawCompletionNeedsExplicitSuccessAndNoError() {
        var missing = raw("missing", FIRST);
        missing.remove("status");
        for (var item : List.of(missing, raw("failed", FIRST).put("status", "failed"),
                raw("error", FIRST).put("error", "unavailable"),
                raw("partial", FIRST).put("incomplete_details", "interrupted"))) {
            String id = item.path("id").textValue();
            observe(START, start(id));
            observe(UI, ui(id, FIRST));
            observe(RAW, item);
        }
        assertTrue(evidence.pages(0, sequence + 1).isEmpty());
    }

    @Test void nestedActionFailuresInvalidatePairedPagesInResearchAndOnRetry() {
        for (String source : List.of(UI, RAW, SNAPSHOT)) {
            for (String reason : List.of("error", "status", "incomplete_details")) {
                String id = source + "-" + reason;
                observe(START, start(id));
                for (String event : List.of(UI, RAW, SNAPSHOT)) {
                    var item = event.equals(RAW) ? raw(id, FIRST) : ui(id, FIRST);
                    if (event.equals(source)) item.withObject("/action").put(reason, "failed");
                    observe(event, item);
                }
            }
        }
        assertTrue(evidence.pages(0, sequence + 1).isEmpty());
        assertFalse(evidence.searched(0, sequence + 1));
        assertTrue(evidence.counts(false, 0, sequence + 1).contains(" badStatus=9 "));
        assertTrue(evidence.retry(++sequence).withSettledPages(List.of()).isEmpty());
        page("success", SECOND);
        assertEquals(List.of(SECOND), evidence.pages(0, sequence + 1));
    }

    @Test void actionFailureCanVetoAnEarlierSettlementWithoutDiscardingAnotherCall() {
        page("before", FIRST);
        page("also", SECOND);
        var retry = evidence.retry(++sequence);
        var failed = ui("before", FIRST);
        failed.withObject("/action").putObject("error").put("message", "could not open");
        retry.observe(failed, SNAPSHOT, ++sequence);
        assertEquals(List.of(SECOND), retry.withSettledPages(List.of()));
    }

    @Test void aFailedQueryCannotSupportACitationAndQueryParametersRemainASeparateDisplayConcern() {
        observe(START, start("query"));
        for (String event : List.of(UI, RAW)) {
            var item = event.equals(UI) ? start("query") : start("query").put("status", "completed");
            item.putObject("action").put("type", "search").put("status", "failed");
            observe(event, item);
        }
        assertFalse(evidence.searched(0, ++sequence));
        observe(START, start("open"));
        var opened = raw("open", FIRST + "?version=2");
        opened.withObject("/action").put("status", "completed");
        observe(RAW, opened);
        observe(UI, ui("open", FIRST));
        assertTrue(evidence.pages(0, ++sequence).isEmpty(), "The UI did not confirm the requested version");
        page("same-version", FIRST + "?version=2");
        assertEquals(List.of(FIRST + "?version=2"), evidence.pages(0, ++sequence));
        assertTrue(evidence.chatOpenedPages(0, sequence).isEmpty());
    }

    @Test void malformedIdsAreRejectedAndLateDuplicatePagesKeepFirstSeenOrder() {
        page(" ", FIRST);
        observe(START, start("number").put("id", 4));
        observe(UI, ui("4", FIRST));
        observe(RAW, raw("4", FIRST));
        for (int i = 0; i < 512; i++) page("page-" + i, SECOND);
        page("last", FIRST);
        assertEquals(List.of(SECOND, FIRST), evidence.pages(0, sequence + 1));
    }

    @Test void overlappingSearchesAndFinalChatCitationsKeepEveryConfirmedPage(@TempDir Path root)
            throws Exception {
        var frames = new StringBuilder(TURN);
        var pages = new ArrayList<String>();
        for (int i = 0; i < 513; i++) {
            frames.append(frame(START, start("ws_" + i)));
            pages.add(FIRST + "/" + i);
        }
        for (int i = 0; i < pages.size(); i++) {
            frames.append(frame(UI, ui("ws_" + i, pages.get(i))))
                    .append(frame(RAW, raw("ws_" + i, pages.get(i))));
        }
        var message = JsonNodeFactory.instance.objectNode().put("type", "message").put("id", "message")
                .put("role", "assistant").put("status", "completed").put("phase", "final_answer");
        var annotations = message.putArray("content").addObject().put("type", "output_text").put("text", "verified")
                .putArray("annotations");
        for (var url : List.of(pages.getLast() + "#abstract", SECOND + "?token=private", SECOND)) {
            annotations.addObject().put("type", "url_citation").put("url", url);
        }
        frames.append(PENDING_ANSWER).append(frame(RAW, message)).append("""
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"message","phase":"final_answer","text":"verified"}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                """);
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, "", true)) {
            server.enableChatCitations();
            server.startRoundThread("chosen", "Compare synthetic pages.");
            server.startTurn("Check the argument.", "high");
            pipe.send(frames.toString());
            var progress = new Progress();
            var result = server.awaitCompletion(Duration.ofSeconds(10), progress);
            assertEquals("verified", result.text());
            assertEquals(pages.size(), Collections.frequency(progress.phases, Phase.SEARCHING));
            assertEquals(pages.size(), Collections.frequency(progress.phases, Phase.SEARCHED));
            pages.add(pages.getLast() + "#abstract");
            pages.add(SECOND);
            assertEquals(pages, result.searchSources());
        }
    }

    @Test void privateOrSignedLinksOnEitherSideAreDroppedBeforeMatching() {
        for (String url : List.of("file:///C:/notes.txt", "http://127.0.0.1/article",
                "https://papers.internal/report", "https://reader@papers.example.test/first",
                FIRST + "/%74oken/example", FIRST + "?%61ccess_token=example",
                FIRST + "#session=example", FIRST + "?X-Amz-Signature=example")) {
            page("both-" + sequence, url);
            String id = "raw-" + sequence;
            observe(START, start(id));
            observe(UI, ui(id, FIRST));
            observe(RAW, raw(id, url));
            id = "ui-" + sequence;
            observe(START, start(id));
            observe(RAW, raw(id, FIRST));
            observe(UI, ui(id, url));
        }
        assertTrue(evidence.pages(0, sequence + 1).isEmpty());
    }

    @Test void acknowledgedSteerAndRetryBothRequireNewSearchesInTheSameTurn(@TempDir Path root) throws Exception {
        for (boolean steer : List.of(true, false)) {
            try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, "", true)) {
                server.startRoundThread("chosen", "Compare synthetic pages.");
                server.startTurn("Check the argument.", "high");
                pipe.send(frames("old", FIRST) + frame(START, start("pending")));
                if (steer) {
                    pipe.send("""
                            {"id":3,"result":{"turnId":"A"}}
                            """);
                    server.steer("Use a new page.");
                } else {
                    pipe.send("""
                            {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":true}}
                            """);
                }
                pipe.send(frame(UI, ui("pending", FIRST)) + frame(RAW, raw("pending", FIRST))
                        + frames("otherThread", FIRST).replace("\"threadId\":\"T\"", "\"threadId\":\"other\"")
                        + frames("otherTurn", FIRST).replace("\"turnId\":\"A\"", "\"turnId\":\"other\"")
                        + frames("new", SECOND) + """
                        {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"final","phase":"final_answer","text":"revised"}}}
                        {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                        """);
                var result = server.awaitCompletion(Duration.ofSeconds(5), ignored -> {});
                assertEquals("revised", result.text());
                assertEquals(List.of(SECOND), result.searchSources());
            }
        }
    }

    private static final String TURN = """
            {"method":"turn/started","params":{"threadId":"T","turn":{"id":"A","status":"inProgress"}}}
            """;

    private static final class Progress implements ResponseActivity {
        final LinkedBlockingQueue<Phase> phases = new LinkedBlockingQueue<>();
        final StringBuilder text = new StringBuilder();

        @Override public void activity(Phase phase) { phases.add(phase); }
        @Override public void accept(String value) { text.append(value); }
    }

    @Test void liveProgressPrecedesTextAndIgnoresOtherThreadsAndTurns(@TempDir Path root) throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor();
             var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, "", true)) {
            server.startRoundThread("chosen", "Compare synthetic pages.");
            server.startTurn("Check the argument.", "high");
            var progress = new Progress();
            var result = pool.submit(() -> server.awaitCompletion(Duration.ofSeconds(10), progress));
            assertEquals(Phase.CONNECTED, progress.phases.poll(3, TimeUnit.SECONDS));
            var foreign = TURN + frames("other", SECOND);
            pipe.send(foreign.replace("\"T\"", "\"previous-thread\"")
                    + foreign.replace("\"A\"", "\"previous-turn\"")
                    + TURN + TURN + frame(START, start("active")));
            assertEquals(Phase.ACCEPTED, progress.phases.poll(3, TimeUnit.SECONDS));
            assertEquals(Phase.SEARCHING, progress.phases.poll(3, TimeUnit.SECONDS));
            pipe.send(frame(UI, ui("active", FIRST)) + frame(RAW, raw("active", FIRST)));
            assertEquals(Phase.SEARCHED, progress.phases.poll(3, TimeUnit.SECONDS));
            assertFalse(result.isDone());
            assertTrue(progress.text.isEmpty());
            pipe.send("""
                    {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"answer","delta":"visible"}}
                    {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"answer","phase":"final_answer","text":"visible"}}}
                    {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                    """);
            var answer = result.get(3, TimeUnit.SECONDS);
            assertEquals("visible", answer.text());
            assertEquals(List.of(FIRST), answer.searchSources());
            assertEquals("visible", progress.text.toString());
            assertTrue(progress.phases.isEmpty());
        }
    }

    private static final String PENDING_ANSWER = """
            {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"message","phase":"final_answer","text":""}}}
            """;
    private static final String SUMMARY = """
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","itemsView":"summary",
            "items":[{"type":"agentMessage","id":"message","phase":"final_answer","text":"verified"}]}}}
            """.strip().replace("\n", "") + "\n";

    @Test void searchProgressRequiresBothSuccessfulCompletionsInEitherOrder(@TempDir Path root)
            throws Exception {
        for (boolean rawFirst : List.of(true, false)) {
            for (String failed : List.of(UI, RAW, "none")) {
                var visible = ui("ws", FIRST);
                var nativeItem = raw("ws", FIRST);
                if (failed.equals(UI)) visible.withObject("action").put("status", "failed");
                if (failed.equals(RAW)) nativeItem.withObject("action").put("error", "unavailable");
                String uiEvent = frame(UI, visible);
                String rawEvent = frame(RAW, nativeItem);
                String events = TURN + frame(START, start("ws"))
                        + (rawFirst ? rawEvent + uiEvent : uiEvent + rawEvent) + PENDING_ANSWER + SUMMARY;
                try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, events, true)) {
                    server.startRoundThread("chosen", "Read a public page.");
                    server.startTurn("Check.", "high");
                    var progress = new Progress();
                    var answer = server.awaitCompletion(Duration.ofSeconds(3), progress);
                    assertTrue(progress.phases.contains(Phase.SEARCHING));
                    assertEquals(failed.equals("none") ? 1 : 0, Collections.frequency(progress.phases, Phase.SEARCHED));
                    assertEquals(failed.equals("none") ? List.of(FIRST) : List.of(), answer.searchSources());
                }
            }
        }
    }

    @Test void progressEvidenceAndSummaryRequireTheEntireLongId(@TempDir Path root) throws Exception {
        String prefix = "p".repeat(1024);
        String search = prefix + "s";
        String message = prefix + "m";
        String started = TURN + frame(START, start(search)) + frame(UI, ui(search, FIRST));
        for (String mismatch : List.of("none", "raw", "summary")) {
            String rawId = mismatch.equals("raw") ? prefix + "other" : search;
            String summaryId = mismatch.equals("summary") ? prefix + "other" : message;
            String events = started + frame(RAW, raw(rawId, FIRST))
                    + PENDING_ANSWER.replace("message", message) + SUMMARY.replace("message", summaryId);
            try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, events, true)) {
                server.startRoundThread("chosen", "Read a public page.");
                server.startTurn("Check.", "high");
                var progress = new Progress();
                var answer = server.awaitCompletion(Duration.ofSeconds(3), progress);
                assertTrue(progress.phases.contains(Phase.SEARCHING));
                assertEquals(search.equals(rawId), progress.phases.contains(Phase.SEARCHED));
                boolean valid = mismatch.equals("none");
                assertEquals(valid, answer.successful());
                assertEquals(valid ? "verified" : "", answer.text());
                assertEquals(valid ? List.of(FIRST) : List.of(), answer.searchSources());
            }
        }
    }

    @Test void aRetrySummaryNeedsBothFreshSearchConfirmationsAndANewMessageStart(@TempDir Path root)
            throws Exception {
        String previous = frames("page", FIRST) + PENDING_ANSWER + """
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"message","phase":"final_answer","text":"stale"}}}
                {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":true}}
                """;
        String fresh = frames("page", SECOND);
        String complete = fresh + PENDING_ANSWER;
        for (String events : List.of(complete, fresh, PENDING_ANSWER,
                frame(START, start("page")) + frame(UI, ui("page", SECOND)) + PENDING_ANSWER,
                frame(START, start("page")) + frame(RAW, raw("page", SECOND)) + PENDING_ANSWER)) {
            try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, previous + events + SUMMARY, true)) {
                server.startRoundThread("chosen", "Read a public page.");
                server.startTurn("Check.", "high");
                var answer = server.awaitCompletion(Duration.ofSeconds(3), ignored -> fail());
                boolean valid = events.equals(complete);
                assertEquals(valid, answer.successful());
                assertEquals(valid ? "verified" : "", answer.text());
                assertEquals(valid ? List.of(SECOND) : List.of(), answer.searchSources());
                assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(2));
            }
        }
    }

    @Test void theOriginalConsumerCanFinishFromTheMatchingNativeSummary(@TempDir Path root) throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor();
             var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, "", true)) {
            server.startRoundThread("chosen", "Read a public page.");
            assertTrue(server.pendingTurn().isEmpty());
            server.startTurn("Check.", "high");
            var pending = server.pendingTurn().orElseThrow();
            assertEquals("T", pending.threadId());
            assertEquals("A", pending.turnId());
            assertEquals("PendingTurn[redacted]", pending.toString());
            var progress = new Progress();
            var result = pool.submit(() -> server.awaitCompletion(Duration.ofSeconds(10), progress));
            assertEquals(Phase.CONNECTED, progress.phases.poll(3, TimeUnit.SECONDS));
            assertTrue(server.canAwait(pending));
            assertThrows(IllegalStateException.class, () -> server.awaitCompletion(Duration.ofSeconds(2), progress));
            pipe.send(frames("tool", FIRST) + PENDING_ANSWER + SUMMARY);
            var answer = result.get(3, TimeUnit.SECONDS);
            assertEquals("verified", answer.text());
            assertEquals(List.of(FIRST), answer.searchSources());
            assertTrue(progress.text.isEmpty());
            assertFalse(server.canAwait(pending));
            assertTrue(server.pendingTurn().isEmpty());
            assertEquals("turn/start", pipe.sent(1).path("method").textValue());
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(2));
        }
    }

    @Test void aCompletelyUnphasedAnswerAlsoHasAnAuthoritativeSummary(@TempDir Path root) throws Exception {
        String events = frames("tool", FIRST) + (PENDING_ANSWER + SUMMARY).replace("\"final_answer\"", "null");
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, events, true)) {
            server.startRoundThread("chosen", "Read a public page.");
            server.startTurn("Check.", "high");
            var answer = server.awaitCompletion(Duration.ofSeconds(3), ignored -> fail());
            assertEquals("verified", answer.text());
            assertEquals(List.of(FIRST), answer.searchSources());
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(2));
        }
    }

    @Test void matchingIdsCannotReviveAnotherConnectionOrACancelledWait(@TempDir Path root) throws Exception {
        try (var firstPipe = new SyntheticCodexPipe(); var first = firstPipe.open(root, "", true);
             var nextPipe = new SyntheticCodexPipe(); var next = nextPipe.open(root, "", true)) {
            for (var server : List.of(first, next)) {
                server.startRoundThread("chosen", "Read a public page.");
                server.startTurn("Check.", "high");
            }
            var firstTurn = first.pendingTurn().orElseThrow();
            var nextTurn = next.pendingTurn().orElseThrow();
            assertEquals(firstTurn.threadId(), nextTurn.threadId());
            assertEquals(firstTurn.turnId(), nextTurn.turnId());
            assertFalse(next.canAwait(firstTurn));
            firstPipe.close();
            assertFalse(first.canAwait(firstTurn));
            assertTrue(first.pendingTurn().isEmpty());
            nextPipe.send("""
                    {"id":3,"result":{}}
                    """);
            next.interrupt();
            assertFalse(next.canAwait(nextTurn));
            assertTrue(next.pendingTurn().isEmpty());
            assertEquals("turn/interrupt", nextPipe.sent(2).path("method").textValue());
        }
    }

    @Test void aSummaryCannotReplaceMissingEvidenceOrOverrideAnInterruption(@TempDir Path root) throws Exception {
        String page = frames("tool", FIRST);
        String retry = """
                {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":true}}
                """;
        for (String events : List.of(
                page + SUMMARY,
                PENDING_ANSWER + page + SUMMARY,
                frame(START, start("tool")) + frame(UI, ui("tool", FIRST)) + PENDING_ANSWER + SUMMARY,
                page + PENDING_ANSWER + retry + SUMMARY,
                page + PENDING_ANSWER.replace("final_answer", "commentary") + SUMMARY,
                page + PENDING_ANSWER + SUMMARY.replace("\"final_answer\"", "null"),
                page + PENDING_ANSWER + SUMMARY.replace("\"phase\"", "\"status\":\"incomplete\",\"phase\""),
                page + PENDING_ANSWER + SUMMARY.replace("\"message\"", "\"other\""),
                page + (PENDING_ANSWER + SUMMARY).replace("\"message\"", "\" \""),
                page + (PENDING_ANSWER + SUMMARY).replace("\"message\"", "4"),
                page + PENDING_ANSWER + SUMMARY.replace("final_answer", "commentary"),
                page + PENDING_ANSWER + SUMMARY.replace("summary", "notLoaded"),
                page + PENDING_ANSWER + SUMMARY.replace("\"completed\"", "\"interrupted\""),
                page + PENDING_ANSWER + SUMMARY.replace("\"completed\"", "\"failed\""),
                page + PENDING_ANSWER + SUMMARY.replace("\"itemsView\"", "\"error\":{},\"itemsView\""))) {
            try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, events, true)) {
                server.startRoundThread("chosen", "Read a public page.");
                server.startTurn("Check.", "high");
                var answer = server.awaitCompletion(Duration.ofSeconds(3), ignored -> fail());
                assertFalse(answer.successful());
                assertEquals("", answer.text());
                assertTrue(answer.searchSources().isEmpty());
                assertTrue(server.pendingTurn().isEmpty());
                assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(2));
            }
        }
    }

    @Test void aLateRawEventAfterRetryCannotFinishAnEarlierSearch(@TempDir Path root) throws Exception {
        var retry = """
                {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":true}}
                """;
        var events = TURN + frame(START, start("stale")) + retry + frame(RAW, raw("stale", SECOND))
                + frame(UI, ui("stale", SECOND)) + """
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"interrupted"}}}
                """;
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, events, true)) {
            server.startRoundThread("chosen", "Compare synthetic pages.");
            server.startTurn("Check the argument.", "high");
            var progress = new Progress();
            var answer = server.awaitCompletion(Duration.ofSeconds(5), progress);
            assertFalse(answer.successful());
            assertTrue(answer.searchSources().isEmpty());
            assertEquals(List.of(Phase.CONNECTED, Phase.ACCEPTED, Phase.SEARCHING, Phase.RETRYING),
                    List.copyOf(progress.phases));
            assertTrue(progress.text.isEmpty());
        }
    }

    @Test void confirmedWebSearchNeverAuthorizesLocalTools(@TempDir Path root) throws Exception {
        for (String type : List.of("commandExecution", "fileChange", "mcpToolCall", "dynamicToolCall")) {
            var tool = JsonNodeFactory.instance.objectNode().put("type", type).put("id", "local");
            var events = TURN + frames("page", FIRST) + frame(START, tool) + PENDING_ANSWER + SUMMARY;
            try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, events, true)) {
                server.startRoundThread("chosen", "Only public web search is available.");
                server.startTurn("Check a reference.", "high");
                var progress = new Progress();
                var result = server.awaitCompletion(Duration.ofSeconds(5), progress);
                assertEquals(CodexAppServer.FailureKind.UNEXPECTED_TOOL, result.failureKind(), type);
                assertTrue(result.searchSources().isEmpty());
                assertTrue(result.text().isEmpty());
                assertTrue(progress.text.isEmpty());
                assertFalse(pipe.isAlive());
            }
        }
    }

    @Test void disabledSearchRejectsToolEventsWithoutProgressOrText(@TempDir Path root) throws Exception {
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, TURN + frames("tool", FIRST))) {
            server.startRoundThread("chosen", "No tools.");
            server.startTurn("Check the argument.", "high");
            var progress = new Progress();
            var answer = server.awaitCompletion(Duration.ofSeconds(5), progress);
            assertEquals(CodexAppServer.FailureKind.UNEXPECTED_TOOL, answer.failureKind());
            assertEquals(List.of(Phase.CONNECTED, Phase.ACCEPTED), List.copyOf(progress.phases));
            assertTrue(progress.text.isEmpty());
        }
    }

    private static String frames(String id, String url) {
        return frame(START, start(id)) + frame(UI, ui(id, url)) + frame(RAW, raw(id, url));
    }

    private static String frame(String method, ObjectNode item) {
        var frame = JsonNodeFactory.instance.objectNode().put("method", method);
        frame.putObject("params").put("threadId", "T").put("turnId", "A").set("item", item);
        return frame + "\n";
    }
}
