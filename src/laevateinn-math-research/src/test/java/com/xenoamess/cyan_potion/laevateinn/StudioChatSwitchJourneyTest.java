package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER;

/** One conversation visits two logins in both directions, using local desktop events and loopback SSE. */
final class StudioChatSwitchJourneyTest {
    private static final String PAGE = "https://example.test/original";
    private static final String LONG_REPLY = IntStream.rangeClosed(1, 26)
            .mapToObj(i -> "第 " + i + " 步，取一个顶点。").collect(Collectors.joining("\n"));
    private record Request(String authorization, JsonNode body) {}
    private final List<Request> sent = new CopyOnWriteArrayList<>();
    private final List<String> unexpected = new CopyOnWriteArrayList<>();
    private ResearchSession room;

    private void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            String payload;
            if (exchange.getRequestMethod().equals("GET") && exchange.getRequestURI().toString().equals("/v1/models")) {
                if (exchange.getRequestBody().read() != -1) unexpected.add("catalog body");
                payload = """
                        {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list"},
                        {"slug":"discussion","display_name":"Discussion","visibility":"list",
                         "supported_reasoning_levels":["high","medium"]}]}
                        """;
            } else if (exchange.getRequestMethod().equals("POST")
                    && exchange.getRequestURI().toString().equals("/v1/responses")) {
                sent.add(new Request(exchange.getRequestHeaders().getFirst("Authorization"),
                        JSON.readTree(exchange.getRequestBody())));
                String answer = sent.size() == 1 ? LONG_REPLY : "回答" + sent.size();
                String page = sent.size() == 1 ? """
                        {"type":"web_search_call","status":"completed","action":{"type":"open_page","url":"%s"}},"""
                        .formatted(PAGE) : "";
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                payload = """
                        data: {"type":"response.completed","response":{"status":"completed","output":[%s
                        data: {"type":"message","role":"assistant","status":"completed","content":[
                        data: {"type":"output_text","text":%s}]}]}}

                        """.formatted(page, JSON.writeValueAsString(answer));
            } else {
                unexpected.add("unexpected request");
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            var bytes = payload.getBytes(UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private void click(String id) {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen));
        var point = JSON.createObjectNode().put("x", button.get("x").asInt()).put("y", button.get("y").asInt());
        if (id.equals("approval_confirm")) {
            assertTrue(button.path("nativeOnly").asBoolean());
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
        }
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }

    private void await(BooleanSupplier done) throws InterruptedException {
        while (!done.getAsBoolean()) {
            room.tick();
            Thread.sleep(5);
        }
    }

    private int[] viewport() {
        return room.render().getRGB(60, 145, 768, 493, null, 0, 768);
    }

    private void switchAndDecline(UUID next, String draft, int count) throws InterruptedException, IOException {
        int thread = room.chatInputScope();
        room.chatText(draft);
        room.render();
        room.chatWheel(2);
        var before = viewport();
        assertTrue(room.chat.transcript.reading() > 0);
        click("chat_login");
        click("account_up_1");
        await(() -> !room.accounts.saving() && next.equals(room.advisor.selectedAccount().orElse(null))
                && !room.advisor.listModels().isEmpty());
        click("chat");
        assertEquals(thread, room.chatInputScope());
        assertEquals(draft, room.chat.input.text());
        assertArrayEquals(before, viewport());
        assertEquals(count, sent.size());

        room.chatKey(GLFW_KEY_ENTER, 0);
        assertTrue(room.approval.showing());
        assertFalse(room.chat.busy());
        assertEquals(count, sent.size());
        var preview = room.state();
        assertTrue(preview.path("controls").valueStream().allMatch(c -> c.path("nativeOnly").asBoolean()));
        assertFalse(preview.toString().contains(draft));
        var firstPage = viewport();
        var masked = room.screenshot();
        click("approval_next");
        assertFalse(Arrays.equals(firstPage, viewport()));
        assertArrayEquals(masked, room.screenshot());
        room.chatWheel(-100);
        assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE")).path("ok").asBoolean());
        assertFalse(room.approval.showing());
        assertArrayEquals(before, viewport());
        assertEquals(draft, room.chat.dialogue.draft());
        assertEquals(count, sent.size());
    }

    private void received(int count, UUID owner, String... contents) throws InterruptedException {
        received(count, owner, true, contents);
    }

