package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

/** Headless room using the desktop form binding, local text events and the real rendered controls. */
final class StudioFormJourneyTest {
    private ResearchSession room;

    @BeforeEach void open(@TempDir Path home) throws IOException {
        Path profile = home.resolve("player");
        room = new ResearchSession(home, profile, false, SyntheticAdvisor.open(home, profile, 0));
        room.nativeEditor();
        room.nativeCapture(() -> fail("Private forms must not read the desktop framebuffer"));
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    @Test void handwrittenCardUsesTheLocalSelectionAndBlocksUnderlyingPoolCommands() throws IOException {
        click("pool");
        var trash = point("deck_tab_trash");
        openForm("add");
        byte[] mask = room.screenshot();
        assertTrue(mask.length > 0);
        room.chatText("二叉树的根");
        room.chatKey(GLFW_KEY_LEFT, GLFW_MOD_SHIFT);
        room.chatCodePoint('叶');
        room.chatKey(GLFW_KEY_ENTER, 0);
        room.chatText("待补充");

        // Drag from the end of the short second line to its beginning, releasing outside the field.
        var field = point("form_input");
        int y = field.path("y").asInt();
        assertTrue(room.input("ui_click", field).path("ok").asBoolean());
        room.hover(0, y);
        room.nativeRelease(0, y);
        room.hover(0, 0);
        String question = "高度为七的二叉树最多有多少个叶结点？";
        room.chatText(question);
        var confirm = point("form_confirm");
        var filter = JSON.createObjectNode().put("conditions", "来源=手录");
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", trash));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", confirm));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_key", JSON.createObjectNode().put("key", "ESCAPE")));
        assertThrows(IllegalArgumentException.class, () -> room.execute("filter_topics", filter));
        assertThrows(IllegalArgumentException.class, () -> room.execute("add_topic",
                JSON.createObjectNode().put("title", "Trees").put("question", "Count the edges.")));
        assertTrue(room.formOpen());
        assertFalse(room.state().toString().contains(question));
        assertArrayEquals(mask, room.screenshot());
        assertTrue(room.notebook.topics().cards().isEmpty());

