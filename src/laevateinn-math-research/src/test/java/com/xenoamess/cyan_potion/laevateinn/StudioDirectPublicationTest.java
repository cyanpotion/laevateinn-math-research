package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Feature.RESEARCH;
import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode.CODEX;
import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode.DIRECT;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Only the model has a loopback endpoint. No portal, uploader or credential store participates. */
@Timeout(45)
final class StudioDirectPublicationTest {
    private static final String RULES = "Check the public abstract.";
    private static final String REQUEST = "Which version is ready?";
    private static final String REPLY = "{\"reply\":\"Check the abstract.\"}";
    private record Post(String auth, String id, JsonNode body) { }

    @TempDir Path home;
    private final List<Post> posts = new CopyOnWriteArrayList<>();
    private final ConcurrentLinkedQueue<String> replies = new ConcurrentLinkedQueue<>();
    private HttpServer server;
    private ResearchSession room;
    private UUID owner;

    @BeforeEach void open() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                posts.add(new Post(headers.getFirst("Authorization"), headers.getFirst("X-Client-Request-Id"),
                        JSON.readTree(exchange.getRequestBody())));
                var payload = replies.poll();
                if (payload == null) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                var bytes = payload.getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        owner = advisor.addAccount("Private alias");
        advisor.login(owner);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("chosen", "Test", List.of("high"))));
        advisor.select("chosen", "high");
    }

    @AfterEach void close() {
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private String openPaper(Notebook.Harness harness) throws IOException {
        var book = room.notebook;
        var topic = book.topics().add("Trees", "Edges in a tree?");
        var id = book.startReviewed(topic, "stable", 10, harness).id();
        book.store().saveDraft(id, "private-source", PaperPdf.draft("Trees", "private-body"));
        for (String button : List.of("library", "book_0", "research_record"))
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", button)).path("ok").asBoolean());
        assertEquals(id, room.paper.id());
        return id;
    }

    private static String complete(JsonNode item) {
        var event = JSON.createObjectNode().put("type", "response.completed");
        event.putObject("response").put("status", "completed").putArray("output").add(item);
        return "data: " + event + "\n\n";
    }

    private static String reply(String answer) {
        var item = JSON.createObjectNode().put("type", "message").put("role", "assistant").put("status", "completed");
        item.putArray("content").addObject().put("type", "output_text").put("text", answer);
        return complete(item);
    }

    private void checkPost(Post post, String body) {
        assertEquals("Bearer synthetic-" + owner, post.auth());
        assertNotNull(UUID.fromString(post.id()));
        var request = post.body();
        StudioDialogueTest.assertInteractiveTools(request, false, false);
        assertFalse(request.has("previous_response_id") || request.path("store").asBoolean(true));
        assertEquals("chosen", request.path("model").textValue());
        assertEquals("high", request.at("/reasoning/effort").textValue());
        assertEquals(body, request.at("/input/0/content").textValue());
        for (String omitted : List.of("Private alias", "private-source", "private-body", owner.toString(),
                home.getFileName().toString())) assertFalse(request.toString().contains(omitted), omitted);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void aBoundDirectPaperSendsOnlyTheReviewedExchangeAndLeavesTheWebsiteUntouched(boolean preprint)
            throws Exception {
        String id = openPaper(Notebook.Harness.DIRECT);
        assertEquals(CODEX, room.execution.mode(RESEARCH));
        if (preprint) {
            room.screen = ResearchSession.Screen.REPORT;
            room.preprint = new StudioPreprintDesk(room);
            assertTrue(room.preprintOpen());
        }
        var model = StudioSubmissionModel.prepare(room);
        assertTrue(model.direct());
        assertTrue(model.label().contains("Responses 直连"));
        replies.add(reply(REPLY));
        String payload;
        if (preprint) {
            var before = PreprintDesk.template(room.notebook, id, 1, home, room.profile);
            var thread = new StudioPreprintThread(room);
            var prompt = thread.preview(REQUEST);
            payload = prompt.body();
            thread.answer(prompt, payload, model::send, ignored -> {});
            assertEquals(REPLY, thread.history().entries().getLast().text());
            assertNull(thread.draft());
            assertEquals(before, PreprintDesk.template(room.notebook, id, 1, home, room.profile));
        } else {
            var thread = new StudioSubmissionThread(home, room.profile, room.notebook, id, 1);
            var prompt = thread.preview(REQUEST, null);
            payload = prompt.body();
            thread.answer(prompt, payload, model::send, ignored -> {});
            assertEquals(REPLY, thread.history().entries().getLast().text());
            assertNull(thread.plan());
        }
        assertFalse(model.canSteer());
        assertThrows(IOException.class, () -> model.steer("Do not send."));
        assertThrows(IOException.class, () -> model.send(RULES, REQUEST, ignored -> {}));
        assertEquals(1, posts.size());
        checkPost(posts.getFirst(), payload);
        assertEquals(1, posts.getFirst().body().path("input").size());
        assertTrue(room.chat.dialogue.turns().isEmpty());
        assertEquals(Notebook.Harness.DIRECT, room.notebook.harness(id).orElseThrow());
    }

    @Test void thePaperBindingOverridesTheDefaultInBothDirections() throws Exception {
        room.execution.save(RESEARCH, DIRECT);
        openPaper(Notebook.Harness.CODEX);
        var model = StudioSubmissionModel.prepare(room);
        assertFalse(model.direct());
        assertThrows(IOException.class, () -> model.send(RULES, REQUEST, ignored -> {}));
        assertTrue(posts.isEmpty());
    }

    @Test void changingThePreferenceAndChangingBackInvalidatesThePreview() throws Exception {
        room.execution.save(RESEARCH, DIRECT);
        var model = StudioSubmissionModel.prepare(room);
        room.execution.save(RESEARCH, CODEX);
        room.execution.save(RESEARCH, DIRECT);
        assertThrows(IOException.class, () -> model.send(RULES, REQUEST, ignored -> {}));
        assertTrue(posts.isEmpty());
    }

    @Test void aQuestionHasItsOwnGrantAndReconnectReusesOnlyItsConfirmedAnswer() throws Exception {
        room.execution.save(RESEARCH, DIRECT);
        room.language.texts().setLanguage("en");
        var model = StudioSubmissionModel.prepare(room);
        assertEquals("Account “Private alias” · chosen · high · Responses direct", model.label());
        replies.add(complete(JSON.createObjectNode().put("type", "function_call").put("namespace", "message_user")
                .put("name", "request_user_input").put("status", "completed").put("call_id", "only")
                .put("arguments", """
                        {"questions":[{"id":"version","header":"Version","question":"Which?",
                            "options":[{"label":"First","description":"Initial edition"}]}]}
                        """)));
        replies.add("data: {\"type\":\"response.output_text.delta\",\"delta\":\"Draft\"}\n\n");
        replies.add(reply(REPLY));
        var answer = new FutureTask<>(() -> model.send(RULES, REQUEST, ignored -> {}));
        var worker = Thread.startVirtualThread(answer);
        try {
            while (!answer.isDone() && room.questions.count() == 0) {
                room.tick();
                Thread.sleep(5);
            }
            assertEquals(1, room.questions.count());
            assertFalse(model.canSteer());
            room.questions.press(room, "questions_open");
            room.questions.type("password=private");
            room.questions.press(room, "questions_send");
            assertEquals(1, posts.size());
            room.questions.press(room, "questions_choice_0");
            room.questions.press(room, "questions_send");
            assertEquals(REPLY, answer.get(15, TimeUnit.SECONDS));
            assertEquals(3, posts.size());
            assertNotEquals(posts.getFirst().id(), posts.get(1).id());
            assertEquals(posts.get(1).id(), posts.getLast().id());
            for (Post post : posts) {
                checkPost(post, REQUEST);
                assertEquals(RULES, post.body().path("instructions").textValue());
                assertFalse(post.body().toString().contains("password"));
            }
            var output = posts.get(1).body().at("/input/2");
            assertEquals("function_call_output", output.path("type").textValue());
            assertEquals("only", output.path("call_id").textValue());
            assertEquals("First", JSON.readTree(output.path("output").textValue())
                    .at("/answers/version/answers/0").textValue());
            assertEquals(output, posts.getLast().body().at("/input/2"));
            assertEquals(1, posts.getLast().body().path("input").valueStream()
                    .filter(item -> "function_call_output".equals(item.path("type").asText())).count());
            assertTrue(room.chat.dialogue.turns().isEmpty());
        } finally {
            worker.interrupt();
            worker.join();
        }
    }

    @Test void anUntrustedToolCannotOpenWebOrLocalAccessAndCredentialsCannotEnterARetry() throws Exception {
        room.execution.save(RESEARCH, DIRECT);
        for (String frame : List.of(complete(JSON.createObjectNode().put("type", "function_call")
                        .put("name", "exec_command").put("namespace", "research_tools")
                        .put("call_id", "bad").put("status", "completed").put("arguments", "{}")),
                complete(JSON.createObjectNode().put("type", "web_search_call").put("status", "completed")),
                "data: {\"type\":\"response.output_text.delta\",\"delta\":\"password=private\"}\n\n")) {
            var model = StudioSubmissionModel.prepare(room);
            int count = posts.size();
            replies.add(frame);
            var preview = new StringBuilder();
            var failure = assertThrows(IOException.class, () -> model.send(RULES, REQUEST, preview::append));
            assertFalse(failure.getMessage().contains("private"));
            assertFalse(preview.toString().contains("private"));
            assertEquals(count + 1, posts.size());
        }
    }
}