    private void received(int count, UUID owner, boolean search, String... contents) throws InterruptedException {
        await(() -> !room.chat.busy());
        assertEquals(count, sent.size());
        var request = sent.getLast();
        assertEquals("Bearer synthetic-" + owner, request.authorization());
        var expected = JSON.createArrayNode();
        for (int i = 0; i < contents.length; i++) {
            expected.addObject().put("role", i % 2 == 0 ? "user" : "assistant").put("content", contents[i]);
        }
        assertEquals(expected, request.body().get("input"));
        if (search) {
            assertEquals(1, request.body().path("tools").size());
            assertEquals("web_search", request.body().at("/tools/0/type").textValue());
            assertEquals("auto", request.body().path("tool_choice").asText("auto"));
        } else {
            assertFalse(request.body().has("tools"));
            assertFalse(request.body().has("tool_choice"));
        }
        for (String key : List.of("previous_response_id", "conversation", "thread_id")) {
            assertFalse(request.body().has(key), key);
        }
    }

    private void openPaper(String id) throws InterruptedException, IOException {
        click("library");
        click("book_" + room.papers.stream().map(p -> p.id()).toList().indexOf(id));
        assertEquals(id, room.paper.id());
        click("chat");
        var files = room.chat.attachments();
        await(() -> !files.busy());
        assertEquals(1, files.count(), files.notice());
        assertEquals("PRIVATE draft " + id, files.automatic().text(1));
    }

