package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

@Timeout(60)
final class StudioDialogueTest {
    private static final String MODELS = """
            {"models":[{"slug":"gpt-6-astra","display_name":"Default","visibility":"list",
                        "supported_reasoning_levels":["xhigh","high"]},
                       {"slug":"other","display_name":"Test","visibility":"list","supported_reasoning_levels":["high"]}]}
            """;
    private static final String RESPONSE = """
            data: {"type":"response.output_text.delta","delta":"UNFINISHED"}

            data: {"type":"response.completed","response":{"status":"completed","output":[
            data: {"type":"message","role":"assistant","status":"completed","content":[
            data: {"type":"output_text","text":"A singleton has no edges."}]}]}}

            """;

    @TempDir Path home;
    private final ConcurrentLinkedQueue<JsonNode> calls = new ConcurrentLinkedQueue<>();
    private HttpServer server;
    private ResearchSession room;
    private UUID owner;

    static boolean offersSearch(JsonNode request) {
        for (JsonNode tool : request.path("tools")) {
            if ("web_search".equals(tool.path("type").textValue())) return true;
        }
        return false;
    }

    static void assertInteractiveTools(JsonNode request, boolean search, boolean attachment) {
        JsonNode tools = request.required("tools");
        assertTrue(tools.isArray());
        assertEquals(3 + (search ? 1 : 0) + (attachment ? 1 : 0), tools.size());
        int index = 0;
        if (search) assertEquals("web_search", tools.get(index++).path("type").textValue());
        if (attachment) assertNamespace(tools.get(index++), "research_tools", "read_attachment");
        assertNamespace(tools.get(index++), "message_user", "request_user_input");
        for (String name : List.of("request_user_input_async", "send_message_to_user_async")) {
            JsonNode tool = tools.get(index++);
            assertEquals("function", tool.path("type").textValue());
            assertEquals(name, tool.path("name").textValue());
        }
        assertEquals(JSON.getNodeFactory().booleanNode(false), request.path("parallel_tool_calls"));
    }

    private static void assertNamespace(JsonNode tool, String namespace, String function) {
        assertEquals("namespace", tool.path("type").textValue());
        assertEquals(namespace, tool.path("name").textValue());
        assertTrue(tool.path("tools").isArray());
        assertEquals(1, tool.path("tools").size());
        assertEquals("function", tool.at("/tools/0/type").textValue());
        assertEquals(function, tool.at("/tools/0/name").textValue());
    }

