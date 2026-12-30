package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.LoopbackAdvisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.LoopbackAdvisor.Route;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest.runLocal;
import static com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest.stream;
import static com.xenoamess.cyan_potion.laevateinn.codex.CodexWebSearchProbeTest.chatResponse;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Two native processes, one synthetic account and the desktop controls, with only loopback Responses. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
@Timeout(90)
final class StudioCodexConcurrentChatTest {
    private static final Turn BOOK = new Turn("第二页有几个方块？", "第二页有两个方块。");
    private static final Turn PLAIN = new Turn("三角形有几条边？", "三角形有三条边。");
    private static final String NEXT_PAGE = """
            data: {"type":"response.created","response":{"id":"resp_pdf","status":"in_progress"}}

            data: {"type":"response.output_item.added","output_index":0,"item":{"type":"function_call",
            data: "namespace":"research_tools","name":"read_attachment","id":"fc_page","call_id":"call_page",
            data: "arguments":"","status":"in_progress"}}

            data: {"type":"response.output_item.done","output_index":0,"item":{"type":"function_call",
            data: "namespace":"research_tools","name":"read_attachment","id":"fc_page","call_id":"call_page",
            data: "arguments":"{\\"document\\":1,\\"pages\\":[2],\\"format\\":\\"image\\"}","status":"completed"}}

            data: {"type":"response.completed","response":{"id":"resp_pdf","status":"completed","output":[]}}

            """;
    @TempDir Path home;
    private final ConcurrentLinkedQueue<HttpExchange> bookPosts = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<HttpExchange> plainPosts = new ConcurrentLinkedQueue<>();
    private ResearchSession room;

    @Test void aBackgroundPdfToolCallAndTwoRepliesStayWithTheirOriginalChats() throws Exception {
        withTwoChats(this::exercise);
    }

    @Test void explainingANewTopicAfterAPdfStartsWithOnlyTheQuestion() throws Exception {
        withTwoChats((reader, plain) -> {
            var library = room.notebook;
            String question = "What is the shortest cycle in this graph?";
            library.start(library.topics().add("Cycles", question).id(), "stable");
            var file = figures();
            click("chat");
            var chat = room.chat;
            int previous = chat.dialogue.current();
            var files = chat.attachments();
            files.chooser = reply -> reply.complete(List.of(file), "");
            click("chat_attachments", "chat_files");
            await(() -> !files.busy());
            click("chat_attach_done");
            send(BOOK);
            click("approval_confirm");
            post(bookPosts, previous).respond(chatResponse(BOOK.answer(), null, null));
            await(() -> !chat.busy());
            assertEquals(List.of(BOOK), chat.dialogue.turns());
            room.chatText("上一份扫描件的草稿");
            click("chat_close", "library", "book_0");
            assertEquals("讲解这道题", StudioCanvas.chatLabel(room));
            click("chat");
            await(() -> !chat.attachments().busy());
            int topic = chat.dialogue.current();
            assertNotEquals(previous, topic);
            assertTrue(chat.blankDraft());
            assertTrue(chat.dialogue.turns().isEmpty());
            assertTrue(chat.dialogue.context().isEmpty());
            assertEquals(1, chat.attachments().count());
            assertEquals(StudioChatAttachments.Origin.TOPIC, chat.attachments().origin());
            assertEquals(question, chat.attachments().automatic().text(1));
            if (chat.dialogue.autoSearch()) click("chat_search");
            click("chat_example_0");
            String example = chat.input.text();
            assertTrue(example.contains("题面"));
            click("chat_send", "approval_confirm");
            var request = post(plainPosts, topic);
            String body = request.body().toString();
            assertTrue(request.question().at("/0/text").asText().endsWith(example));
            for (var excluded : List.of(BOOK.question(), BOOK.answer(), "上一份扫描件的草稿",
                    file.getFileName().toString(), "input_image")) assertFalse(body.contains(excluded), excluded);
            request.respond(chatResponse("先找最短的简单环。", null, null));
            await(() -> !chat.busy());
            assertEquals(1, chat.dialogue.turns().size());
            click("chat_close", "chat");
            await(() -> !chat.attachments().busy());
            assertNotEquals(topic, chat.dialogue.current());
            assertTrue(chat.dialogue.turns().isEmpty());
            select(previous);
            assertEquals(List.of(BOOK), chat.dialogue.turns());
            assertEquals("上一份扫描件的草稿", chat.input.text());
            assertSame(files, chat.attachments());
        });
    }

