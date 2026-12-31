package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioTopicApprovalTest {
    private static final String FOCUS = "随机树的叶子数";
    private ResearchSession room;
    private Path bindings;
    private UUID owner;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        Path profile = home.resolve("player");
        bindings = profile.resolve("send-accounts.json");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        room = new ResearchSession(home, profile, false, advisor);
        room.execution.save(StudioExecution.Feature.DRAW, StudioExecution.Mode.DIRECT);
        owner = advisor.addAccount("合成账号");
        advisor.login(owner);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
        room.execute("press", JSON.createObjectNode().put("id", "pool"));
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private JsonNode control(String id) {
        return room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").textValue())).findFirst().orElse(null);
    }

    private ObjectNode coordinates(String id) {
        var button = control(id);
        assertNotNull(button, () -> id + " " + room.message);
        assertTrue(button.path("nativeOnly").asBoolean(), id);
        return JSON.createObjectNode().put("x", button.get("x").intValue()).put("y", button.get("y").intValue());
    }

    private void click(String id) {
        assertTrue(room.input("ui_click", coordinates(id)).path("ok").asBoolean(), () -> id + " " + room.message);
    }

    private void requestTen() {
        // Supply only the focus. The usage notice still goes through the game's own buttons.
        room.approval.bind((title, initial, accept) -> {
            assertTrue(title.contains("综合池") && title.contains("选题要求"), title);
            accept.accept(FOCUS);
        });
        room.editor = room.approval;
        room.execute("press", JSON.createObjectNode().put("id", "deck_draw"));
        click("draw_10");
        assertUsageNotice();
    }

    private void assertUsageNotice() {
        assertTrue(room.approval.showing(), () -> room.message);
        assertFalse(room.researchInProgress());
        assertNull(control("draw_10"));
        assertNull(control("approval_back"));
        assertNull(control("approval_next"));
        assertNotEquals(coordinates("approval_confirm"), coordinates("approval_cancel"));
    }

    @Test void customCountKeepsEachPoolAndDoesNotSendTheQuantityAsPartOfTheFocus() throws Exception {
        record Prompt(String title, String text, Consumer<String> accept) {}
        var prompts = new ArrayDeque<Prompt>();
        room.editor = (title, text, accept) -> prompts.add(new Prompt(title, text, accept));
        room.execute("press", JSON.createObjectNode().put("id", "deck_draw"));
        String focus = FOCUS + "\n排除已收录题目";
        for (var pool : StudioDrawPool.values()) {
            assertEquals(pool, room.drawPool);
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", coordinates("draw_custom")));
            click("draw_custom");
            var form = prompts.remove();
            assertTrue(form.title().contains(pool.label + "池"));
            assertTrue(form.title().contains("首行填目标张数"));
            for (String bad : List.of("0", "-3", "1.5", "2147483648", "三题")) {
                String invalid = bad + "\n" + focus;
                form.accept().accept(invalid);
                form = prompts.remove();
                assertTrue(form.title().contains("首行张数无效"));
                assertEquals(invalid, form.text());
            }
            form.accept().accept(" １０１ \r\n" + focus);
            var preview = prompts.remove();
            assertTrue(preview.title().contains("选题方向、目标张数 · "), preview.title());
            var input = JSON.readTree(preview.text().lines().toList().getLast());
            assertEquals(101, input.required("count").intValue());
            assertEquals(pool.focus(focus), input.required("focus").textValue());
            assertTrue(prompts.isEmpty());
            assertFalse(room.drawing());
            assertTrue(Files.notExists(bindings));
            room.execute("press", JSON.createObjectNode().put("id", "draw_pool_next"));
        }
    }

    @Test void customCountAloneOpensTheUsageNoticeAndCancelSpendsNothing() throws Exception {
        room.nativeEditor();
        room.execute("press", JSON.createObjectNode().put("id", "deck_draw"));
        click("draw_custom");
        assertTrue(room.formOpen());
        byte[] mask = room.screenshot();
        room.chatText("17");
        click("form_confirm");
        assertFalse(room.formOpen());
        assertUsageNotice();
        assertArrayEquals(mask, room.screenshot());
        assertNull(control("draw_custom"));
        click("approval_cancel");
        assertFalse(StudioUsageNotice.known(room.profile));
        assertNotNull(control("draw_custom"));
        assertFalse(room.researchInProgress());
        assertTrue(room.notebook.topics().batches().isEmpty());
        assertTrue(Files.notExists(bindings));
    }

    @Test void topicHistoryStaysLocalWhenCancellingTheSinglePageNotice() throws Exception {
        room.execute("add_topic", JSON.createObjectNode().put("title", "Existing tree question")
                .put("question", "Count the leaves of a labelled tree."));
        var before = room.notebook.topics().inventory();
        requestTen();
        var state = room.state().toString();
        assertFalse(state.contains(FOCUS) || state.contains("Existing tree question"));
        assertThrows(IllegalArgumentException.class, () -> room.execute("add_topic",
                JSON.createObjectNode().put("title", "New question").put("question", "Count the edges.")));
        room.nativeCapture(() -> fail("Topic history must stay out of automation screenshots"));
        assertTrue(room.screenshot().length > 0);
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", coordinates("approval_cancel")));
        assertUsageNotice();
        click("approval_cancel");
        assertFalse(room.approval.showing());
        assertNotNull(control("draw_10"));
        assertFalse(room.researchInProgress());
        assertTrue(Files.notExists(bindings));
        assertEquals(before, room.notebook.topics().inventory());
    }

    @Test void signingInAgainUnderTheSameRegistrationStopsThePendingDraw() throws Exception {
        requestTen();
        var confirm = coordinates("approval_confirm");
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", confirm));
        assertTrue(room.approval.showing());
        room.advisor.login(owner);
        click("approval_confirm");
        assertFalse(room.approval.showing());
        assertTrue(room.message.contains("未发送"), () -> room.message);
        assertFalse(room.researchInProgress());
        assertTrue(Files.notExists(bindings));
    }

    @Test void acceptingUsageDoesNotAuthorizeSharingTopicHistoryWithAnotherAccount() throws Exception {
        var previous = room.advisor.addAccount("原账号");
        Files.writeString(bindings, JSON.createObjectNode().put("topics", previous.toString()).toString());
        var before = Files.readAllBytes(bindings);
        requestTen();
        var first = coordinates("approval_confirm");
        assertTrue(room.input("ui_click", first).path("ok").asBoolean());
        assertTrue(StudioUsageNotice.known(room.profile));
        assertTrue(room.approval.showing(), () -> room.message);
        assertNotEquals(first, coordinates("approval_confirm"));
        // A double click on the usage notice must not authorize the new account.
        assertTrue(room.input("ui_click", first).path("ok").asBoolean());
        assertTrue(room.approval.showing());
        assertFalse(room.researchInProgress());
        click("approval_cancel");
        assertFalse(room.approval.showing());
        assertFalse(room.researchInProgress());
        assertArrayEquals(before, Files.readAllBytes(bindings));
    }
}
