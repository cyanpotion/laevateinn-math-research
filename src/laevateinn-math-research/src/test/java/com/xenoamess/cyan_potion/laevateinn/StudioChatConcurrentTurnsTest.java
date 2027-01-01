package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** One synthetic login, two simultaneous loopback streams and the desktop's actual controls. */
@Timeout(60)
final class StudioChatConcurrentTurnsTest {
    private static final Turn A = new Turn("甲问路径", "甲答路径");
    private static final Turn B = new Turn("乙问环", "乙答环");
    private static final String MORE = "又收到一段";
    private static final String SOURCE = "https://example.test/paths";
    private final CountDownLatch advanceA = new CountDownLatch(1);
    private final CountDownLatch finishA = new CountDownLatch(1);
    private final CountDownLatch finishB = new CountDownLatch(1);
    private final CountDownLatch closedA = new CountDownLatch(1);
    private final ExecutorService handlers = Executors.newVirtualThreadPerTaskExecutor();
    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    @TempDir Path home;
    private HttpServer server;
    private ResearchSession room;
    private int a, b;

    @BeforeEach void open() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(handlers);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                byte[] catalog = """
                        {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list"}]}
                        """.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, catalog.length);
                exchange.getResponseBody().write(catalog);
            }
        });
        server.createContext("/v1/responses", this::reply);
        server.start();
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
        advisor.login();
        await(() -> !advisor.listModels().isEmpty());
        click("chat");
    }

    @AfterEach void close() {
        advanceA.countDown();
        finishA.countDown();
        finishB.countDown();
        try {
            if (room != null) room.close();
        } finally {
            if (server != null) server.stop(0);
            handlers.close();
        }
    }

    private static void write(HttpExchange exchange, String sse) throws IOException {
        var body = exchange.getResponseBody();
        body.write(sse.getBytes(UTF_8));
        body.flush();
    }

    private void reply(HttpExchange exchange) throws IOException {
        var body = JSON.readTree(exchange.getRequestBody());
        requests.add(body);
        boolean first = body.path("input").toString().contains(A.question());
        try (exchange) {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            write(exchange, """
                    data: {"type":"response.output_text.delta","delta":"%s"}

                    """.formatted(first ? "甲预览" : "乙预览"));
            if (first) {
                advanceA.await();
                write(exchange, """
                        data: {"type":"response.web_search_call.searching","item_id":"ws_a"}

                        data: {"type":"response.web_search_call.completed","item_id":"ws_a"}

                        data: {"type":"response.output_text.delta","delta":"%s"}

                        """.formatted(MORE));
            }
            (first ? finishA : finishB).await();
            String source = first ? """
                    {"type":"web_search_call","id":"ws_a","status":"completed","action":{"type":"open_page","url":"%s"}},"""
                    .formatted(SOURCE) : "";
            write(exchange, """
                    data: {"type":"response.completed","response":{"status":"completed","output":[%s
                    data: {"type":"message","role":"assistant","status":"completed","content":[
                    data: {"type":"output_text","text":"%s"}]}]}}

                    """.formatted(source, first ? A.answer() : B.answer()));
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } finally {
            if (first) closedA.countDown();
        }
    }

    private void await(BooleanSupplier done) throws InterruptedException {
        while (!done.getAsBoolean()) {
            room.tick();
            Thread.sleep(5);
        }
    }

    private void click(String id) {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen + " " + room.chat.hint));
        int x = button.required("x").asInt(), y = button.required("y").asInt();
        var point = JSON.createObjectNode().put("x", x).put("y", y);
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
        room.nativeRelease(x, y);
    }

    private void select(int thread) {
        click("chat_history");
        click("chat_pick_" + thread);
        assertEquals(thread, room.chatInputScope());
    }

    private void send(Turn turn, String note) throws Exception {
        var files = room.chat.attachments();
        assertTrue(files.documents().isEmpty());
        if (note != null) {
            // The picker is the only desktop seam. Both files have the same display name.
            var path = Files.writeString(Files.createDirectory(home.resolve(turn == A ? "a" : "b")).resolve("notes.txt"), note);
            files.chooser = reply -> reply.complete(List.of(path), "");
            click("chat_attachments");
            click("chat_files");
            await(() -> !files.busy());
            click("chat_attach_done");
            assertEquals(1, files.count(), files.notice());
        }
        room.chatText(turn.question());
        click("chat_send");
        if (turn == A) {
            assertTrue(room.approval.showing(), room.chat.hint);
            assertFalse(room.chat.busy());
            assertTrue(requests.isEmpty());
            assertEquals(List.of("approval_cancel", "approval_confirm"), room.state().path("controls").valueStream()
                    .map(c -> c.path("id").asText()).filter(id -> id.startsWith("approval_")).sorted().toList());
            if (note != null) {
                click("approval_cancel");
                assertFalse(StudioUsageNotice.known(room.profile));
                assertDraft(turn.question(), note);
                assertTrue(requests.isEmpty());
                click("chat_send");
            }
            click("approval_confirm");
            assertTrue(StudioUsageNotice.known(room.profile));
        }
        assertFalse(room.approval.showing());
        assertTrue(room.chat.busy(), room.chat.hint);
        await(() -> !room.chat.partial.isEmpty() || !room.chat.busy());
        assertTrue(room.chat.busy(), room.chat.hint);
        assertEquals(turn.question(), room.chat.question);
        assertEquals(turn == A ? "甲预览" : "乙预览", room.chat.partial.toString());
    }

    @Test void directChatQueuesFollowUpsInOrderAndCanRecallWithoutTouchingTheStream() throws Exception {
        send(A, null);
        room.chatText("排在第一位");
        room.chatKey(org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER, org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL);
        assertEquals(1, room.chat.queued(), room.chat.hint);
        room.chatText("排在第二位");
        click("chat_send");
        assertEquals(2, room.chat.queued());
        click("chat_recall");
        assertEquals("排在第二位", room.chat.input.text());
        assertEquals(1, room.chat.queued());
        assertEquals(1, requests.size());
        advanceA.countDown();
        finishA.countDown();
        finishB.countDown();
        await(() -> !room.chat.busy());
        assertEquals(2, requests.size(), room.chat.hint);
        assertTrue(requests.getLast().toString().contains("排在第一位"));
        assertFalse(requests.getLast().toString().contains("排在第二位"));
        assertEquals("排在第二位", room.chat.input.text());
        assertEquals("排在第一位", room.chat.dialogue.turns().getLast().question());
    }

    @Test void explicitInterruptAndSendNeverIncludesTheInterruptedPreview() throws Exception {
        send(A, null);
        room.chatText(B.question());
        room.chatKey(org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER, org.lwjgl.glfw.GLFW.GLFW_MOD_ALT);
        await(() -> requests.size() > 1 || !room.chat.busy());
        assertEquals(2, requests.size(), room.chat.hint);
        assertTrue(requests.getLast().toString().contains(B.question()));
        assertFalse(requests.getLast().toString().contains("甲预览"));
        finishB.countDown();
        await(() -> !room.chat.busy());
        assertEquals(List.of(B), room.chat.dialogue.turns());
    }

    @Test void aQueuedMessageCannotFollowAWindowSwitchOrAnInterruptedStream() throws Exception {
        send(A, null);
        int thread = room.chatInputScope();
        room.chatText("只发给甲");
        click("chat_send");
        assertEquals(1, room.chat.queued());
        click("chat_new");
        advanceA.countDown();
        finishA.countDown();
        await(() -> !room.chat.anyBusy());
        assertEquals(1, requests.size());
        assertTrue(room.chat.blankDraft());
        select(thread);
        assertEquals("只发给甲", room.chat.input.text());
    }

    private void startBoth(boolean withNotes) throws Exception {
        var chat = room.chat;
        a = room.chatInputScope();
        send(A, withNotes ? "甲的附件" : null);
        var activityA = chat.dialogue.activity(0);
        assertNotNull(activityA);
        if (withNotes) room.chatText("甲的草稿");
        click("chat_new");
        b = room.chatInputScope();
        assertNotEquals(a, b);
        assertTrue(chat.dialogue.running(a));
        assertTrue(chat.anyBusy());
        assertFalse(chat.busy());
        assertTrue(chat.question.isEmpty() && chat.partial.isEmpty() && chat.input.text().isEmpty());
        assertNull(chat.dialogue.activity(0));
        if (chat.dialogue.autoSearch()) click("chat_search");
        send(B, withNotes ? "乙的附件" : null);
        room.chatText("乙的草稿");
        assertTrue(chat.dialogue.running(a) && chat.dialogue.running(b));
        assertEquals(2, requests.size());
        var activityB = chat.dialogue.activity(0);
        assertNotNull(activityB);
        assertNotSame(activityA, activityB);
        var summaryB = activityB.summary();
        advanceA.countDown();
        await(() -> activityA.summary().contains("本次搜索结束") || !chat.dialogue.running(a));
        assertTrue(chat.dialogue.running(a));
        assertEquals(summaryB, chat.activitySummary(0));
        assertEquals("乙预览", chat.partial.toString());
        assertEquals(B.question(), chat.question);
        assertDraft("乙的草稿", withNotes ? "乙的附件" : null);
    }

    private void assertDraft(String draft, String note) throws IOException {
        assertEquals(draft, room.chat.input.text());
        assertEquals(draft, room.chat.dialogue.draft());
        var documents = room.chat.attachments().documents();
        if (note == null) assertTrue(documents.isEmpty());
        else {
            assertEquals(1, documents.size());
            assertEquals(note, documents.getFirst().text(1));
        }
    }

    private void assertComplete(Turn turn) {
        var chat = room.chat;
        assertFalse(chat.busy());
        assertTrue(chat.partial.isEmpty() && chat.question.isEmpty());
        assertEquals(List.of(turn), chat.dialogue.turns());
        assertEquals(List.of(turn), chat.dialogue.context());
        assertEquals(turn == A ? List.of(SOURCE) : List.of(), chat.dialogue.sources(0));
        assertTrue(chat.activitySummary(0).contains("已收到完整回复"));
        click("chat_activity_0");
        assertTrue(chat.activity.open());
        click("chat_activity_back");
    }

    @Test void fasterReplyCanBeRevisitedAfterStoppingTheOtherStreamWithSameNamedAttachments() throws Exception {
        startBoth(true);
        var chat = room.chat;
        finishB.countDown();
        await(() -> !chat.busy());
        assertTrue(chat.anyBusy() && chat.dialogue.running(a));
        assertFalse(chat.dialogue.running(b));
        assertComplete(B);
        select(a);
        assertTrue(chat.busy());
        await(() -> chat.partial.toString().equals("甲预览" + MORE) || !chat.busy());
        assertEquals(A.question(), chat.question);
        assertTrue(chat.activitySummary(0).contains("本次搜索结束"));
        assertDraft("甲的草稿", "甲的附件");
        click("chat_activity_0");
        click("chat_activity_back");
        click("chat_stop");
        // Stopping A cannot require a new chunk from its server.
        await(() -> !chat.anyBusy());
        finishA.countDown();
        closedA.await();
        room.tick();
        assertTrue(chat.hint.contains("已停止"));
        assertTrue(chat.dialogue.turns().isEmpty() && chat.dialogue.context().isEmpty());
        assertEquals("甲预览" + MORE, chat.partial.toString());
        assertDraft("甲的草稿", "甲的附件");
        select(b);
        assertComplete(B);
        assertDraft("乙的草稿", "乙的附件");
        assertEquals(2, requests.size());
        var first = requests.getFirst().path("input").toString();
        var second = requests.getLast().path("input").toString();
        assertTrue(first.contains("甲的附件") && !first.contains("乙的附件"));
        assertTrue(second.contains("乙的附件") && !second.contains("甲的附件") && !second.contains(A.question()));
    }

    @Test void stoppingTheOlderStreamLeavesTheNewerOneRunning() throws Exception {
        startBoth(false);
        var chat = room.chat;
        select(a);
        click("chat_stop");
        await(() -> !chat.dialogue.running(a));
        assertFalse(chat.busy());
        assertTrue(chat.anyBusy() && chat.dialogue.running(b));
        assertDraft(A.question(), null);
        select(b);
        finishA.countDown();
        closedA.await();
        room.tick();
        assertTrue(chat.busy());
        assertEquals("乙预览", chat.partial.toString());
        assertDraft("乙的草稿", null);
        finishB.countDown();
        await(() -> !chat.anyBusy());
        assertComplete(B);
        assertEquals(2, requests.size());
    }

    @Test void bothBackgroundCompletionsPreserveTheForegroundAndReopenAsSeparateHistories() throws Exception {
        startBoth(false);
        var chat = room.chat;
        // A has neither a completed turn nor a draft, but must be selectable while it streams.
        select(a);
        assertTrue(chat.busy());
        assertDraft("", null);
        room.chatText("甲的草稿");
        finishB.countDown();
        await(() -> !chat.dialogue.running(b));
        assertTrue(chat.busy());
        assertEquals(A.question(), chat.question);
        assertDraft("甲的草稿", null);
        select(b);
        assertComplete(B);
        finishA.countDown();
        await(() -> !chat.anyBusy());
        assertEquals(b, room.chatInputScope());
        assertComplete(B);
        assertDraft("乙的草稿", null);
        select(a);
        assertComplete(A);
        assertDraft("甲的草稿", null);

        room.close();
        var profile = home.resolve("profile");
        room = new ResearchSession(home, profile, false,
                SyntheticAdvisor.remembered(home, profile, server.getAddress().getPort()));
        click("chat");
        var threads = room.chat.dialogue.threads();
        assertEquals(2, threads.size());
        for (var turn : List.of(A, B)) {
            select(threads.stream().filter(t -> t.title().equals(turn.question())).findFirst().orElseThrow().id());
            assertEquals(List.of(turn), room.chat.dialogue.turns());
            assertEquals(turn == A ? List.of(SOURCE) : List.of(), room.chat.dialogue.sources(0));
            assertDraft("", null);
            var activity = room.chat.dialogue.activity(0);
            assertNotNull(activity);
            assertTrue(activity.summary().contains("已收到完整回复"));
            assertEquals(turn == A, activity.archive().stream().anyMatch(event -> event.action().equals("检索")));
            assertEquals(List.of(turn), room.chat.dialogue.context());
        }
        assertEquals(2, requests.size());
    }
}
