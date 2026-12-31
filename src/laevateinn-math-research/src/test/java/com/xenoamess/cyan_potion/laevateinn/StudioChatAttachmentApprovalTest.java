package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the desktop preview with synthetic registrations and loopback only. */
final class StudioChatAttachmentApprovalTest {
    @TempDir Path home;

    private ResearchSession open() throws IOException { return open(0); }

    private ResearchSession open(int port) throws IOException {
        Path profile = home.resolve("profile");
        var room = new ResearchSession(home, profile, false, SyntheticAdvisor.open(home, profile, port));
        room.accounts.refresh.close();
        return room;
    }

    private static void signIn(ResearchSession room, String alias) throws Exception {
        var advisor = room.advisor;
        var id = advisor.addAccount(alias);
        advisor.login(id);
        advisor.moveAccount(id, 0);
        advisor.followPriority();
        assertEquals(id, advisor.selectedAccount().orElseThrow());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh")),
                new Model("other", "Other", List.of("high"))));
        room.chat.open(room);
    }

    private static void click(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow(() -> new AssertionError(id));
        assertTrue(button.path("nativeOnly").asBoolean());
        assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", button.path("x").asInt())
                .put("y", button.path("y").asInt())).path("ok").asBoolean(), id);
    }

    private static void assertConfirmation(ResearchSession room, String label) throws IOException {
        assertTrue(room.approval.showing(), room.chat.hint);
        var c = new StudioCanvas();
        c.g = c.frame.createGraphics();
        try {
            room.approval.paint(c);
            var button = c.find("approval_confirm");
            assertNotNull(button);
            assertTrue(button.nativeOnly());
            int x = button.x(), y = button.y(), w = button.w(), h = button.h();
            // Compare the opaque button face. Drawing twice darkens the shadow at the rounded corners.
            var actual = c.frame.getRGB(x, y + 8, w, h - 16, null, 0, w);
            c.button("expected", label, x, y, w, h, true, true);
            assertArrayEquals(c.frame.getRGB(x, y + 8, w, h - 16, null, 0, w), actual, label);
        } finally {
            c.g.dispose();
        }
    }

    private static void previewAndCancel(ResearchSession room, String label) throws IOException {
        var documents = room.chat.attachments().documents();
        assertFalse(documents.isEmpty());
        String draft = room.chat.input.text();
        click(room, "chat_send");
        assertConfirmation(room, label);
        click(room, "approval_cancel");
        assertFalse(room.chat.busy());
        assertEquals(draft, room.chat.input.text());
        assertEquals(documents, room.chat.attachments().documents());
    }

    private static StudioChatTransport.Approval finishTurn(ResearchSession room) throws InterruptedException {
        assertFalse(room.approval.showing());
        var turn = room.chat.approved;
        assertNotNull(turn, room.chat.hint);
        int before = room.chat.dialogue.turns().size();
        while (room.chat.busy()) {
            room.tick();
            Thread.sleep(5);
        }
        assertEquals(before + 1, room.chat.dialogue.turns().size(), room.chat.hint);
        assertFalse(room.chat.authorized(turn));
        return turn;
    }

    private static void replaceNote(ResearchSession room, ChatDocument replacement) {
        click(room, "chat_attachments");
        click(room, "chat_attach_0");
        click(room, "chat_attach_done");
        room.chat.attachments().add(replacement);
    }

    @Test @Timeout(45)
    void oneNoticeCoversNewChatsAndChangedFilesButEachSendUsesItsOwnSnapshot() throws Exception {
        var sent = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                sent.add(JSON.readTree(exchange.getRequestBody()).toString());
                byte[] reply = """
                        data: {"type":"response.completed","response":{"status":"completed","output":[\
                        {"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"已核对。"}]}]}}

                        """.getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, reply.length);
                exchange.getResponseBody().write(reply);
            }
        });
        server.start();
        try (var room = open(server.getAddress().getPort())) {
            room.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
            signIn(room, "甲");
            var files = room.chat.attachments();
            var note = ChatDocument.text("note.txt", "原始笔记");
            var extra = ChatDocument.text("extra.txt", "补充材料");
            files.add(note);
            files.add(extra);
            room.chatText("比较两份材料。");
            previewAndCancel(room, "继续");
            assertFalse(StudioUsageNotice.known(room.profile));
            click(room, "chat_send");
            assertTrue(sent.isEmpty());
            click(room, "approval_confirm");
            var first = finishTurn(room);
            assertTrue(StudioUsageNotice.known(room.profile));
            assertTrue(sent.getFirst().contains("补充材料"));

            int original = room.chat.dialogue.current();
            click(room, "chat_new");
            room.chat.attachments().add(note);
            room.chat.attachments().add(extra);
            room.chatText("新问题");
            click(room, "chat_send");
            assertNotSame(first, finishTurn(room));
            assertFalse(sent.getLast().contains("比较两份材料"));
            click(room, "chat_history");
            click(room, "chat_pick_" + original);
            room.chatText("继续核对。");
            click(room, "chat_send");
            assertFalse(room.chat.authorized(first));
            assertNotSame(first, finishTurn(room));
            assertTrue(sent.getLast().contains("补充材料"));

            // Re-select an equivalent snapshot, reduce the selection and narrow both access switches.
            click(room, "chat_attachments");
            click(room, "chat_attach_1");
            click(room, "chat_attach_done");
            replaceNote(room, ChatDocument.text(note.title(), note.text(1)));
            click(room, "chat_context");
            click(room, "chat_search");
            room.chatText("只看笔记。");
            click(room, "chat_send");
            finishTurn(room);
            assertTrue(sent.getLast().contains("原始笔记"));
            assertFalse(sent.getLast().contains("补充材料"));
            assertFalse(sent.getLast().contains("继续核对"));

            room.chatText("再看一遍。");
            click(room, "chat_search");
            click(room, "chat_context");
            assertFalse(room.chat.dialogue.needsConsent(room));
            files.add(extra);
            click(room, "chat_send");
            finishTurn(room);
            assertTrue(sent.getLast().contains("补充材料"));
            assertTrue(sent.getLast().contains("继续核对"));
            assertTrue(sent.getLast().contains("web_search"));
            click(room, "chat_context");
            click(room, "chat_attachments");
            click(room, "chat_attach_1");
            click(room, "chat_attach_done");

            replaceNote(room, ChatDocument.text(note.title(), "同名新版"));
            room.chatText("核对最新版。");
            room.chat.dialogue.choice(new Advisor.Choice("other", "high"));
            click(room, "chat_send");
            finishTurn(room);
            assertTrue(sent.getLast().contains("同名新版"));
            assertFalse(sent.getLast().contains("原始笔记"));
            assertEquals("other", JSON.readTree(sent.getLast()).path("model").textValue());

            replaceNote(room, ChatDocument.text("new-name.txt", note.text(1)));
            signIn(room, "乙");
            assertFalse(room.chat.dialogue.needsConsent(room));
            room.chatText("只核对本次笔记。");
            click(room, "chat_send");
            finishTurn(room);
            assertTrue(sent.getLast().contains("new-name.txt"));
            assertFalse(sent.getLast().contains("同名新版"));
            click(room, "chat_context");
            room.chatText("核对前文。");
            previewAndCancel(room, "确认续聊");
            assertEquals(7, sent.size());
        } finally {
            server.stop(0);
        }
    }

    @Test void changingAttachmentsWhileReadingNoticeBlocksThePendingSend() throws Exception {
        try (var room = open()) {
            signIn(room, "甲");
            room.chat.attachments().add(ChatDocument.text("note.txt", "原始材料"));
            room.chatText("请解释附件。");
            click(room, "chat_send");
            room.chat.attachments().add(ChatDocument.text("other.txt", "新材料"));
            click(room, "approval_confirm");
            assertFalse(room.chat.busy());
            assertNull(room.chat.approved);
            assertEquals("请解释附件。", room.chat.input.text());
            assertTrue(room.chat.hint.contains("重新核对"));
            assertTrue(StudioUsageNotice.known(room.profile));
        }
    }

    @Test void actualAccountRebindingStillRequiresExplicitAuthorization() throws IOException {
        try (var room = open()) {
            room.approval.review("改用新账号", "原账号 → 新账号", "材料", true, ignored -> fail());
            assertConfirmation(room, "换号并继续");
        }
    }

    @Test void attachmentDoesNotImplyASwitchOrOverrideHistoryConsent() throws Exception {
        var note = ChatDocument.text("note.txt", "a + b = b + a");
        try (var room = open()) {
            signIn(room, "甲");
            var dialogue = room.chat.dialogue;
            assertTrue(dialogue.completed(room, dialogue.begin(room, "什么是交换律？"), "交换次序不改变结果。"));
            room.chat.attachments().add(note);
            room.chatText("请解释附件中的例子。");
            assertFalse(dialogue.needsConsent(room));
            previewAndCancel(room, "继续");

            signIn(room, "乙");
            assertTrue(dialogue.needsConsent(room));
            assertFalse(dialogue.restored());
            previewAndCancel(room, "确认续聊");
            click(room, "chat_send");
            click(room, "approval_confirm");
            assertConfirmation(room, "继续");
            click(room, "approval_cancel");
            assertFalse(StudioUsageNotice.known(room.profile));
            assertNull(room.chat.approved);
            assertTrue(dialogue.needsConsent(room));
            assertEquals("请解释附件中的例子。", room.chat.input.text());
        }
        try (var room = open()) {
            signIn(room, "丙");
            click(room, "chat_history");
            click(room, "chat_pick_" + room.chat.dialogue.threads().getFirst().id());
            assertTrue(room.chat.dialogue.restored());
            room.chat.attachments().add(note);
            room.chatText("请继续解释。");
            previewAndCancel(room, "确认续聊");
        }
    }
}