    // The second desktop must recover the conversation from the profile, without any live session objects.
    public static void main(String[] args) throws Exception {
        var first = new StudioChatSwitchJourneyTest();
        var home = Path.of(URI.create(args[0]));
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, Integer.parseInt(args[1]));
        try (var session = new ResearchSession(home, profile, false, advisor)) {
            first.room = session;
            session.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
            var a = advisor.addAccount("账号甲");
            var b = advisor.addAccount("账号乙");
            advisor.login(a);
            advisor.login(b);
            first.await(() -> !advisor.listModels().isEmpty());
            first.openPaper("paper-a");
            session.chatText("甲的原题");
            // Cancel the first-use notice and remove the displayed edition before sending just the question.
            first.click("chat_send");
            assertTrue(session.approval.showing());
            assertFalse(session.chat.busy());
            first.click("approval_cancel");
            assertFalse(StudioUsageNotice.known(profile));
            first.click("chat_attachments");
            first.click("chat_attach_0");
            first.click("chat_attach_done");
            assertTrue(session.chat.attachments().documents().isEmpty());
            assertEquals("甲的原题", session.chat.input.text());
            first.click("chat_send");
            assertTrue(session.approval.showing());
            first.click("approval_confirm");
            assertTrue(StudioUsageNotice.known(profile));
            first.await(() -> !session.chat.busy());
            assertEquals(List.of(PAGE), session.chat.dialogue.sources(0));
            first.click("chat_model");
            first.click("choice_1");
            first.click("chat_effort");
            first.click("choice_1");
            first.click("chat_search");
            session.chatText("退出前的草稿");
        }
    }

    private static void firstDesktop(Path home, int port) throws Exception {
        var tmp = Files.createDirectory(home.resolve("first"));
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + tmp, "-Duser.home=" + tmp, "-Dpdfbox.fontcache=" + tmp,
                "-Djava.awt.headless=true", "--enable-native-access=ALL-UNNAMED", "-cp", cp,
                StudioChatSwitchJourneyTest.class.getName(), home.toUri().toASCIIString(), Integer.toString(port));
        var env = command.environment();
        String root = env.get("SystemRoot");
        env.clear();
        if (root != null) env.put("SystemRoot", root);
        for (String key : List.of("HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "TEMP", "TMP", "TMPDIR"))
            env.put(key, tmp.toString());
        var log = tmp.resolve("desktop.log");
        var process = command.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue(), Files.readString(log));
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
        }
    }

    @Test @Timeout(100)
    void coldReopenOnAnotherPaperReplaysOnlyApprovedTextWithTheRestoredModel(@TempDir Path home)
            throws Exception {
        var store = new PaperStore(home.resolve("researches"));
        for (var id : List.of("paper-a", "paper-b")) {
            store.create(id, "PRIVATE title " + id);
            store.saveDraft(id, "PRIVATE draft " + id, null);
        }
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::reply);
        server.start();
        var profile = home.resolve("profile");
        int port = server.getAddress().getPort();
        try {
            firstDesktop(home, port);
            var advisor = SyntheticAdvisor.remembered(home, profile, port);
            try (var session = new ResearchSession(home, profile, false, advisor)) {
                room = session;
                var a = room.advisor.profiles().getFirst().id();
                var b = room.advisor.profiles().getLast().id();
                assertNotEquals(a, b);
                received(1, a, "甲的原题");
                assertEquals("gpt-6-astra", sent.getFirst().body().path("model").textValue());
                assertEquals("xhigh", sent.getFirst().body().at("/reasoning/effort").textValue());
                await(() -> a.equals(advisor.selectedAccount().orElse(null)) && !advisor.listModels().isEmpty());
                openPaper("paper-b");
                assertTrue(room.chat.dialogue.turns().isEmpty());
                click("chat_history");
                click("chat_pick_" + room.chat.dialogue.threads().getFirst().id());
                assertTrue(room.chat.attachments().documents().isEmpty());
                assertTrue(room.chat.input.text().isEmpty());
                assertFalse(room.chat.dialogue.autoSearch());
                assertEquals(List.of(PAGE), room.chat.dialogue.sources(0));
                click("chat_sources_0");
                click("chat_sources_back");
                room.chatText("重开后续问");
                click("chat_send");
                assertFalse(room.approval.showing());
                received(2, a, false, "甲的原题", LONG_REPLY, "重开后续问");
                switchAndDecline(b, "只给乙的新问题", 2);
                click("chat_context");
                click("chat_send");
                received(3, b, false, "只给乙的新问题");
                assertFalse(sent.getLast().body().toString().contains("甲的原题"));
                assertFalse(sent.getLast().body().toString().contains("取一个顶点"));
                assertTrue(room.chat.dialogue.sources(2).isEmpty());

                click("chat_search");
                click("chat_context");
                room.chatText("请合起来解释");
                click("chat_send");
                assertTrue(room.approval.showing());
                assertFalse(room.chat.busy());
                assertEquals(3, sent.size());
                click("approval_confirm");
                received(4, b, "甲的原题", LONG_REPLY, "重开后续问", "回答2", "只给乙的新问题", "回答3", "请合起来解释");
                for (var request : sent.subList(1, 4)) {
                    assertEquals("discussion", request.body().path("model").textValue());
                    assertEquals("medium", request.body().at("/reasoning/effort").textValue());
                }
            }
            assertTrue(unexpected.isEmpty());
            assertEquals(4, sent.size());
            for (var request : sent) {
                for (String marker : List.of("PRIVATE", "paper-a", "paper-b", "example.test", "退出前的草稿", "synthetic-"))
                    assertFalse(request.body().toString().contains(marker), marker);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test @Timeout(45)
    void restoringHistoryRequiresApprovalAndSharingWithBDoesNotAuthorizeSharingBackWithA(@TempDir Path home)
            throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", this::reply);
        server.createContext("/v1/responses", this::reply);
        server.start();
        Path profile = home.resolve("profile");
        StudioUsageNotice.remember(profile);
        try (var session = new ResearchSession(home, profile, false,
                SyntheticAdvisor.open(home, profile, server.getAddress().getPort()))) {
            room = session;
            room.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
            var a = room.advisor.addAccount("账号甲");
            var b = room.advisor.addAccount("账号乙");
            room.advisor.login(a);
            room.advisor.login(b);
            await(() -> !room.advisor.listModels().isEmpty());
            click("chat");
            room.chatText("甲的原题");
            click("chat_send");
            received(1, a, "甲的原题");

            switchAndDecline(b, "只给乙的新问题", 1);
            click("chat_context");
            click("chat_send");
            received(2, b, "只给乙的新问题");
            assertFalse(sent.getLast().body().toString().contains("甲的原题"));

            click("chat_context");
            room.chatText("请合起来解释");
            click("chat_send");
            assertTrue(room.approval.showing());
            assertFalse(room.chat.busy());
            assertEquals(2, sent.size());
            click("approval_confirm");
            received(3, b, "甲的原题", LONG_REPLY, "只给乙的新问题", "回答2", "请合起来解释");

            switchAndDecline(a, "回到甲后只发本条", 3);
            click("chat_context");
            click("chat_send");
            received(4, a, "回到甲后只发本条");
            assertFalse(sent.getLast().body().toString().contains("只给乙的新问题"));
        } finally {
            server.stop(0);
        }
    }
}
