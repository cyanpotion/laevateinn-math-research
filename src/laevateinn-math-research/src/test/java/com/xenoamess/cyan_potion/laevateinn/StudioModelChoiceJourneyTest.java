package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Choice;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
final class StudioModelChoiceJourneyTest {
    private static final String ASTRA = "gpt-6-astra";
    private static final Choice INITIAL = new Choice(ASTRA, "xhigh");
    private HttpServer server;
    private volatile byte[] catalog;
    private ResearchSession room;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                byte[] body = catalog;
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        var id = advisor.addAccount("合成模型目录");
        advisor.login(id);
        assertTrue(advisor.followPriority());
        refresh(ASTRA, "alternate");
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", "settings")).path("ok").asBoolean());
        assertEquals(INITIAL, advisor.resolveChoice(null));
    }

    @AfterEach void close() {
        try {
            if (room != null) room.close();
        } finally {
            if (server != null) server.stop(0);
        }
    }

    private void refresh(String... slugs) throws Exception {
        var body = JSON.createObjectNode();
        var models = body.putArray("models");
        for (var slug : slugs) {
            models.addObject().put("slug", slug).put("display_name", slug).put("visibility", "list")
                    .putArray("supported_reasoning_levels").add("xhigh").add("high");
        }
        catalog = JSON.writeValueAsBytes(body);
        room.advisor.refreshModels();
    }

    private ObjectNode point(String id) {
        var control = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError("Missing " + id + " on " + room.screen));
        return JSON.createObjectNode().put("x", control.path("x").asInt()).put("y", control.path("y").asInt());
    }

    private void click(String... ids) {
        for (String id : ids) assertTrue(room.input("ui_click", point(id)).path("ok").asBoolean(), id);
    }

    private void desktopOnly(String id) {
        var at = point(id);
        assertThrows(IllegalArgumentException.class, () -> room.execute("press", JSON.createObjectNode().put("id", id)));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
    }

    @Test void openingAndDismissingEitherListKeepsTheDefaultAndTheSettingsPage() throws Exception {
        desktopOnly("model");
        desktopOnly("effort");
        click("model");
        assertEquals(INITIAL, room.advisor.resolveChoice(null));
        desktopOnly("choice_1");
        assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE")).path("ok").asBoolean());
        assertFalse(room.picker.showing());
        assertEquals(ResearchSession.Screen.SETTINGS, room.screen);
        click("effort");
        assertTrue(room.picker.showing());
        assertEquals(INITIAL, room.advisor.resolveChoice(null));
        assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", 5).put("y", 5)).path("ok").asBoolean());
        assertFalse(room.picker.showing());
        assertEquals(ResearchSession.Screen.SETTINGS, room.screen);
        assertEquals(INITIAL, room.advisor.resolveChoice(null));
    }

    @Test void changedDefaultsApplyToNewChatsAndKeepBothExistingChoices() throws Exception {
        click("chat");
        var first = room.chat.dialogue.current();
        assertEquals(INITIAL, room.chat.dialogue.choice());
        click("chat_close", "model", "choice_1");
        assertEquals(new Choice("alternate", "xhigh"), room.advisor.resolveChoice(null));
        click("effort", "choice_1");
        var alternate = new Choice("alternate", "high");
        assertEquals(alternate, room.advisor.resolveChoice(null));
        click("chat");
        assertEquals(INITIAL, room.chat.dialogue.choice());
        room.chatText("第一段草稿");
        click("chat_new");
        room.chatText("第二段草稿");
        var second = room.chat.dialogue.current();
        assertNotEquals(first, second);
        assertEquals(alternate, room.chat.dialogue.choice());

        click("chat_close", "model", "choice_0");
        assertEquals(new Choice(ASTRA, "high"), room.advisor.resolveChoice(null));
        click("effort", "choice_0");
        assertEquals(INITIAL, room.advisor.resolveChoice(null));
        click("chat");
        assertEquals(alternate, room.chat.dialogue.choice());
        click("chat_history", "chat_pick_" + first);
        assertEquals(INITIAL, room.chat.dialogue.choice());
        click("chat_history", "chat_pick_" + second);
        assertEquals(alternate, room.chat.dialogue.choice());
    }

    @Test void aRemovedModelRequiresAnExplicitReplacementBeforeChoosingAnEffort() throws Exception {
        click("model", "choice_1");
        refresh(ASTRA);
        click("effort");
        assertFalse(room.picker.showing());
        assertEquals("alternate", room.advisor.model());
        assertTrue(room.message.contains("选择模型"), room.message);
        click("model", "choice_0", "effort", "choice_1");
        assertEquals(new Choice(ASTRA, "high"), room.advisor.resolveChoice(null));
    }

    @Test void aPagedListKeepsTheCatalogIndex() throws Exception {
        refresh(ASTRA, "a", "b", "c", "d", "e", "f", "g", "h", "i", "j");
        click("model", "choice_next");
        assertEquals(INITIAL, room.advisor.resolveChoice(null));
        click("choice_10");
        assertEquals(new Choice("j", "xhigh"), room.advisor.resolveChoice(null));
        click("model", "choice_prev", "choice_0");
        assertEquals(INITIAL, room.advisor.resolveChoice(null));
    }

    @Test void aFreshLoginCannotReuseTheOldMenuWithAnIdenticalCatalog() throws Exception {
        var owner = room.advisor.selectedAccount().orElseThrow();
        var before = room.advisor.listModels();
        click("model");
        room.advisor.login(owner);
        room.advisor.selectAccount(owner);
        assertEquals(before, room.advisor.listModels());
        click("choice_1");
        assertFalse(room.picker.showing());
        assertTrue(room.message.contains("重新选择"), room.message);
        assertEquals(INITIAL, room.advisor.resolveChoice(null));
    }

    @Test void aRefreshInvalidatesOpenRowsEvenWhenTheOldChoiceIsStillValid() throws Exception {
        click("model");
        refresh(ASTRA, "replacement", "alternate");
        click("choice_1");
        assertFalse(room.picker.showing());
        assertTrue(room.message.contains("重新选择"), room.message);
        assertEquals(INITIAL, room.advisor.resolveChoice(null));
        click("model", "choice_1");
        var replacement = new Choice("replacement", "xhigh");
        assertEquals(replacement, room.advisor.resolveChoice(null));

        click("effort");
        refresh(ASTRA, "alternate", "replacement");
        click("choice_1");
        assertFalse(room.picker.showing());
        assertTrue(room.message.contains("重新选择"), room.message);
        assertEquals(replacement, room.advisor.resolveChoice(null));
    }
}
