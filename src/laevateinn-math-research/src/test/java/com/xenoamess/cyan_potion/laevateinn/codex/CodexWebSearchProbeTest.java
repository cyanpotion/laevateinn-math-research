package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticDiscussion;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Native app-server with a synthetic Responses endpoint. URLs are data and are never fetched. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
public final class CodexWebSearchProbeTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String INSTRUCTIONS = "Check the synthetic references.";
    private static final String INPUT = "Compare HTTP specifications.";
    private static final String ANSWER = "Comparison complete.";
    private static final String OPENED = "https://www.rfc-editor.org/rfc/rfc9110.html";
    private static final String FOUND = "https://www.rfc-editor.org/rfc/rfc9112.html";
    private static final String QUERY = "https://www.rfc-editor.org/rfc/rfc9111.html";
    private static final String CITED = "https://www.rfc-editor.org/rfc/rfc9113.html";

    private record Call(String status, Map<String, ?> action) {}
    private record Attempt(boolean terminal, String answer, String citation, Call... calls) {
        Attempt(boolean terminal, String answer, Call... calls) { this(terminal, answer, null, calls); }
    }
    private record Stream(String sse, List<Object> output) {}
    private static final Call SEARCH = new Call("completed", Map.of("type", "search", "query", QUERY,
            "queries", List.of(QUERY), "sources", List.of(Map.of("type", "url", "url", QUERY))));
    private static final Call OPEN = new Call("completed", Map.of("type", "open_page", "url", OPENED));
    private static final Call FIND = new Call("completed", Map.of("type", "find_in_page", "url", FOUND,
            "pattern", "HTTP"));

    @Test void optionalChatSearchReportsOnlyThisTurnsActivityAndConfirmedPages(@TempDir Path root) throws Exception {
        var accounts = SyntheticAccounts.open(root.resolve("profile"));
        var owner = accounts.add("合成聊天");
        accounts.login(owner);
        accounts.select(owner);
        var history = new ArrayList<Turn>();
        var requests = new ConcurrentLinkedQueue<JsonNode>();
        var attempts = List.of(new Attempt(true, "HTTP 是应用层协议。"),
                new Attempt(true, "可以参看 RFC 9110。", OPEN), new Attempt(true, "它定义了 HTTP 语义。"));
        var questions = List.of("什么是 HTTP？", "请查阅相关规范。", "它定义了什么？");
        for (int i = 0; i < attempts.size(); i++) {
            var attempt = attempts.get(i);
            var question = questions.get(i);
            var prior = List.copyOf(history);
            var message = new Message("请回答本条消息，必要时查阅公开网页。", question);
            var expected = attempt.calls().length == 0 ? List.of(Phase.CONNECTED, Phase.ACCEPTED)
                    : List.of(Phase.CONNECTED, Phase.ACCEPTED, Phase.SEARCHING, Phase.SEARCHED);
            var phases = new ArrayList<Phase>();
            var opened = new ArrayList<String>();
            var preview = new StringBuilder();
            var directory = root.resolve("chat-turn-" + i);
            CodexRoundProbeTest.runLocal(directory, accounts.accessToken(owner), true, exchange -> {
                try (exchange) {
                    requests.add(JSON.readTree(exchange.getRequestBody()));
                    CodexRoundProbeTest.stream(exchange, response(attempt).sse());
                }
            }, server -> {
                try (var agent = SyntheticDiscussion.bind(accounts, owner, root.resolve("chat"), UUID.randomUUID(),
                        new RuleLoader(root.resolve("unused")), server, true)) {
                    agent.enableChatCitations();
                    var result = agent.executeChatTurn(message, Duration.ofSeconds(30), new ResponseActivity() {
                        @Override public void activity(Phase phase) { phases.add(phase); }
                        @Override public void chatOpenedPages(List<String> pages) { opened.addAll(pages); }
                        @Override public void accept(String text) {
                            assertEquals(expected, phases);
                            preview.append(text);
                        }
                    }, () -> {}, prior);
                    assertEquals(expected, phases);
                    assertEquals(attempt.answer(), preview.toString());
                    var pages = attempt.calls().length == 0 ? List.<String>of() : List.of(OPENED);
                    assertEquals(new ResearchAgent.MeteredRound(attempt.answer(), 11, 7, pages), result);
                    assertEquals(pages, opened);
                    history.add(new Turn(question, result.text()));
                }
            });
            assertEquals(1, requests.size());
            var request = requests.remove();
            assertEquals("auto", request.path("tool_choice").textValue());
            assertFalse(request.hasNonNull("previous_response_id") || request.hasNonNull("conversation"));
            assertFalse(request.toString().contains(OPENED));
            CodexRoundProbeTest.checkRestoredChatRequest(directory, request, true, prior, message);
        }
    }

    @Test void confirmedPageActionsReachTheFinalAnswer(@TempDir Path root) throws Exception {
        var result = run(root, List.of(new Attempt(true, ANSWER, SEARCH, OPEN, FIND)));
        assertTrue(result.successful());
        assertEquals(ANSWER, result.text());
        assertEquals(List.of(OPENED, FOUND), result.searchSources());
        assertEquals(11, result.inputTokens());
        assertEquals(7, result.outputTokens());
    }

    @Test void aUrlInTheQueryDoesNotProveThatCodexOpenedIt(@TempDir Path root) throws Exception {
        // 0.180.0 drops action.sources when converting a search into an app-server event.
        var result = run(root, List.of(new Attempt(true, ANSWER, SEARCH)));
        assertTrue(result.successful());
        assertEquals(ANSWER, result.text());
        assertTrue(result.searchSources().isEmpty());
    }

    @Test void onlyChatUsesTheFinalMessageCitationAfterACompletedSearch(@TempDir Path root) throws Exception {
        var attempt = new Attempt(true, ANSWER, CITED + "#section-1", SEARCH);
        var chat = run(root.resolve("chat"), true, List.of(attempt));
        assertTrue(chat.successful());
        assertEquals(ANSWER, chat.text());
        assertEquals(List.of(CITED + "#section-1"), chat.searchSources());

        var research = run(root.resolve("research"), List.of(attempt));
        assertTrue(research.successful());
        assertEquals(ANSWER, research.text());
        assertTrue(research.searchSources().isEmpty());
    }

    @Test void mixedChatEvidenceMarksOnlyConfirmedFinalAttemptPages(@TempDir Path root) throws Exception {
        var opened = new ArrayList<String>();
        var query = new Call("completed", Map.of("type", "open_page", "url", QUERY + "?id=5"));
        var chat = run(root, true, List.of(new Attempt(false, "Previous", OPEN),
                new Attempt(true, ANSWER, CITED, new Call("failed", OPEN.action()), FIND, query)), opened);
        assertTrue(chat.successful());
        assertEquals(List.of(FOUND, QUERY + "?id=5", CITED), chat.searchSources());
        assertEquals(List.of(FOUND), opened);
    }

    @Test void chatNeedsBothSuccessfulSearchAndAnActualAnnotation(@TempDir Path root) throws Exception {
        var prose = "See " + CITED;
        var attempts = List.of(new Attempt(true, ANSWER, CITED),
                new Attempt(true, ANSWER, CITED, new Call("failed", SEARCH.action())),
                new Attempt(true, prose, SEARCH));
        for (int i = 0; i < attempts.size(); i++) {
            var attempt = attempts.get(i);
            var result = run(root.resolve("missing-evidence-" + i), true, List.of(attempt));
            assertTrue(result.successful());
            assertEquals(attempt.answer(), result.text());
            assertTrue(result.searchSources().isEmpty());
        }
    }

    @Test void aRepeatedMessageIdCannotCarryACitationAcrossNativeRetries(@TempDir Path root) throws Exception {
        var search = new Call("completed", Map.of("type", "search", "query", QUERY, "queries", List.of(QUERY)));
        var result = run(root, true, List.of(new Attempt(false, ANSWER, CITED, search),
                new Attempt(true, ANSWER, SEARCH)));
        assertTrue(result.successful());
        assertEquals(ANSWER, result.text());
        assertTrue(result.searchSources().isEmpty());
    }

    @Test void aFailedPageCanStillEmitItemCompletedButCannotSupplyASource(@TempDir Path root) throws Exception {
        // The rawResponseItem/completed event retains the status omitted from item/completed.
        var result = run(root, List.of(new Attempt(true, ANSWER, new Call("failed", OPEN.action()), FIND)));
        assertTrue(result.successful());
        assertEquals(List.of(FOUND), result.searchSources());
    }

    @Test void disconnectAfterTheLastItemDiscardsThePreviewAndSources(@TempDir Path root) throws Exception {
        // One turn/start, followed by the original POST and all five native stream retries.
        var result = run(root, Collections.nCopies(6, new Attempt(false, ANSWER, OPEN)));
        assertFalse(result.successful());
        assertEquals("failed", result.status());
        assertTrue(result.acceptedBeforeFailure());
        assertEquals("", result.text());
        assertTrue(result.searchSources().isEmpty());
    }

    @Test void aRetryCanReuseTheSearchAndMessageIdsForNewEvidence(@TempDir Path root) throws Exception {
        var result = run(root, List.of(new Attempt(false, "Discard this preview.", OPEN),
                new Attempt(true, ANSWER, FIND)));
        assertTrue(result.successful());
        assertEquals(ANSWER, result.text());
        assertEquals(List.of(FOUND), result.searchSources());
    }

    @Test void aRetryWithoutAConfirmedPageCannotBorrowEarlierEvidence(@TempDir Path root) throws Exception {
        var result = run(root, List.of(new Attempt(false, "Discard this preview.", OPEN),
                new Attempt(true, ANSWER)));
        assertTrue(result.successful());
        assertEquals(ANSWER, result.text());
        assertTrue(result.searchSources().isEmpty());
    }

    private static CodexAppServer.Completion run(Path root, List<Attempt> attempts) throws Exception {
        return run(root, false, attempts);
    }

    private static CodexAppServer.Completion run(Path root, boolean chatCitations, List<Attempt> attempts)
            throws Exception {
        var opened = new ArrayList<String>();
        var result = run(root, chatCitations, attempts, opened);
        assertTrue(opened.isEmpty(), "Research, failed attempts and citations alone emit no chat page actions");
        return result;
    }

    private static CodexAppServer.Completion run(Path root, boolean chatCitations, List<Attempt> attempts,
                                                 List<String> opened) throws Exception {
        var requests = new ConcurrentLinkedQueue<JsonNode>();
        var completion = new AtomicReference<CodexAppServer.Completion>();
        var streams = new ArrayList<Stream>();
        for (var attempt : attempts) streams.add(response(attempt));
        CodexRoundProbeTest.runLocal(root, true, exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                var stream = streams.get(Math.min(requests.size(), streams.size()) - 1);
                CodexRoundProbeTest.stream(exchange, stream.sse());
            }
        }, server -> {
            if (chatCitations) server.enableChatCitations();
            server.startRoundThread("gpt-5.4", INSTRUCTIONS);
            server.startTurn(INPUT, "high");
            var preview = new StringBuilder();
            var expected = new ArrayList<>(List.of(Phase.CONNECTED, Phase.ACCEPTED));
            var expectedAtText = new ArrayList<List<Phase>>();
            for (var attempt : attempts) {
                if (!expectedAtText.isEmpty()) expected.add(Phase.RETRYING);
                for (var call : attempt.calls()) {
                    expected.add(Phase.SEARCHING);
                    if (call.status().equals("completed")) expected.add(Phase.SEARCHED);
                }
                expectedAtText.add(List.copyOf(expected));
            }
            var phases = new ArrayList<Phase>();
            var previews = new ArrayList<String>();
            completion.set(server.awaitCompletion(Duration.ofSeconds(45), new ResponseActivity() {
                @Override public void chatOpenedPages(List<String> pages) { opened.addAll(pages); }
                @Override public void activity(Phase phase) {
                    phases.add(phase);
                    if (phase == Phase.RETRYING) {
                        previews.add(preview.toString());
                        preview.setLength(0);
                    }
                }
                @Override public void accept(String delta) {
                    assertEquals(expectedAtText.get(previews.size()), phases);
                    preview.append(delta);
                }
            }));
            assertEquals(expected, phases);
            previews.add(preview.toString());
            assertEquals(attempts.stream().map(Attempt::answer).toList(), previews);
        });
        assertEquals(attempts.size(), requests.size());
        var first = requests.remove();
        CodexRoundProbeTest.checkRequest(root, first, true, INSTRUCTIONS, INPUT);
        // Completed items remain in native retry context even without response.completed.
        // They are neither a second user instruction nor evidence for the next answer.
        var expectedInput = JSON.createArrayNode();
        first.path("input").forEach(expectedInput::add);
        int index = 0;
        for (var request : requests) {
            for (var item : streams.get(index++).output()) expectedInput.add(JSON.<JsonNode>valueToTree(item));
            assertEquals(expectedInput, request.path("input"));
        }
        return completion.get();
    }

    /** A synthetic final answer, optionally with a page action and a separate citation. */
    public static String chatResponse(String answer, String page, String citation) throws IOException {
        var calls = page == null ? new Call[0]
                : new Call[]{new Call("completed", Map.of("type", "open_page", "url", page))};
        return response(new Attempt(true, answer, citation, calls)).sse();
    }

    private static Stream response(Attempt attempt) throws IOException {
        var calls = attempt.calls();
        var stream = new StringBuilder();
        var output = new ArrayList<Object>();
        event(stream, Map.of("type", "response.created", "response", Map.of("id", "resp_test", "status", "in_progress")));
        for (int i = 0; i < calls.length; i++) {
            String id = "ws_" + i;
            event(stream, Map.of("type", "response.output_item.added", "output_index", i,
                    "item", Map.of("type", "web_search_call", "id", id, "status", "in_progress")));
            for (String phase : List.of("in_progress", "searching", calls[i].status())) {
                event(stream, Map.of("type", "response.web_search_call." + phase, "output_index", i, "item_id", id));
            }
            var item = Map.of("type", "web_search_call", "id", id, "status", calls[i].status(),
                    "action", calls[i].action());
            event(stream, Map.of("type", "response.output_item.done", "output_index", i, "item", item));
            output.add(item);
        }
        var message = JSON.createObjectNode().put("type", "message").put("id", "msg_test")
                .put("role", "assistant").put("phase", "final_answer");
        var content = message.putArray("content");
        event(stream, Map.of("type", "response.output_item.added", "output_index", calls.length, "item", message));
        event(stream, Map.of("type", "response.output_text.delta", "item_id", "msg_test",
                "output_index", calls.length, "content_index", 0, "delta", attempt.answer()));
        var text = content.addObject().put("type", "output_text").put("text", attempt.answer());
        if (attempt.citation() != null) {
            // 0.180.0 preserves this array in rawResponseItem/completed only when it is
            // present on output_item.done. The ordinary agentMessage carries just the text.
            message.put("status", "completed");
            text.putArray("annotations").addObject().put("type", "url_citation").put("url", attempt.citation())
                    .put("title", "Synthetic reference").put("start_index", 0).put("end_index", 10);
        }
        event(stream, Map.of("type", "response.output_item.done", "output_index", calls.length, "item", message));
        output.add(message);
        if (attempt.terminal()) {
            var usage = Map.of("input_tokens", 11, "input_tokens_details", Map.of("cached_tokens", 2),
                    "output_tokens", 7, "output_tokens_details", Map.of("reasoning_tokens", 3), "total_tokens", 18);
            event(stream, Map.of("type", "response.completed", "response", Map.of("id", "resp_test",
                    "status", "completed", "output", output, "usage", usage)));
        }
        return new Stream(stream.toString(), output);
    }

    private static void event(StringBuilder stream, Map<String, ?> data) throws IOException {
        stream.append("data: ").append(JSON.writeValueAsString(data)).append("\n\n");
    }
}