    @FunctionalInterface
    private interface Scenario {
        void run(CodexAppServer reader, CodexAppServer plain) throws Exception;
    }

    private void withTwoChats(Scenario scenario) throws Exception {
        var installed = SinglePaperSteeringJourneyTest.install(home);
        var profile = home.resolve("profile");
        var accounts = SyntheticAccounts.open(profile);
        var owner = accounts.add("合成账号");
        accounts.login(owner);
        accounts.select(owner);
        var token = accounts.accessToken(owner);
        runLocal(home.resolve("reader"), token, bookPosts::add, reader ->
                runLocal(home.resolve("plain"), token, plainPosts::add, plain -> {
                    var book = new LoopbackAdvisor();
                    var other = new LoopbackAdvisor();
                    var routes = new ConcurrentLinkedQueue<>(List.of(new Route(book, reader), new Route(other, plain)));
                    var advisor = LoopbackAdvisor.open(accounts, owner, installed,
                            new RuleLoader(home.resolve("math_research_public")), _ -> routes.remove());
                    try (var session = new ResearchSession(home, profile, false, advisor)) {
                        room = session;
                        room.accounts.refresh.close();
                        assertTrue(room.execution.codex(StudioExecution.Feature.CHAT));
                        scenario.run(reader, plain);
                        assertNotNull(book.requestId());
                        assertNotNull(other.requestId());
                        assertNotEquals(book.requestId(), other.requestId());
                    }
                }));
        assertTrue(bookPosts.isEmpty() && plainPosts.isEmpty());
    }

