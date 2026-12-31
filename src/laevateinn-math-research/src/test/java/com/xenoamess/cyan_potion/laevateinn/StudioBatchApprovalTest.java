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

/** Local queue input with a synthetic account. No model is contacted. */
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
        assertUnbound();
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

    @Test void aLocalClickStartsOnceAndASecondClickAtTheSamePositionCannotPauseIt() throws IOException {
        var store = new TopicQueue(room.profile, room.collection);
        var before = store.read();
        var start = point("queue_start");
        assertThrows(IllegalArgumentException.class, () -> press("queue_start"));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", start));
        assertUnbound();
        confirmFirstStart();
        assertFalse(room.approval.showing());
        assertTrue(room.queue.active(), () -> room.message);
        assertFalse(visible("queue_start"));
        assertTrue(visible("queue_pause"));
        assertFalse(visible("approval_confirm"));
        var scheduled = room.queue.approvedPapers();
        assertEquals(2, scheduled.size());
        for (var id : scheduled) assertEquals(owner, room.consent.binding(id));
        room.input("ui_click", start);
        assertEquals(scheduled, room.queue.approvedPapers());
        assertEquals(before, store.read());
        press("queue_pause");
        assertTrue(visible("queue_start"));
        assertFalse(room.queue.active());
        click("queue_start");
        assertFalse(room.approval.showing());
        assertEquals(scheduled, room.queue.approvedPapers());
    }

    @Test void cancellingFirstUseKeepsTheSelectionUnboundAndAsksAgainOnStart() throws IOException {
        var store = new TopicQueue(room.profile, room.collection);
        var before = store.read();
        click("queue_start");
        assertTrue(room.approval.showing());
        assertTrue(visible("approval_confirm"));
        assertTrue(visible("approval_cancel"));
        assertFalse(visible("approval_next") || visible("approval_back"));
        assertThrows(IllegalArgumentException.class, () -> press("approval_confirm"));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point("approval_confirm")));
        room.tick();
        assertIdle();
        click("approval_cancel");
        room.tick();
        assertUnbound();
        assertEquals(before, store.read());
        assertFalse(StudioUsageNotice.known(room.profile));
        confirmFirstStart();
        assertEquals(2, room.queue.approvedPapers().size());
    }

    @Test void aQueueWithNoEligibleTopicDoesNotNeedAUsageNotice() throws IOException {
        room.notebook.topics().rememberShelf(room.cards.stream().map(card -> card.question()).toList());
        click("queue_start");
        assertUnbound();
        assertTrue(room.message.contains("没有可开始的新题卡"), () -> room.message);
        assertFalse(StudioUsageNotice.known(room.profile));
    }

    @Test void confirmingUsageCannotAdoptAQueueReorderedWhileTheNoticeWasOpen() throws IOException {
        var other = new TopicQueue(room.profile, room.collection);
        var before = other.read();
        click("queue_start");
        var changed = other.replace(before, before.entries().reversed());
        click("approval_confirm");
        room.tick();
        assertUnbound();
        assertEquals(changed, other.read());
        assertTrue(StudioUsageNotice.known(room.profile));
    }

    @Test void confirmingUsageCannotBindTheQueueToANewLogin() throws Exception {
        click("queue_start");
        var other = room.advisor.addAccount("另一合成账号");
        room.advisor.login(other);
        room.advisor.moveAccount(other, 0);
        selectPreferred(other);
        click("approval_confirm");
        room.tick();
        assertUnbound();
    }

    @Test void anotherWindowReorderingTheQueueInvalidatesTheDisplayedSelectionBeforeBinding() throws IOException {
        var other = new TopicQueue(room.profile, room.collection);
        var before = other.read();
        var changed = other.replace(before, before.entries().reversed());
        click("queue_start");
        assertUnbound();
        assertEquals(changed, other.read());
        press("queue_refresh");
        confirmFirstStart();
        var ids = room.cards.reversed().stream().map(Notebook::paperId).toList();
        assertEquals(ids, room.queue.approvedPapers());
        for (String id : ids) assertEquals(owner, room.consent.binding(id));
    }

    @Test void loginAndRefreshingTheSelectionCannotStartTheQueue() throws Exception {
        var other = room.advisor.addAccount("另一合成账号");
        room.advisor.login(other);
        room.advisor.moveAccount(other, 0);
        selectPreferred(other);
        press("queue_refresh");
        room.tick();
        assertUnbound();
        confirmFirstStart();
        assertTrue(room.queue.active());
        for (String id : room.queue.approvedPapers()) assertEquals(other, room.consent.binding(id));
    }

    @Test void changingTheOwnerInAnotherWindowBeforeOpeningStopsThisBatch() throws Exception {
        confirmFirstStart();
        String id = room.queue.approvedPapers().getFirst();
        var index = room.profile.resolve("send-accounts.json");
        var changed = ((ObjectNode) JSON.readTree(index.toFile())).put(id, UUID.randomUUID().toString());
        Files.write(index, JSON.writeValueAsBytes(changed));
        room.tick();
        assertFalse(room.queue.active());
        assertTrue(room.notebook.store().list().isEmpty());
        assertEquals(changed, JSON.readTree(index.toFile()));
    }

    private void confirmFirstStart() throws IOException {
        assertFalse(StudioUsageNotice.known(room.profile));
        click("queue_start");
        assertTrue(room.approval.showing(), () -> room.message);
        assertIdle();
        click("approval_confirm");
        assertTrue(StudioUsageNotice.known(room.profile));
    }

    private void assertUnbound() throws IOException {
        assertFalse(room.approval.showing());
        assertIdle();
    }

    private void assertIdle() throws IOException {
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

    private void click(String id) {
        assertTrue(room.input("ui_click", point(id)).path("ok").asBoolean(), () -> id + " " + room.message);
    }
}
