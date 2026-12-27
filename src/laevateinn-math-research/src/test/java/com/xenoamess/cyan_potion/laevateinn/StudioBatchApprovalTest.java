package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicQueue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Local input on the in-game approval panel. The model catalog is synthetic and no scheduler is started. */
final class StudioBatchApprovalTest {
    private ResearchSession room;
    private UUID owner;

    @BeforeEach void openQueue(@TempDir Path home) throws Exception {
        Path rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        Files.writeString(rules.resolve("opening.md"), "Check all assumptions.");
        Path profile = home.resolve("player");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        room = new ResearchSession(home, profile, false, advisor);
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        owner = advisor.addAccount("合成队列账号");
        advisor.login(owner);
        selectPreferred(owner);
        press("pool");
        add("Binary tree leaves", "How many leaves can a binary tree of height seven have?");
        add("Polygon tilings", "Which polygons tile the plane by translations?");
        press("queue_open");
        press("queue_add_all");
        assertEquals(2, room.queue.size());
        click("queue_start");
        assertTrue(room.approval.showing(), () -> room.message);
    }

    private void selectPreferred(UUID id) {
        room.advisor.followPriority();
        assertEquals(id, room.advisor.selectedAccount().orElseThrow());
        var selected = room.advisor.profiles().stream().filter(p -> p.selected()).findFirst().orElseThrow();
        room.advisor.seedModels(selected, List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    @Test void pagingAndCancellingLeaveBothCardsWaitingForApproval() throws IOException {
        var store = new TopicQueue(room.profile, room.collection);
        var before = store.read();
        assertFalse(visible("queue_start"));
        assertFalse(visible("approval_back"));
        click("approval_next");
        click("approval_back");
        assertFalse(visible("approval_back"));
        readToEnd();
        var confirm = point("approval_confirm");
        assertThrows(IllegalArgumentException.class, () -> press("approval_confirm"));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", confirm));
        assertTrue(room.approval.showing());
        click("approval_cancel");
        assertUnbound();
        assertEquals(before, store.read());
        assertTrue(visible("queue_start"));
    }

    @Test void anotherWindowReorderingTheQueueInvalidatesThePreviewBeforeBinding() throws IOException {
        var other = new TopicQueue(room.profile, room.collection);
        var before = other.read();
        var changed = other.replace(before, before.entries().reversed());
        readToEnd();
        click("approval_confirm");
        assertUnbound();
        assertEquals(changed, other.read());

        press("queue_refresh");
        click("queue_start");
        readToEnd();
        click("approval_confirm");
        var ids = room.cards.reversed().stream().map(Notebook::paperId).toList();
        assertEquals(ids, room.queue.approvedPapers());
        for (String id : ids) assertEquals(owner, room.consent.binding(id));
    }

    @Test void anotherLoginCannotInheritTheDisplayedAuthorization() throws Exception {
        var other = room.advisor.addAccount("另一合成账号");
        room.advisor.login(other);
        room.advisor.moveAccount(other, 0);
        selectPreferred(other);
        readToEnd();
        click("approval_confirm");
        assertUnbound();
    }

    private void assertUnbound() throws IOException {
        assertFalse(room.approval.showing());
        assertTrue(room.queue.showing());
        assertFalse(room.queue.active());
        assertTrue(room.queue.approvedPapers().isEmpty());
        assertEquals(0, room.delegatedPapers());
        assertTrue(room.notebook.store().list().isEmpty());
        assertTrue(Files.notExists(room.profile.resolve("send-accounts.json")));
    }

    private void add(String title, String question) {
        assertTrue(room.execute("add_topic", JSON.createObjectNode().put("title", title).put("question", question))
                .path("ok").asBoolean());
    }

    private void press(String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private boolean visible(String id) {
        return room.state().path("controls").valueStream().anyMatch(c -> id.equals(c.path("id").textValue()));
    }

    private ObjectNode point(String id) {
        var control = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").textValue())).findFirst()
                .orElseThrow(() -> new AssertionError("Missing control " + id));
        assertTrue(control.path("nativeOnly").asBoolean(), id);
        return JSON.createObjectNode().put("x", control.get("x").asInt()).put("y", control.get("y").asInt());
    }

    private void readToEnd() {
        for (int page = 1; visible("approval_next"); page++) {
            assertTrue(page < 20, "The two-card preview did not reach the final page");
            click("approval_next");
        }
    }

    private void click(String id) {
        assertTrue(room.input("ui_click", point(id)).path("ok").asBoolean(), () -> id + " " + room.message);
    }
}