    private void exercise(CodexAppServer reader, CodexAppServer plain) throws Exception {
        click("chat");
        var chat = room.chat;
        var dialogue = chat.dialogue;
        int a = dialogue.current();
        var file = figures();
        var attachments = chat.attachments();
        attachments.chooser = reply -> reply.complete(List.of(file), "");
        click("chat_attachments", "chat_files");
        await(() -> !attachments.busy());
        click("chat_attach_done");
        assertEquals(1, attachments.count(), attachments.notice());
        var pdf = attachments.documents().getFirst();
        send(BOOK);
        assertTrue(room.approval.showing());
        assertTrue(bookPosts.isEmpty());
        click("approval_confirm");
        var first = post(bookPosts, a);
        assertTrue(first.body().path("tools").toString().contains("read_attachment"));
        var content = first.question();
        assertTrue(content.at("/0/text").asText().endsWith(BOOK.question()));
        assertTrue(pdf.image(1).equals(content.at("/1/image_url").textValue()));

        // Keep the first HTTP request open. The other conversation must dispatch independently.
        click("chat_new");
        int b = dialogue.current();
        assertNotEquals(a, b);
        assertTrue(chat.attachments().documents().isEmpty());
        send(PLAIN);
        assertFalse(room.approval.showing());
        var second = post(plainPosts, b);
        assertTrue(dialogue.running(a) && dialogue.running(b));
        assertNotEquals(reader.pendingTurn().orElseThrow().threadId(), plain.pendingTurn().orElseThrow().threadId());
        var parts = second.question();
        assertEquals(1, parts.size());
        assertEquals(PLAIN.question(), parts.at("/0/text").textValue());
        String plainBody = second.body().toString();
        for (String excluded : List.of(BOOK.question(), file.getFileName().toString(),
                "read_attachment", "input_image", "function_call_output")) {
            assertFalse(plainBody.contains(excluded), excluded);
        }

        // Only now may the background thread request page two.
        first.respond(NEXT_PAGE);
        var continuation = post(bookPosts, a);
        var input = continuation.body().path("input");
        assertFalse(input.toString().contains(PLAIN.question()));
        var outputs = input.valueStream().filter(i -> "function_call_output".equals(i.path("type").asText())).toList();
        assertEquals(1, outputs.size());
        var result = outputs.getFirst();
        assertEquals("call_page", result.path("call_id").asText());
        assertEquals(2, JSON.readTree(result.at("/output/0/text").asText()).at("/0/page").intValue());
        assertTrue(pdf.image(2).equals(result.at("/output/1/image_url").textValue()));
        room.tick();
        assertEquals(PLAIN.question(), chat.question);
        assertNull(chat.readingProgress());
        select(a);
        await(() -> chat.readingProgress() != null || !chat.busy());
        assertNotNull(chat.readingProgress(), chat.hint);
        assertTrue(chat.readingProgress().page().contains("第 2 页 / 共 2 页"));

        // Each reply completes while the other conversation is selected.
        second.respond(chatResponse(PLAIN.answer(), null, null));
        await(() -> !dialogue.running(b));
        assertTrue(chat.busy());
        assertEquals(BOOK.question(), chat.question);
        select(b);
        assertEquals(List.of(PLAIN), dialogue.turns());
        continuation.respond(chatResponse(BOOK.answer(), null, null));
        await(() -> !chat.anyBusy());
        assertEquals(b, dialogue.current());
        assertEquals(List.of(PLAIN), dialogue.context());
        select(a);
        assertEquals(List.of(BOOK), dialogue.turns());
        assertEquals(List.of(BOOK), dialogue.context());
    }

    private void send(Turn turn) {
        if (room.chat.dialogue.autoSearch()) click("chat_search");
        room.chatText(turn.question());
        click("chat_send");
    }

    private record Post(HttpExchange exchange, JsonNode body) {
        JsonNode question() {
            var users = body.path("input").valueStream().filter(i -> "user".equals(i.path("role").asText())).toList();
            assertEquals(1, users.size());
            return users.getFirst().path("content");
        }

        void respond(String sse) throws IOException {
            try (exchange) {
                stream(exchange, sse);
            }
        }
    }

    private Post post(ConcurrentLinkedQueue<HttpExchange> queue, int thread) throws InterruptedException, IOException {
        await(() -> !queue.isEmpty() || !room.chat.dialogue.running(thread));
        assertFalse(queue.isEmpty(), room.chat.hint);
        var exchange = queue.remove();
        return new Post(exchange, JSON.readTree(exchange.getRequestBody()));
    }

    private void await(BooleanSupplier ready) throws InterruptedException {
        while (!ready.getAsBoolean()) {
            room.tick();
            Thread.sleep(5);
        }
    }

    private void select(int thread) {
        click("chat_history", "chat_pick_" + thread);
        assertEquals(thread, room.chatInputScope());
    }

    private void click(String... buttons) {
        for (String id : buttons) {
            var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                    .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen + " " + room.chat.hint));
            int x = button.required("x").asInt(), y = button.required("y").asInt();
            assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y)).path("ok").asBoolean(), id);
            room.nativeRelease(x, y);
        }
    }

    private Path figures() throws IOException {
        var file = home.resolve("squares.pdf");
        try (var pdf = new PDDocument()) {
            for (int count : List.of(1, 2)) {
                var page = new PDPage(new PDRectangle(120, 80));
                pdf.addPage(page);
                try (var out = new PDPageContentStream(pdf, page)) {
                    for (int i = 0; i < count; i++) out.addRect(20 + 50 * i, 20, 30, 30);
                    out.fill();
                }
            }
            pdf.save(file.toFile());
        }
        return file;
    }
}
