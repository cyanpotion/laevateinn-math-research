package com.xenoamess.cyan_potion.laevateinn.inference;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class ResponseActivityTest {
    private static final String CREATED = """
            data: {"type":"response.created","response":{"id":"r1"}}

            """;
    private static final String TEXT_DONE = """
            data: {"type":"response.output_text.done","text":"公开"}

            """;
    private static final String COMPLETED = """
            data: {"type":"response.completed","response":{"id":"r1","status":"completed","output":[
            data: {"type":"web_search_call","status":"completed"},
            data: {"type":"reasoning","encrypted_content":"secret"},
            data: {"type":"message","role":"assistant","status":"completed","phase":"commentary",
            data: "content":[{"type":"output_text","text":"aside"}]},
            data: {"type":"message","role":"assistant","status":"completed","phase":"final_answer",
            data: "content":[{"type":"output_text","text":"公开"}]}]}}

            data: [DONE]

            """;
    private static final String TERMINAL = COMPLETED.substring(0, COMPLETED.indexOf("data: [DONE]"));

    private final AtomicInteger requests = new AtomicInteger();
    private final List<String> posted = new CopyOnWriteArrayList<>();
    private final CountDownLatch release = new CountDownLatch(1);
    private final List<Phase> phases = new ArrayList<>();
    private final List<String> previews = new ArrayList<>();
    private final List<String> progress = new ArrayList<>();
    private final List<String> chatEvents = new ArrayList<>();
    private HttpServer server;

    private final ResponseActivity listener = new ResponseActivity() {
        private final Thread caller = Thread.currentThread();

        @Override public void activity(Phase phase) {
            assertSame(caller, Thread.currentThread());
            phases.add(phase);
            if (phase == RETRYING) release.countDown();
        }

        @Override public void accept(String value) {
            assertSame(caller, Thread.currentThread());
            assertEquals(GENERATING, phases.getLast());
            previews.add(value);
        }

        @Override public void searchQuery(String text) { progress.add("query " + text); }
        @Override public void chatActivity(String action, String detail) { chatEvents.add(action + " " + detail); }
        @Override public void drawCommentary(String text) { progress.add("note " + text); }
        @Override public void drawSummary(String text) {
            assertSame(caller, Thread.currentThread());
            progress.add("summary " + text);
            release.countDown();
        }
        @Override public void openedPage(String url) {
            progress.add("page " + url);
            release.countDown();
        }
    };

    @FunctionalInterface
    private interface Reply {
        void send(OutputStream body) throws IOException, InterruptedException;
    }

    private URI open(Reply reply) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Thread::startVirtualThread);
        server.createContext("/v1/responses", exchange -> {
            requests.incrementAndGet();
            try (exchange) {
                posted.add(new String(exchange.getRequestBody().readAllBytes(), UTF_8));
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, 0);
                reply.send(exchange.getResponseBody());
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/");
    }

    @AfterEach void close() {
        release.countDown();
        if (server != null) server.stop(0);
    }

    private String send(String events) throws Exception {
        try (var client = new ResponsesClient(open(body -> body.write(events.getBytes(UTF_8))))) {
            return client.respondWithSearch("fixture", "chosen", "high", "rules", "question", listener).text();
        }
    }

    @Test void onlyPublicDeltasAreShownWhilePrivateEventsReportLiveness() throws Exception {
        String events = """
                : private heartbeat

                data: {"type":"response.reasoning_text.delta","delta":"hidden"}

                data: {"type":"response.web_search_call.in_progress","item_id":"s1"}

                data: {"type":"response.web_search_call.searching","item_id":"s1","query":"private"}

                data: {"type":"response.web_search_call.completed","item_id":"s1"}

                data: {"type":"response.output_text.delta","delta":"公"}

                data: {"type":"response.output_text.delta","delta":"开"}

                """;
        assertEquals("公开", send(CREATED + events + TEXT_DONE + COMPLETED));
        assertEquals(List.of(CONNECTING, CONNECTED, ACCEPTED, HEARTBEAT, HEARTBEAT, SEARCHING,
                HEARTBEAT, SEARCHED, GENERATING, GENERATING, Phase.COMPLETED), phases);
        assertEquals(List.of("公", "开"), previews);
        assertEquals(1, requests.get());
    }

    @Test void completedAlonePreviewsOnlyTheValidatedFinalAnswer() throws Exception {
        assertEquals("公开", send(COMPLETED));
        assertEquals(List.of(CONNECTING, CONNECTED, ACCEPTED, SEARCHED, GENERATING, Phase.COMPLETED), phases);
        assertEquals(List.of("公开"), previews);
        assertTrue(progress.isEmpty());
    }

    @Test void drawPublishesCompletedActionsAndCommentaryBeforeTheAnswerWithoutRepeatingSnapshots() throws Exception {
        String search = """
                {"id":"ws_1","type":"web_search_call","status":"completed","action":{"type":"search",
                "query":"图论","queries":["图论","树的直径","a@example.test",42],
                "sources":[{"type":"url","url":"https://example.test/hit"}]}}""".replace("\n", "");
        String page = """
                {"id":"ws_2","type":"web_search_call","status":"completed",
                "action":{"type":"open_page","url":"https://EXAMPLE.test/paper#section"}}""".replace("\n", "");
        String comment = """
                {"id":"m","type":"message","role":"assistant","status":"completed","phase":"commentary",
                "content":[{"type":"output_text","text":"核对"},{"type":"output_text","text":"出处"}]}""".replace("\n", "");
        String stream = CREATED + """
                data: {"type":"response.web_search_call.searching","item_id":"ws_1","query":"unconfirmed"}

                data: {"type":"response.output_item.done","output_index":0,"item":%s}

                data: {"type":"response.output_item.added","output_index":1,"item":{"id":"m","type":"message","role":"assistant","phase":"commentary"}}

                data: {"type":"response.output_text.delta","output_index":1,"item_id":"m","delta":"核对"}

                data: {"type":"response.output_item.done","output_index":1,"item":%s}

                data: {"type":"response.output_item.done","output_index":2,"item":%s}

                """.formatted(search, comment, page);
        String terminal = COMPLETED.replace("{\"type\":\"web_search_call\",\"status\":\"completed\"}",
                String.join(",", search, comment, page));
        var base = open(body -> {
            body.write(stream.getBytes(UTF_8));
            body.flush();
            // Do not send the final snapshot until the live page event has reached the caller.
            if (release.await(3, TimeUnit.SECONDS)) body.write(terminal.getBytes(UTF_8));
        });
        try (var client = new ResponsesClient(base)) {
            var result = client.respondDraw("fixture", "chosen", "high", "rules", "question", listener, null);
            assertEquals("公开", result.text());
            assertEquals(List.of("https://example.test/paper"), result.opened());
            assertEquals(List.of("https://example.test/hit"), result.references());
        }
        assertEquals(List.of("query 图论", "query 树的直径", "note 核对出处", "page https://example.test/paper",
                "note aside"), progress);
        assertEquals(List.of("公开"), previews);
        assertEquals(1, requests.get());
    }

    @Test void separateDrawItemsKeepIdenticalPublicWordsAndOnlyTheirOwnSnapshotIsSkipped() throws Exception {
        String search = """
                {"type":"web_search_call","status":"completed","action":{"type":"search",
                "query":"χ(G)  ≤  3","queries":["χ(G)  ≤  3"]}}""".replace("\n", "");
        String comment = """
                {"type":"message","role":"assistant","status":"completed","phase":"commentary","content":[
                {"type":"output_text","text":"核对  地址\\nhttps://example.test/paper?q=hidden，api_"},
                {"type":"output_text","text":"key=fixture，继续。"}]}""".replace("\n", "");
        String named = comment.replaceFirst("\\{", "{\"id\":\"c\",");
        String stream = CREATED + """
                data: {"type":"response.output_item.done","output_index":0,"item":%s}

                data: {"type":"response.output_item.done","item":%s}

                data: {"type":"response.output_item.done","output_index":2,"item":%s}

                data: {"type":"response.output_item.done","output_index":3,"item":%s}

                """.formatted(search, named, search, comment);
        String terminal = COMPLETED.replace("{\"type\":\"web_search_call\",\"status\":\"completed\"}",
                String.join(",", search, named, search, comment));
        try (var client = new ResponsesClient(open(body -> body.write((stream + terminal).getBytes(UTF_8))))) {
            assertEquals("公开", client.respondDraw("fixture", "chosen", "high", "rules", "question", listener, null).text());
        }
        String note = "note 核对  地址\nhttps://example.test/paper，（内容已隐藏），继续。";
        assertEquals(List.of("query χ(G)  ≤  3", note, "query χ(G)  ≤  3", note, "note aside"), progress);
        assertEquals(List.of("公开"), previews);
        assertEquals(1, requests.get());
    }

    private static final String REASONING = """
            data: {"type":"response.output_item.added","output_index":1,"item":{"type":"reasoning","id":"rs","status":"in_progress","summary":[]}}

            """;

    @Test void drawShowsEachPublicSummaryPartOnceWithoutMixingItIntoAnswersOrSearchEvidence() throws Exception {
        String item = """
                {"id":"rs","type":"reasoning","encrypted_content":"opaque","content":[{"type":"reasoning_text","text":"hidden"}],
                "summary":[{"type":"summary_text","text":"核对  χ(G)\\n出处"},{"type":"summary_text","text":"核对  χ(G)\\n出处"}]}
                """.replace("\n", "");
        String stream = CREATED + REASONING + """
                data: {"type":"response.reasoning_summary_part.added","item_id":"rs","output_index":1,"summary_index":0,"part":{"type":"summary_text","text":""}}

                data: {"type":"response.reasoning_summary_text.delta","item_id":"rs","output_index":1,"summary_index":0,"delta":"核对  χ(G)"}

                data: {"type":"response.reasoning_summary_text.done","item_id":"rs","output_index":1,"summary_index":0,"text":"核对  χ(G)\\n出处"}

                """;
        String rest = """
                data: {"type":"response.reasoning_summary_part.done","item_id":"rs","output_index":1,"summary_index":0,"part":{"type":"summary_text","text":"核对  χ(G)\\n出处"}}

                data: {"type":"response.reasoning_summary_part.done","item_id":"rs","output_index":1,"summary_index":1,"part":{"type":"summary_text","text":"核对  χ(G)\\n出处"}}

                data: {"type":"response.output_item.done","output_index":1,"item":%s}

                """.formatted(item) + COMPLETED.replace("{\"type\":\"reasoning\",\"encrypted_content\":\"secret\"}", item);
        var base = open(body -> {
            body.write(stream.getBytes(UTF_8));
            body.flush();
            if (release.await(3, TimeUnit.SECONDS)) body.write(rest.getBytes(UTF_8));
        });
        try (var client = new ResponsesClient(base)) {
            var result = client.respondDraw("fixture", "chosen", "high", "rules", "question", listener, null);
            assertEquals("公开", result.text());
            assertTrue(result.opened().isEmpty());
            assertTrue(result.references().isEmpty());
        }
        assertEquals(List.of("summary 核对  χ(G)\n出处", "summary 核对  χ(G)\n出处", "note aside"), progress);
        assertEquals("auto", ResponseTransport.JSON.readTree(posted.getFirst()).at("/reasoning/summary").textValue());
        assertEquals(List.of("公开"), previews);
        assertEquals(1, requests.get());
    }

    @Test void drawSummariesCanFinishWithJustDeltasOrOnlyATerminalArray() throws Exception {
        String longText = "完整  𝔽".repeat(4097);
        String events = CREATED + REASONING + """
                data: {"type":"response.reasoning_summary_text.delta","item_id":"rs","output_index":1,"summary_index":0,"delta":"进度 api_"}

                data: {"type":"response.reasoning_summary_text.delta","item_id":"rs","output_index":1,"summary_index":0,"delta":"key=fixture，继续"}

                data: {"type":"response.output_item.done","output_index":1,"item":{"type":"reasoning","id":"rs","summary":[]}}

                """ + COMPLETED.replace("{\"type\":\"reasoning\",\"encrypted_content\":\"secret\"}", """
                {"type":"reasoning","id":"rs","summary":[]},
                {"type":"reasoning","id":"other","summary":[{"type":"summary_text","text":"%s"}]}
                """.formatted(longText).replace("\n", ""));
        try (var client = new ResponsesClient(open(body -> body.write(events.getBytes(UTF_8))))) {
            assertEquals("公开", client.respondDraw("fixture", "chosen", "high", "rules", "question", listener, null).text());
        }
        assertEquals(List.of("summary 进度 （内容已隐藏），继续", "summary " + longText, "note aside"), progress);
        assertEquals(List.of("公开"), previews);
    }

    @Test void chatShowsOnlyPublicSummaryPartsAndConfirmedCommentsOutsideItsAnswer() throws Exception {
        String events = CREATED + REASONING + """
                data: {"type":"response.reasoning_summary_text.done","item_id":"rs","output_index":1,"summary_index":0,"text":"summary for display"}

                """ + COMPLETED.replace("\"encrypted_content\":\"secret\"",
                "\"id\":\"rs\",\"summary\":[{\"type\":\"summary_text\",\"text\":\"summary for display\"}]");
        try (var client = new ResponsesClient(open(body -> body.write(events.getBytes(UTF_8))))) {
            assertEquals("公开", client.respondChat("fixture", "chosen", "high", "rules", List.of(), "question",
                    listener, null).text());
        }
        assertTrue(ResponseTransport.JSON.readTree(posted.getFirst()).at("/reasoning/summary").isMissingNode());
        assertTrue(progress.isEmpty());
        assertEquals(List.of("公开摘要 summary for display", "进度说明 aside"), chatEvents);
        assertEquals(List.of("公开"), previews);
    }

    @Test void drawSharesTheCompletedPartialAnswerBeforeTheTerminalSnapshotAndOnlyOnce() throws Exception {
        String note = """
                {"type":"message","role":"assistant","id":"p","status":"completed","phase":"partial_answer",
                "content":[{"type":"output_text","text":"先查树。\\n再查路径。api_"},{"type":"output_text","text":"key=fixture。"}]}
                """.replace("\n", "");
        String stream = CREATED + """
                data: {"type":"response.output_item.added","output_index":0,"item":{"id":"p","type":"message","role":"assistant","phase":"partial_answer"}}

                data: {"type":"response.output_text.delta","output_index":0,"item_id":"p","delta":"不要展示这个片段"}

                data: {"type":"response.output_item.done","output_index":0,"item":%s}

                """.formatted(note);
        String end = COMPLETED.replace("\"output\":[", "\"output\":[" + note + ",");
        var early = new AtomicInteger();
        var observer = new ResponseActivity() {
            @Override public void activity(Phase phase) { }
            @Override public void accept(String text) { previews.add(text); }
            @Override public void drawCommentary(String text) { progress.add(text); release.countDown(); }
            @Override public void chatActivity(String action, String detail) { fail(action); }
        };
        try (var client = new ResponsesClient(open(body -> {
            body.write(stream.getBytes(UTF_8));
            body.flush();
            if (release.await(3, TimeUnit.SECONDS)) early.incrementAndGet();
            body.write(end.getBytes(UTF_8));
        }))) {
            assertEquals("公开", client.respondDraw("fixture", "chosen", "high", "rules", "question", observer, null).text());
        }
        assertEquals(1, early.get());
        assertEquals(List.of("先查树。\n再查路径。（内容已隐藏）。", "aside"), progress);
        assertEquals(List.of("公开"), previews);
        assertEquals(1, requests.get());
    }

    @Test void structuredAndWithheldItemsAreNeverProgressEvenWhenTheyClaimAPublicPhase() throws Exception {
        String events = CREATED + """
                data: {"type":"response.output_item.done","output_index":5,"item":{"type":"message","role":"assistant","status":"completed","phase":"partial_answer","moderation":{"display":{"mode":"hide"}},"content":[{"type":"output_text","text":"hidden"}]}}

                data: {"type":"response.output_item.done","output_index":6,"item":{"type":"message","role":"assistant","status":"completed","phase":"commentary","content":[{"type":"output_text","text":"proposal {\\\"draft\\\":\\\"omitted\\\"}"}]}}

                data: {"type":"response.output_item.done","output_index":7,"item":{"type":"message","role":"assistant","status":"completed","phase":"partial_answer","content":[{"type":"output_text","text":"\\\"draft\\\":\\\"omitted\\\""}]}}

                """ + COMPLETED;
        assertEquals("公开", send(events));
        assertEquals(List.of("进度说明 aside"), chatEvents);
        assertEquals(List.of("公开"), previews);
    }

    @Test void anExplicitStartCanLabelAMatchingCompletedItemButNeverItsDraftOrAnotherItem() throws Exception {
        String events = CREATED + """
                data: {"type":"response.output_item.added","output_index":6,"item":{"id":"a","type":"message","role":"assistant","phase":"partial_answer"}}

                data: {"type":"response.output_text.delta","item_id":"a","delta":"unfinished"}

                data: {"type":"response.output_item.done","item":{"id":"a","type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"整项。"}]}}

                data: {"type":"response.output_item.added","output_index":7,"item":{"id":"b","type":"message","role":"assistant","phase":"commentary"}}

                data: {"type":"response.output_item.done","output_index":7,"item":{"id":"b","type":"message","role":"assistant","status":"completed","phase":"final_answer","content":[{"type":"output_text","text":"private proposal"}]}}

                """ + COMPLETED;
        assertEquals("公开", send(events));
        assertEquals(List.of("进度说明 整项。", "进度说明 aside"), chatEvents);
        assertEquals(List.of("公开"), previews);
    }

    @Test void summariesRejectMissingOrBorrowedIdentitiesInvalidPartsAndHiddenFields() throws Exception {
        String events = CREATED + REASONING + """
                data: {"type":"response.reasoning_text.delta","output_index":1,"item_id":"rs","summary_index":0,"delta":"raw"}

                data: {"type":"response.reasoning_summary_text.done","output_index":1,"item_id":"foreign","summary_index":0,"text":"other id"}

                data: {"type":"response.reasoning_summary_text.done","output_index":2,"item_id":"rs","summary_index":0,"text":"other item"}

                data: {"type":"response.reasoning_summary_text.done","output_index":1,"item_id":"rs","summary_index":4294967296,"text":"overflow"}

                data: {"type":"response.reasoning_summary_text.done","output_index":1,"item_id":"rs","text":"missing index"}

                data: {"type":"response.reasoning_summary_part.added","output_index":1,"item_id":"rs","summary_index":0,"part":{"type":"reasoning_text","text":"private"}}

                data: {"type":"response.reasoning_summary_text.done","output_index":1,"item_id":"rs","summary_index":0,"text":"wrong part"}

                data: {"type":"response.reasoning_summary_part.done","output_index":1,"item_id":"rs","summary_index":1,"part":{"type":"summary_text","status":"failed","text":"failed part"}}

                data: {"type":"response.reasoning_summary_text.done","output_index":1,"item_id":"rs","summary_index":2,"text":"    "}

                data: {"type":"response.output_item.done","output_index":1,"item":{"id":"rs","type":"reasoning","encrypted_content":"secret","content":[{"type":"summary_text","text":"wrong field"}],"summary":[{"type":"reasoning_text","text":"private"},{"type":"summary_text","text":42},{"type":"summary_text","text":"confirmed"}]}}

                data: {"type":"response.output_item.done","output_index":3,"item":{"id":"rs","type":"reasoning","summary":[{"type":"summary_text","text":"wrong index"}]}}

                """ + COMPLETED.replace("\"encrypted_content\":\"secret\"",
                "\"id\":\"foreign\",\"summary\":[{\"type\":\"summary_text\",\"text\":\"terminal id mismatch\"}]");
        try (var client = new ResponsesClient(open(body -> body.write(events.getBytes(UTF_8))))) {
            assertEquals("公开", client.respondDraw("fixture", "chosen", "high", "rules", "question", listener, null).text());
        }
        assertEquals(List.of("summary confirmed", "note aside"), progress);
        assertEquals(List.of("公开"), previews);
    }

    @Test void displayedSummaryNeverSuppliesAReconnectDraft() throws Exception {
        String interrupted = CREATED + REASONING + """
                data: {"type":"response.reasoning_summary_text.done","item_id":"rs","output_index":1,"summary_index":0,"text":"summary before disconnect"}

                """;
        var base = open(body -> body.write((requests.get() == 1 ? interrupted : TERMINAL).getBytes(UTF_8)));
        try (var transport = new ResponseTransport(base, null, Duration.ofSeconds(3), Duration.ZERO)) {
            var stream = new ResponseTransport.Stream(listener, ignored -> { }, false, true, ResponseBounds.Capacity.HEAP);
            var request = ResponseTransport.JSON.createObjectNode();
            request.putArray("input").addObject().put("role", "user").put("content", "question");
            transport.respond("fixture", request, stream, null);
            assertEquals(List.of(request.toString(), request.toString()), posted);
        }
        assertEquals(List.of("summary summary before disconnect"), progress);
        assertTrue(previews.isEmpty());
    }

    @Test void privateItemsAndUnverifiedActionsCannotSupplyDrawProgress() throws Exception {
        String events = CREATED + """
                data: {"type":"response.reasoning_summary_text.delta","delta":"hidden summary"}

                data: {"type":"response.output_item.done","output_index":0,"item":{"id":"r","type":"reasoning","encrypted_content":"opaque","content":[{"type":"summary_text","text":"hidden"}],"summary":[{"type":"reasoning_text","text":"hidden"}]}}

                data: {"type":"response.output_item.done","output_index":1,"item":{"id":"r","type":"message","role":"assistant","phase":"commentary","status":"completed","content":[{"type":"output_text","text":"borrowed id"}]}}

                data: {"type":"response.output_item.done","output_index":2,"item":{"type":"message","role":"user","phase":"commentary","status":"completed","content":[{"type":"output_text","text":"prompt"}]}}

                data: {"type":"response.output_item.done","output_index":3,"item":{"type":"web_search_call","status":"completed","action":{"type":"search","status":"failed","query":"failed search"}}}

                data: {"type":"response.output_item.done","output_index":4,"item":{"type":"web_search_call","status":"completed","action":{"type":"open_page","url":"http://127.0.0.1/test"}}}

                data: {"type":"response.output_item.done","output_index":5,"item":{"type":"web_search_call","status":"completed","action":{"type":"find_in_page","url":"https://example.test/reference"}}}

                data: {"type":"response.output_item.done","output_index":6,"item":{"type":"message","role":"assistant","phase":"commentary","status":"completed","content":[{"type":"output_text","text":"api_"},{"type":"output_text","text":"key=fixture"}]}}

                data: {"type":"response.output_item.done","output_index":7,"item":{"type":"web_search_call","status":"completed","action":{"type":"open_page","url":"https://example.test/paper?id=42"}}}

                """;
        String end = COMPLETED.replace("\"commentary\"", "\"partial_answer\"");
        try (var client = new ResponsesClient(open(body -> body.write((events + end).getBytes(UTF_8))))) {
            assertEquals("公开", client.respondDraw("fixture", "chosen", "high", "rules", "question", listener, null).text());
        }
        assertTrue(progress.isEmpty());
        assertEquals(List.of("公开"), previews);
        assertEquals(1, requests.get());
    }

    @Test void textDoneWithoutDeltaShowsOnceEvenWhenTheTerminalAnswerIsIdentical() throws Exception {
        assertEquals("公开", send(TEXT_DONE + COMPLETED));
        assertEquals(List.of("公开"), previews);
        assertEquals(Phase.COMPLETED, phases.getLast());
    }

    @Test void aPartWithOnlyDoneStillAppearsAfterAnEarlierPartWithDeltas() throws Exception {
        String events = """
                data: {"type":"response.output_text.delta","output_index":3,"content_index":0,"delta":"公"}

                data: {"type":"response.output_text.done","output_index":3,"content_index":0,"text":"公"}

                data: {"type":"response.output_text.done","output_index":3,"content_index":1,"text":"开"}

                """;
        assertEquals("公开", send(events + COMPLETED));
        assertEquals(List.of("公", "开"), previews);
    }

    @Test void aPreviewFromDoneDoesNotAuthorizeAnUnfinishedResponse() {
        assertEquals("missing_completion", assertThrows(Failure.class, () -> send(TEXT_DONE + "data: [DONE]\n\n")).code());
        assertEquals(List.of("公开"), previews);
        assertFalse(phases.contains(Phase.COMPLETED));
        assertEquals(1, requests.get());
    }

    @Test void failedFinalValidationNeverCreatesATerminalPreviewOrSuccessPhase() {
        String invalid = COMPLETED.replace("\"role\":\"assistant\"", "\"role\":\"user\"");
        assertThrows(Failure.class, () -> send(invalid));
        assertTrue(previews.isEmpty());
        assertFalse(phases.contains(Phase.COMPLETED));
        assertEquals(1, requests.get());
    }

    @Test void cancellingFromAFallbackPreviewPreventsCompletion() throws Exception {
        try (var client = new ResponsesClient(open(body -> body.write(COMPLETED.getBytes(UTF_8))))) {
            var stop = new ResponseActivity() {
                @Override public void accept(String value) { client.close(); }
                @Override public void activity(Phase phase) { phases.add(phase); }
            };
            assertThrows(Failure.class, () -> client.respondWithSearch(
                    "fixture", "chosen", "high", "rules", "question", stop));
            assertTrue(phases.contains(GENERATING));
            assertFalse(phases.contains(Phase.COMPLETED));
            assertEquals(1, requests.get());
        }
    }

    private void post(URI base, Duration idle, Consumer<String> consumer) throws Exception {
        try (var transport = new ResponseTransport(base, null, idle, Duration.ZERO)) {
            var stream = new ResponseTransport.Stream(consumer, ignored -> { });
            var request = ResponseTransport.JSON.createObjectNode();
            request.putArray("input").addObject().put("role", "user").put("content", "question");
            var response = transport.respond("fixture", request, stream, null);
            assertEquals("r1", response.path("id").textValue());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void commentsAndEventsWithoutDataCannotHoldARequestOpen(boolean admitted) throws Exception {
        var base = open(body -> {
            if (requests.get() > 1) {
                body.write(TERMINAL.getBytes(UTF_8));
                return;
            }
            if (admitted) body.write(CREATED.getBytes(UTF_8));
            for (int i = 0; i < 25; i++) {
                body.write(": keepalive\n\nevent: ping\n\n".getBytes(UTF_8));
                body.flush();
                if (release.await(80, TimeUnit.MILLISECONDS)) break;
            }
        });
        post(base, Duration.ofMillis(600), listener);
        assertTrue(phases.contains(STALLED));
        var firstAttempt = phases.subList(0, phases.indexOf(STALLED));
        assertEquals(admitted, firstAttempt.contains(ACCEPTED));
        assertTrue(firstAttempt.contains(HEARTBEAT));
        assertEquals(List.of(STALLED, RETRYING, CONNECTING, CONNECTED, ACCEPTED),
                phases.subList(phases.indexOf(STALLED), phases.size()));
        assertTrue(previews.isEmpty());
        assertEquals(2, requests.get());
    }

    @Test void keepalivesAfterTheTerminalFrameAreNotConsumed() throws Exception {
        var base = open(body -> {
            body.write(TERMINAL.getBytes(UTF_8));
            for (int i = 0; i < 20; i++) {
                body.write(": keepalive\n\n".getBytes(UTF_8));
                body.flush();
                if (release.await(80, TimeUnit.MILLISECONDS)) break;
            }
        });
        post(base, Duration.ofMillis(500), listener);
        assertEquals(List.of(CONNECTING, CONNECTED, ACCEPTED), phases);
        assertTrue(previews.isEmpty());
        assertEquals(1, requests.get());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void continuingSearchOrReasoningKeepsTheRequestAliveWithoutExposingPayloads(boolean search) throws Exception {
        String event = search
                ? "data: {\"type\":\"response.web_search_call.searching\",\"item_id\":\"s1\"}\n\n"
                : "data: {\"type\":\"response.reasoning_text.delta\",\"delta\":\"private\"}\n\n";
        var base = open(body -> {
            body.write(CREATED.getBytes(UTF_8));
            for (int i = 0; i < 10; i++) {
                body.write(event.getBytes(UTF_8));
                body.flush();
                Thread.sleep(150);
            }
            body.write(COMPLETED.getBytes(UTF_8));
        });
        post(base, Duration.ofMillis(600), listener);
        assertEquals(search, phases.contains(SEARCHING));
        assertTrue(phases.contains(HEARTBEAT));
        assertFalse(phases.contains(STALLED));
        assertTrue(previews.isEmpty());
        assertEquals(1, requests.get());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void silenceAfterHeadersRetriesOnlyBeforeACompleteFrame(boolean completed) throws Exception {
        var base = open(body -> {
            if (completed || requests.get() > 1) body.write(TERMINAL.getBytes(UTF_8));
            body.flush();
            release.await(8, TimeUnit.SECONDS);
        });
        post(base, Duration.ofMillis(450), listener);
        assertEquals(completed ? List.of(CONNECTING, CONNECTED, ACCEPTED)
                : List.of(CONNECTING, CONNECTED, STALLED, RETRYING, CONNECTING, CONNECTED, ACCEPTED), phases);
        assertTrue(previews.isEmpty());
        assertEquals(completed ? 1 : 2, requests.get());
    }

    @Test void aSlowUnfinishedFirstLineCannotRenewTheEventDeadline() throws Exception {
        var base = open(body -> {
            if (requests.get() > 1) {
                body.write(TERMINAL.getBytes(UTF_8));
                return;
            }
            body.write(':');
            for (int i = 0; i < 6; i++) {
                body.write(' ');
                body.flush();
                if (release.await(200, TimeUnit.MILLISECONDS)) return;
            }
            body.write(("\n\n" + COMPLETED).getBytes(UTF_8));
        });
        post(base, Duration.ofMillis(600), listener);
        assertEquals(List.of(CONNECTING, CONNECTED, STALLED, RETRYING, CONNECTING, CONNECTED, ACCEPTED), phases);
        assertTrue(previews.isEmpty());
        assertEquals(2, requests.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ping", "keepalive", "future_event"})
    void completeDataFramesRenewTheWaitWithoutImplyingAcceptance(String type) throws Exception {
        var base = open(body -> {
            for (int i = 0; i < 6; i++) {
                body.write(("data: {\"type\":\"" + type + "\"}\n\n").getBytes(UTF_8));
                body.flush();
                Thread.sleep(150);
            }
            body.write(TERMINAL.getBytes(UTF_8));
        });
        post(base, Duration.ofMillis(550), listener);
        assertEquals(List.of(CONNECTING, CONNECTED, HEARTBEAT, HEARTBEAT, HEARTBEAT,
                HEARTBEAT, HEARTBEAT, HEARTBEAT, ACCEPTED), phases);
        assertTrue(previews.isEmpty());
        assertEquals(1, requests.get());
    }

    @Test void timeSpentDeliveringAPreviewDoesNotConsumeTheNextEventWait() throws Exception {
        var base = open(body -> body.write((TEXT_DONE + TERMINAL).getBytes(UTF_8)));
        var slow = new ResponseActivity() {
            @Override public void accept(String text) {
                previews.add(text);
                try {
                    Thread.sleep(750);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    fail(interrupted);
                }
            }
            @Override public void activity(Phase phase) { phases.add(phase); }
        };
        post(base, Duration.ofMillis(450), slow);
        assertEquals(List.of("公开"), previews);
        assertFalse(phases.contains(STALLED));
        assertEquals(1, requests.get());
    }

    @Test void ordinaryPreviewConsumersRecoverFromStallsToo() throws Exception {
        var base = open(body -> {
            body.flush();
            if (requests.get() == 1) {
                release.await(8, TimeUnit.SECONDS);
                return;
            }
            body.write(TERMINAL.getBytes(UTF_8));
        });
        post(base, Duration.ofMillis(450), previews::add);
        assertTrue(previews.isEmpty());
        assertEquals(2, requests.get());
    }
}
