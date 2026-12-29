package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the desktop preview with synthetic registrations and no network service. */
final class StudioChatAttachmentApprovalTest {
    @TempDir Path home;

    private ResearchSession open() throws IOException {
        Path profile = home.resolve("profile");
        var room = new ResearchSession(home, profile, false, SyntheticAdvisor.open(home, profile, 0));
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
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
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

    @Test void actualAccountRebindingStillRequiresExplicitAuthorization() throws IOException {
        try (var room = open()) {
            room.approval.review("改用新账号", "原账号 → 新账号", "材料", true, ignored -> fail());
            assertConfirmation(room, "确认换号并授权");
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
            previewAndCancel(room, "确认发送");

            signIn(room, "乙");
            assertTrue(dialogue.needsConsent(room));
            assertFalse(dialogue.restored());
            previewAndCancel(room, "确认续聊");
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