    @BeforeEach void open() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            try (exchange) {
                boolean catalog = "/v1/models".equals(exchange.getRequestURI().getPath());
                if (!catalog) calls.add(JSON.readTree(exchange.getRequestBody()));
                byte[] bytes = (catalog ? MODELS : RESPONSE).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        Path profile = home.resolve("profile");
        StudioUsageNotice.remember(profile);
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, true, advisor);
        room.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
        room.editor = (title, initial, accept) -> fail("Chat must stay inside the game window");
        owner = advisor.addAccount("local alias");
        advisor.login(owner);
        advisor.selectAccount(owner);
    }

    @AfterEach void close() {
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private void click(String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").textValue())).findFirst().orElseThrow(() -> new AssertionError(id));
        assertTrue(button.path("nativeOnly").asBoolean(), id);
        var point = JSON.createObjectNode().put("x", button.get("x").intValue()).put("y", button.get("y").intValue());
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), () -> room.message);
    }

    private void type(String value) { value.codePoints().forEachOrdered(room::chatCodePoint); }

    private JsonNode awaitReply() throws InterruptedException {
        // The current chat owns its stream. Its completion is applied by tick(), independently of room progress.
        int expectedTurns = room.chat.dialogue.turns().size() + 1;
        long until = System.nanoTime() + 15_000_000_000L;
        while (room.chat.busy() && System.nanoTime() < until) {
            room.tick();
            Thread.sleep(10);
        }
        assertFalse(room.chat.busy(), room.chat.hint);
        assertTrue(room.progress.isEmpty());
        assertTrue(room.chatOpen());
        assertEquals(expectedTurns, room.chat.dialogue.turns().size(), room.chat.hint);
        assertEquals("A singleton has no edges.", room.chat.dialogue.turns().getLast().answer());
        assertTrue(room.chat.partial.isEmpty());
        assertEquals(1, calls.size());
        return calls.remove();
    }

    @Test void automaticSearchShowsOnlyThisTurnsPagesAndCanBeDisabledWithoutLosingContext() throws Exception {
        var release = new java.util.concurrent.CountDownLatch(1);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                var request = JSON.readTree(exchange.getRequestBody());
                calls.add(request);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, 0);
                var output = exchange.getResponseBody();
                if (offersSearch(request)) {
                    output.write("data: {\"type\":\"response.web_search_call.searching\",\"item_id\":\"ws_1\"}\n\n"
                            .getBytes(StandardCharsets.UTF_8));
                    output.flush();
                    try {
                        if (!release.await(15, java.util.concurrent.TimeUnit.SECONDS)) return;
                    } catch (InterruptedException stop) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    String item = """
                            {"type":"web_search_call","id":"ws_1","status":"completed","action":{"type":"search","sources":[
                            {"type":"url","url":"https://example.test/graph?tracking=discard"},
                            {"type":"url","url":"https://example.test/graph"},
                            {"type":"url","url":"http://localhost/private"}]}},
                            {"type":"web_search_call","id":"ws_2","status":"completed","action":{
                            "type":"open_page","url":"https://example.test/proof"}},""".replace("\n", "");
                    output.write(("data: {\"type\":\"response.web_search_call.completed\",\"item_id\":\"ws_1\"}\n\n"
                            + RESPONSE.replace("\"output\":[", "\"output\":[" + item)).getBytes(StandardCharsets.UTF_8));
                } else output.write(RESPONSE.getBytes(StandardCharsets.UTF_8));
            }
        });
        click("chat");
        type("查一下图论的公开参考资料");
        click("chat_send");
        try {
            long end = System.nanoTime() + 10_000_000_000L;
            while (!room.chat.searching && System.nanoTime() < end) {
                room.tick();
                Thread.sleep(10);
            }
            assertTrue(room.state().path("chatSearching").asBoolean());
            assertTrue(room.state().path("controls").valueStream()
                    .noneMatch(item -> "chat_search".equals(item.path("id").textValue())));
        } finally {
            release.countDown();
        }
        var first = awaitReply();
        assertInteractiveTools(first, true, false);
        assertFalse(room.chat.searching);
        assertEquals(List.of("https://example.test/graph", "https://example.test/proof"), room.chat.dialogue.sources(0));
        assertEquals(java.util.Set.of("https://example.test/proof"), room.chat.dialogue.openedPages(0));
        type("这条结论怎么推出来的？");
        click("chat_sources_0");
        assertTrue(room.chat.sources.open());
        assertEquals(0, room.chatInputScope());
        assertFalse(room.state().toString().contains("example.test"));
        room.chatKey(GLFW_KEY_ENTER, 0);
        assertFalse(room.chat.busy());
        click("chat_sources_back");
        assertFalse(room.chat.sources.open());
        assertTrue(room.chatInputScope() > 0);
        click("chat_search");
        assertEquals("这条结论怎么推出来的？", room.chat.input.text());
        click("chat_send");
        var follow = awaitReply();
        assertInteractiveTools(follow, false, false);
        assertFalse(follow.toString().contains("example.test"));
        assertEquals(3, follow.path("input").size());
        assertEquals(2, room.chat.dialogue.sources(0).size());
        assertEquals(java.util.Set.of("https://example.test/proof"), room.chat.dialogue.openedPages(0));
        assertTrue(room.chat.dialogue.sources(1).isEmpty());
        assertTrue(room.chat.dialogue.openedPages(1).isEmpty());
    }

    @Test void oneCommittedPhraseReplacesAndRestoresTheSelectionInOneUndo() throws Exception {
        click("chat");
        room.chatText("讨论旧题");
        room.chatKey(GLFW_KEY_LEFT, GLFW_MOD_SHIFT);
        room.chatKey(GLFW_KEY_LEFT, GLFW_MOD_SHIFT);
        String phrase = "新问题𠀀A\u0301";
        room.chatText(phrase);
        assertEquals("讨论" + phrase, room.chat.dialogue.draft());
        room.chatKey(GLFW_KEY_Z, GLFW_MOD_CONTROL);
        assertEquals("讨论旧题", room.chat.input.text());
        room.chatKey(GLFW_KEY_Y, GLFW_MOD_CONTROL);
        assertEquals("讨论" + phrase, room.chat.input.text());
        room.chatKey(GLFW_KEY_Z, GLFW_MOD_CONTROL);
        room.chatText("代数");
        assertEquals("讨论代数", room.chat.dialogue.draft());
        assertTrue(calls.isEmpty());
        assertFalse(room.chat.busy());
    }

    @Test void followUpUsesRolesInTheSameWindowAndOnlyFinalRepliesEnterContext() throws Exception {
        room.paper = new Paper("a", "Hidden title", home, List.of());
        room.kind = com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.Kind.NOTES;
        room.question = "Hidden question";
        room.reply = "PRIVATE PAPER REPLY";
        click("chat");
        click("chat_search");
        assertFalse(room.chat.dialogue.autoSearch());
        int scope = room.chatInputScope();
        assertTrue(scope > 0);
        type("  How many edges?");
        room.chatKey(GLFW_KEY_ENTER, GLFW_MOD_SHIFT);
        type("单个顶点的例子 📝");
        String initial = "  How many edges?\n单个顶点的例子 📝";
        assertEquals(initial, room.chat.input.text());
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_key",
                JSON.createObjectNode().put("key", "ENTER")));
        assertTrue(calls.isEmpty());
        room.chatKey(GLFW_KEY_ENTER, 0);
        room.chatKey(GLFW_KEY_ENTER, 0);
        type("那两个呢？");
        var first = awaitReply();
        assertEquals(initial, first.at("/input/0/content").textValue());
        assertInteractiveTools(first, false, false);
        assertEquals("那两个呢？", room.chat.input.text());
        assertEquals(1, room.state().path("chatContext").intValue());
        click("chat_close");
        assertFalse(room.chatOpen());
        assertEquals("PRIVATE PAPER REPLY", room.reply);
        click("chat");
        assertEquals(scope, room.chatInputScope());
        click("chat_send");
        var second = awaitReply();
        assertEquals(3, second.path("input").size());
        assertEquals(initial, second.at("/input/0/content").textValue());
        assertEquals("assistant", second.at("/input/1/role").textValue());
        assertEquals("A singleton has no edges.", second.at("/input/1/content").textValue());
        assertEquals("那两个呢？", second.at("/input/2/content").textValue());
        assertFalse(second.has("previous_response_id"));
        assertInteractiveTools(second, false, false);
        for (String hidden : List.of("UNFINISHED", "Hidden", "PRIVATE PAPER", "local alias",
                "example.test", owner.toString())) assertFalse(second.toString().contains(hidden));
        assertFalse(room.state().toString().contains("那两个"));
        room.nativeCapture(() -> fail("Automation may not capture a private chat"));
        assertTrue(room.screenshot().length > 0);
        assertEquals(2, room.state().path("chatTurns").intValue());
    }

    @Test void theFortyFirstMessageReplaysTheFirstLongProofInFullOnTheWire() throws Exception {
        click("chat");
        click("chat_search");
        String proof = "## Abstract\n\\documentclass{article}\n\\begin{document}\n"
                + "\\begin{pmatrix}1&2\\\\3&4\\end{pmatrix} and f\u2061(x) = A\u2062x.\n"
                + "π ≈ 3.1415926535897932. Consider $f:\\mathbb{R}\\mapsto\\mathbb{R}$.\n"
                + "By induction, \\(𝑛 + 1 > 𝑛\\) for each natural number 𝑛.\n".repeat(300)
                + "\\end{document}";
        var dialogue = room.chat.dialogue;
        assertTrue(dialogue.completed(room, dialogue.begin(room, "Show the base case."), proof,
                List.of("https://example.test/only-in-the-view")));
        for (int i = 2; i <= 40; i++) {
            room.chatText("Follow-up " + i);
            room.chatKey(GLFW_KEY_ENTER, 0);
            assertEquals(2 * i - 1, awaitReply().path("input").size());
        }
        String question = "解释第一轮证明。𝑛 ∈ ℕ ".repeat(400);
        room.chatText(question);
        assertEquals(question, room.chat.input.text());
        room.chatKey(GLFW_KEY_ENTER, 0);
        var request = awaitReply();
        assertEquals(81, request.path("input").size());
        assertEquals("Show the base case.", request.at("/input/0/content").textValue());
        assertEquals("assistant", request.at("/input/1/role").textValue());
        assertEquals(proof, request.at("/input/1/content").textValue());
        assertEquals("Follow-up 40", request.at("/input/78/content").textValue());
        assertEquals(question, request.at("/input/80/content").textValue());
        assertFalse(request.toString().contains("example.test"));
        assertEquals(41, room.state().path("chatContext").intValue());
        assertEquals(41, room.state().path("chatTurns").intValue());
    }

    @Test void historyToggleAndDraftStayWithTheThreadAndDeletionRequiresTwoClicks() throws Exception {
        click("chat");
        type("one");
        click("chat_send");
        awaitReply();
        click("chat_context");
        type("another question");
        int original = room.chatInputScope();
        click("chat_new");
        assertNotEquals(original, room.chatInputScope());
        assertTrue(room.chat.input.text().isEmpty());
        room.chatKey(GLFW_KEY_Z, GLFW_MOD_CONTROL);
        assertTrue(room.chat.input.text().isEmpty());
        type("second draft");
        click("chat_history");
        assertEquals(0, room.chatInputScope());
        click("chat_pick_" + original);
        assertEquals("another question", room.chat.input.text());
        assertEquals(0, room.state().path("chatContext").intValue());
        click("chat_send");
        assertEquals(1, awaitReply().path("input").size());
        click("chat_context");
        assertEquals(2, room.state().path("chatContext").intValue());
        click("chat_edit_0");
        assertEquals("one", room.chat.input.text());
        click("chat_history");
        click("chat_delete");
        assertEquals(2, room.state().path("chatSessions").intValue());
        click("chat_delete");
        assertEquals("second draft", room.chat.input.text());
        assertEquals(1, room.state().path("chatSessions").intValue());
        assertEquals(0, room.state().path("chatTurns").intValue());
        assertTrue(calls.isEmpty());
    }

    @Test void anEmptyActiveThreadCannotExposePreviousTitlesAfterLogout() throws Exception {
        click("chat");
        int first = room.chat.dialogue.current();
        type("Private first question");
        click("chat_send");
        awaitReply();
        room.nativeCapture(() -> fail("The history picker must stay private after logout"));
        var mask = room.screenshot();
        click("chat_new");
        room.advisor.logout(owner);
        room.tick();
        assertFalse(room.advisor.signedIn());
        assertTrue(room.chat.input.text().isEmpty());
        assertTrue(room.chat.dialogue.turns().isEmpty());
        click("chat_history");
        assertFalse(room.state().toString().contains("Private first question"));
        assertArrayEquals(mask, room.screenshot());
        click("chat_pick_" + first);
        assertEquals("Private first question", room.chat.dialogue.turns().getFirst().question());
        assertArrayEquals(mask, room.screenshot());
        assertTrue(calls.isEmpty());
    }

    @Test void sensitiveDraftsRemainLocalEvenAfterReplacingTheLogin() throws Exception {
        click("chat");
        for (String secret : List.of("Bearer synthetic-value", "access_token=sample", "ｔｏｋｅｎ＝example",
                "F:\\Private\\draft.tex", "same@example.test", "<<<DRAFT>>>",
                "{\"论文编号\":\"another-paper\"}", "\\author{Private}")) {
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            type(secret);
            room.chatKey(GLFW_KEY_ENTER, 0);
            assertFalse(room.chat.busy());
            assertTrue(room.progress.isEmpty());
            assertFalse(room.chat.hint.contains(secret));
            assertFalse(room.state().toString().contains(secret));
        }
        int original = room.chatInputScope();
        room.advisor.logout(owner);
        room.advisor.login(owner);
        room.advisor.selectAccount(owner);
        room.tick();
        assertEquals(original, room.chatInputScope());
        assertEquals("\\author{Private}", room.chat.input.text());
        assertEquals(room.chat.input.text(), room.chat.dialogue.draft());
        room.chatKey(GLFW_KEY_ENTER, 0);
        assertFalse(room.chat.busy());
        assertFalse(room.state().toString().contains("Private"));
        assertTrue(calls.isEmpty());
    }
}
