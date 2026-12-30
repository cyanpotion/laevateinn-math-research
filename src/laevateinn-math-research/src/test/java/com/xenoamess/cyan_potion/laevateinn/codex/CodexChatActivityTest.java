package com.xenoamess.cyan_potion.laevateinn.codex;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class CodexChatActivityTest {
    @TempDir Path home;
    private static final Duration WAIT = Duration.ofSeconds(10);
    private static final String COMPLETE = """
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;
    private static final String FINAL = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"a","phase":"final_answer","text":"正文"}}}
            """;
    private static final String RETRY = """
            {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":true,"error":{"message":"private"}}}
            """;
    private static final String NOTE = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"c","phase":"commentary","text":"正在核对。\\n再比一遍。"}}}
            """;

    private final List<String> events = new ArrayList<>();
    private final List<String> opened = new ArrayList<>();
    private final LinkedBlockingQueue<String> text = new LinkedBlockingQueue<>();
    private final ResponseActivity preview = new ResponseActivity() {
        @Override public void activity(Phase phase) {
            if (phase == Phase.RETRYING) {
                text.clear();
                events.add(phase.name());
            }
        }
        @Override public void accept(String part) { text.add(part); }
        @Override public void chatActivity(String action, String detail) { events.add(action + " " + detail); }
        @Override public void chatOpenedPages(List<String> pages) { opened.addAll(pages); }
    };

    private CodexAppServer.Completion chat(String frames, boolean web) throws Exception {
        try (var pipe = new SyntheticCodexPipe(); var server = pipe.open(home, "", web)) {
            if (web) server.enableChatCitations();
            server.startChatThread("chosen", "Chat.", 0, 0);
            server.startTurn("Question", "high");
            pipe.send(frames);
            return server.awaitCompletion(WAIT, preview);
        }
    }

    private static final String ANONYMOUS = """
            {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","delta":"临时片段"}}
            """;

    @Test void anonymousDeltasStreamImmediatelyButDoNotEchoTheCompletedAnswer() throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor();
             var pipe = new SyntheticCodexPipe(); var server = pipe.open(home, "")) {
            server.startChatThread("chosen", "Chat.", 0, 0);
            server.startTurn("Question", "high");
            var result = pool.submit(() -> server.awaitCompletion(WAIT, preview));
            pipe.send(ANONYMOUS.replace("临时片段", "旧前缀"));
            assertEquals("旧前缀", text.poll(3, TimeUnit.SECONDS));
            pipe.send(RETRY + ANONYMOUS);
            assertEquals("临时片段", text.poll(3, TimeUnit.SECONDS));
            assertFalse(result.isDone());
            pipe.send(FINAL + COMPLETE);
            assertEquals("正文", result.get(3, TimeUnit.SECONDS).text());
            assertTrue(text.isEmpty());
            assertEquals(List.of("RETRYING"), events);
        }
    }

    @Test void anAnonymousPrefixCannotSuppressTheNextAttemptsUnstreamedAnswer() throws Exception {
        var result = chat(ANONYMOUS + RETRY + FINAL + COMPLETE, false);
        assertEquals(List.of("正文"), List.copyOf(text));
        assertEquals("正文", result.text());
        assertEquals(List.of("RETRYING"), events);
    }

    @Test void aMissingDeltaIdDoesNotExposeExplicitCommentaryOrSwallowTheNextReply() throws Exception {
        String start = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"c","phase":"commentary"}}}
                """;
        for (String item : List.of(start, start.replace("\"id\":\"c\",", ""))) {
            text.clear();
            events.clear();
            var result = chat(item + ANONYMOUS + NOTE + FINAL + COMPLETE, false);
            assertEquals(List.of("进度说明 正在核对。\n再比一遍。"), events);
            assertEquals(List.of("正文"), List.copyOf(text));
            assertEquals("正文", result.text());
        }
    }

    @Test void identifiableCommentaryWaitsWhileExplicitAnswerDeltasStreamBeforeCompletion() throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor();
             var pipe = new SyntheticCodexPipe(); var server = pipe.open(home, "")) {
            server.startChatThread("chosen", "Chat.", 0, 0);
            server.startTurn("Question", "high");
            var result = pool.submit(() -> server.awaitCompletion(WAIT, preview));
            pipe.send("""
                    {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"c","delta":"正在"}}
                    """ + NOTE + """
                    {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"a","phase":"final_answer"}}}
                    {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"a","delta":"正"}}
                    """);
            assertEquals("正", text.poll(3, TimeUnit.SECONDS));
            assertFalse(result.isDone());
            pipe.send("""
                    {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"a","delta":"文"}}
                    """ + FINAL + COMPLETE);
            assertEquals("正文", result.get(3, TimeUnit.SECONDS).text());
            assertEquals(List.of("文"), List.copyOf(text));
            assertEquals(List.of("进度说明 正在核对。\n再比一遍。"), events);
        }
    }

    @Test void missingPhaseWaitsForTheWholeMessageAndNeverDropsTheAnswer() throws Exception {
        String unclassified = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"a","phase":null}}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"a","delta":"正"}}
                """;
        for (String answer : List.of(NOTE + unclassified + FINAL,
                unclassified + FINAL.replace("\"phase\":\"final_answer\",", ""))) {
            text.clear();
            assertEquals("正文", chat(answer + COMPLETE, false).text());
            assertEquals(List.of("正文"), List.copyOf(text));
        }
        assertEquals(List.of("进度说明 正在核对。\n再比一遍。"), events);
    }

    @Test void publicSectionsAndCompactionStaySeparateFromRawFieldsAndTheAnswer() throws Exception {
        var result = chat(NOTE.replace("\"T\"", "\"other\"") + NOTE.replace("\"A\"", "\"other\"") + """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"reasoning","id":"r","content":["private"]}}}
                {"method":"item/reasoning/textDelta","params":{"threadId":"T","turnId":"A","itemId":"r","summaryIndex":0,"delta":"private"}}
                {"method":"item/reasoning/summaryTextDelta","params":{"threadId":"T","turnId":"A","itemId":"r","summaryIndex":0,"delta":"先看图。"}}
                {"method":"item/reasoning/summaryPartAdded","params":{"threadId":"T","turnId":"A","itemId":"r","summaryIndex":1}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"reasoning","id":"r","summary":["先看图。","再验算。","C:/private/data"],"content":["private"]}}}
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"contextCompaction","id":"p","text":"private"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"contextCompaction","id":"p","text":"private"}}}
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"c","phase":"commentary"}}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"c","delta":"检查 Bear"}}
                {"method":"item/agentMessage/delta","params":{"threadId":"T","turnId":"A","itemId":"c","delta":"er private"}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"c","phase":"commentary","text":"检查 Bearer private"}}}
                """ + FINAL + COMPLETE, false);
        assertEquals(List.of("公开摘要 先看图。", "公开摘要 再验算。", "压缩上下文 开始", "压缩上下文 结束",
                "进度说明 检查 （内容已隐藏）"), events);
        assertEquals("正文", result.text());
        assertEquals(List.of("正文"), List.copyOf(text));
        assertTrue(result.searchSources().isEmpty());
    }

    private static final String QUERY = """
            {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"q","action":{"type":"search","query":"第一条"}}}}
            {"method":"rawResponseItem/completed","params":{"threadId":"T","turnId":"A","item":{"type":"web_search_call","id":"q","status":"completed","action":{"type":"search","query":"raw query","sources":[{"url":"https://example.org/raw"}]}}}}
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"q","action":{"type":"search","queries":["第一条","第二条","a@example.org"]}}}}
            """;
    private static final String PAGE = """
            {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"o"}}}
            {"method":"rawResponseItem/completed","params":{"threadId":"T","turnId":"A","item":{"type":"web_search_call","id":"o","status":"completed","action":{"type":"open_page","url":"https://example.org/book"}}}}
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"o","action":{"type":"openPage","url":"https://example.org/book"}}}}
            """;
    private static final String FIND = """
            {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"f"}}}
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"f","action":{"type":"findInPage","url":"https://example.org/book","pattern":"图 2"}}}}
            {"method":"rawResponseItem/completed","params":{"threadId":"T","turnId":"A","item":{"type":"web_search_call","id":"f","status":"completed","action":{"type":"find_in_page","url":"https://example.org/book","pattern":"raw pattern"}}}}
            """;

    @Test void termsAndPairedActionsUseUiFieldsOnlyAndKeepCitationDeduplication() throws Exception {
        var result = chat(QUERY + PAGE + FIND + FINAL + COMPLETE, true);
        assertEquals(List.of("检索 第一条", "检索 第二条", "打开网页 https://example.org/book",
                "页内查找 图 2 · https://example.org/book"), events);
        assertEquals(List.of("https://example.org/book"), opened);
        assertEquals(opened, result.searchSources());
        assertEquals("正文", result.text());
    }

    @Test void anUnpairedOrFailedActionAndASignedPageNeverAppearAsOpened() throws Exception {
        String failed = FIND.replace("\"status\":\"completed\"", "\"status\":\"failed\"");
        String unpaired = PAGE.lines().filter(line -> !line.contains("rawResponseItem"))
                .reduce("", (a, b) -> a + b + "\n");
        for (String rejected : List.of(failed, unpaired, PAGE.replace("/book", "/book?token=private"))) {
            var result = chat(rejected + FINAL + COMPLETE, true);
            assertTrue(result.searchSources().isEmpty());
            assertTrue(opened.isEmpty());
            assertTrue(events.isEmpty());
        }
    }

    @Test void retryKeepsThePublicLogButReplacesItsPreviewAndEvidence() throws Exception {
        var result = chat(PAGE + """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"reasoning","id":"r"}}}
                {"method":"item/reasoning/summaryTextDelta","params":{"threadId":"T","turnId":"A","itemId":"r","summaryIndex":0,"delta":"partial"}}
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"c","phase":"commentary"}}}
                """ + RETRY + NOTE + """
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"reasoning","id":"r","summary":["late"]}}}
                """ + FINAL + COMPLETE, true);
        assertEquals(List.of("打开网页 https://example.org/book", "RETRYING"), events);
        assertEquals("正文", result.text());
        assertTrue(result.searchSources().isEmpty());
        assertTrue(opened.isEmpty());
    }

    @Test void reconnectIsReportedOncePerMatchingRetryEvenBeforeTheFirstWord() throws Exception {
        var result = chat(RETRY.replace("\"A\"", "\"other\"") + RETRY + RETRY + FINAL + COMPLETE, false);
        assertEquals(List.of("RETRYING", "RETRYING"), events);
        assertEquals("正文", result.text());
        assertEquals(List.of("正文"), List.copyOf(text));
    }
}
