package com.xenoamess.cyan_potion.laevateinn.codex;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

class CodexReconnectStartTest {
    private static final String RETRY = """
            {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":true}}
            """;
    private static final String LATE = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"old","phase":"final_answer","text":"stale"}}}
            """;
    private static final String PAGE = """
            {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"page"}}}
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"page","action":{"type":"openPage","url":"https://papers.example.test/new"}}}}
            {"method":"rawResponseItem/completed","params":{"threadId":"T","turnId":"A","item":{"type":"web_search_call","id":"page","status":"completed","action":{"type":"open_page","url":"https://papers.example.test/new"}}}}
            """;
    private static final String SUMMARY = """
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","itemsView":"summary",
            "items":[{"type":"agentMessage","id":"fresh","phase":"final_answer","text":"verified"}]}}}
            """.strip().replace("\n", "") + "\n";

    private static String start(String id) {
        return """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"%s","phase":"final_answer","text":""}}}
                """.formatted(id);
    }

    private static CodexAppServer.Completion collect(Path root, String events) throws IOException {
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(root, events, true)) {
            server.startRoundThread("chosen", "Read a public page.");
            server.startTurn("Check.", "high");
            var result = server.awaitCompletion(Duration.ofSeconds(3), ignored -> fail());
            assertEquals("thread/start", pipe.sent(0).path("method").textValue());
            assertEquals("turn/start", pipe.sent(1).path("method").textValue());
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(2));
            return result;
        }
    }

    @Test
    void anUnfinishedMessageBeforeRetryDoesNotHideTheOnlyFreshSummary(@TempDir Path root) throws Exception {
        var previous = PAGE.replace("/new", "/old") + start("old") + RETRY;
        var result = collect(root, previous + PAGE + start("fresh") + SUMMARY);
        assertEquals("verified", result.text());
        assertEquals(List.of("https://papers.example.test/new"), result.searchSources());
    }

    @Test
    void aLateCompletionDoesNotHideTheNextFreshSummary(@TempDir Path root) throws Exception {
        var result = collect(root, start("old") + RETRY + LATE + PAGE + start("fresh") + SUMMARY);
        assertEquals("verified", result.text());
        assertEquals(List.of("https://papers.example.test/new"), result.searchSources());
    }

    @Test
    void aRetryStillRequiresOneMatchingFreshStartAndFreshEvidence(@TempDir Path root) throws Exception {
        var previous = PAGE.replace("/new", "/old") + start("old") + RETRY;
        for (var events : List.of(
                PAGE + start("other") + start("fresh") + SUMMARY,
                PAGE + start("fresh") + SUMMARY.replace("fresh", "old"),
                PAGE + start("fresh").replace("\"turnId\":\"A\"", "\"turnId\":\"B\"") + SUMMARY,
                PAGE + SUMMARY.replace("fresh", "old"),
                start("fresh") + SUMMARY)) {
            var result = collect(root, previous + events);
            assertEquals(CodexAppServer.FailureKind.NO_FINAL_ANSWER, result.failureKind());
            assertEquals("", result.text());
            assertEquals(List.of(), result.searchSources());
        }
    }

    @Test
    void aLateCompletionKeepsItsOriginalStartAcrossRetry(@TempDir Path root) throws Exception {
        var stale = SUMMARY.replace("fresh", "old").replace("verified", "stale");
        var result = collect(root, start("old") + RETRY + PAGE + LATE + stale);
        assertEquals(CodexAppServer.FailureKind.NO_FINAL_ANSWER, result.failureKind());
        assertEquals("", result.text());
        assertEquals(List.of(), result.searchSources());
    }
}