        room.chatKey(GLFW_KEY_ENTER, GLFW_MOD_CONTROL);
        assertFalse(room.textOpen());
        var cards = room.notebook.topics().cards();
        assertEquals(1, cards.size());
        assertTrue(cards.getFirst().manual());
        assertEquals("二叉树的叶", cards.getFirst().title());
        assertEquals(question, cards.getFirst().question());
        assertTrue(room.execute("filter_topics", filter).path("ok").asBoolean());
        assertEquals(1, room.state().path("cards").asInt());
    }

    @Test void confirmingTheDrawFocusOpensASeparatePrivateApprovalWithoutStartingADraw() throws Exception {
        room.execution.save(StudioExecution.Feature.DRAW, StudioExecution.Mode.DIRECT);
        var owner = room.advisor.addAccount("合成账号");
        room.advisor.login(owner);
        room.advisor.followPriority();
        room.advisor.seedModels(room.advisor.profiles().getFirst(),
                List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
        click("pool");
        click("deck_draw");
        openForm("draw_10");
        int firstScope = room.textScope();
        room.chatKey(GLFW_KEY_ESCAPE, 0);
        assertFalse(room.formOpen());
        assertFalse(room.approval.showing());

        openForm("draw_10");
        assertNotEquals(firstScope, room.textScope());
        String focus = "平面图的生成树计数";
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText(focus);
        byte[] mask = room.screenshot();
        assertFalse(room.state().toString().contains(focus));
        room.chatKey(GLFW_KEY_ENTER, GLFW_MOD_CONTROL);
        assertFalse(room.textOpen());
        assertTrue(room.approval.showing(), () -> room.message);
        assertArrayEquals(mask, room.screenshot());
        assertFalse(room.researchInProgress());
        click("approval_cancel");
        assertFalse(room.approval.showing());
        assertTrue(Files.notExists(room.profile.resolve("send-accounts.json")));
        assertTrue(room.notebook.topics().cards().isEmpty());
    }

    @Test void identityChangesRequireLocalConfirmationAndEscapeProtectsAnUnsavedReplacement() throws IOException {
        var book = new IdentityBook(room.profile);
        click("settings");
        openForm("identity");
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText("本机甲");
        int aliasScope = room.textScope();
        room.chatKey(GLFW_KEY_TAB, 0);
        assertNotEquals(aliasScope, room.textScope());
        room.chatText("林星");
        room.chatKey(GLFW_KEY_ENTER, 0);
        room.chatText("Test Alpha");
        click("form_tab_1");
        click("form_corresponding_1");
        click("form_tab_0");
        assertTrue(book.aliases().isEmpty());
        assertFalse(room.state().toString().contains("Test Alpha"));
        byte[] mask = room.screenshot();
        click("form_confirm");
        assertEquals(List.of("本机甲"), book.aliases());
        String saved = book.template();
        assertTrue(saved.contains("英文署名=Test Alpha"));
        assertTrue(saved.contains("原文姓名=林星"));
        assertTrue(saved.contains("通信作者=是"));

        openForm("identity");
        assertArrayEquals(mask, room.screenshot());
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText("未确认");
        room.chatKey(GLFW_KEY_ESCAPE, 0);
        assertTrue(room.formOpen());
        assertThrows(IllegalArgumentException.class, () -> room.execute("press",
                JSON.createObjectNode().put("id", "form_cancel")));
        click("form_discard");
        assertFalse(room.formOpen());
        assertEquals(saved, book.template());
        assertEquals(List.of("本机甲"), book.aliases());
    }

    @Test void firstVisitOpensAtNicknameAndLetsThePlayerContinueWithoutRepeatingTheInvitation(@TempDir Path fresh)
            throws IOException {
        room.close();
        var home = Files.createDirectories(fresh.resolve("game"));
        var profile = fresh.resolve("player");
        room = StudioPrologue.openDesktop(home, profile);
        room.nativeEditor();
        assertEquals(ResearchSession.Screen.PROLOGUE, room.screen);
        assertThrows(IllegalArgumentException.class, () -> room.execute("press",
                JSON.createObjectNode().put("id", "identity")));
        click("identity");
        point("form_nickname");
        room.chatText("小林");
        assertFalse(room.state().toString().contains("小林"));
        room.chatKey(GLFW_KEY_ENTER, GLFW_MOD_CONTROL);
        assertFalse(room.formOpen());
        assertEquals(ResearchSession.Screen.PROLOGUE, room.screen);
        assertTrue(new IdentityBook(profile).template().contains("昵称=小林"));
        assertFalse(room.inviteIdentity);
        click("prologue_skip");
        point("post");
        room.close();
        room = StudioPrologue.openDesktop(home, profile);
        room.nativeEditor();
        assertEquals(ResearchSession.Screen.ROOM, room.screen);
        assertFalse(room.inviteIdentity);
        click("settings");
        openForm("identity");
    }

    @Test void skippingIdentityAllowsLocalPlayAndKeepsTheRoomShortcut() {
        openForm("identity");
        room.chatKey(GLFW_KEY_ESCAPE, 0);
        assertFalse(room.formOpen());
        click("pool");
        click("room");
        point("identity");
        assertTrue(room.inviteIdentity);
    }

    private void openForm(String id) {
        click(id);
        assertTrue(room.formOpen(), () -> id + " " + room.message);
        assertTrue(room.textOpen());
        var state = room.state();
        assertTrue(state.path("shortcuts").isEmpty());
        assertTrue(state.path("controls").valueStream().allMatch(c ->
                c.path("nativeOnly").asBoolean() && c.path("id").asText().startsWith("form_")));
        point(id.equals("identity") ? "form_alias" : "form_input");
    }

    private ObjectNode point(String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst()
                .orElseThrow(() -> new AssertionError("Missing control " + id));
        return JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
    }

    private void click(String id) {
        var at = point(id);
        assertTrue(room.input("ui_click", at).path("ok").asBoolean(), () -> id + " " + room.message);
        room.nativeRelease(at.get("x").intValue(), at.get("y").intValue());
    }
}
