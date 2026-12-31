package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Choice;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(40)
final class StudioChatModelRestartTest {
    @TempDir Path home;
    private HttpServer server;
    private record Request(String authorization, JsonNode body) { }
    private final List<Request> requests = new CopyOnWriteArrayList<>();

    @BeforeEach void start() throws Exception {
        StudioUsageNotice.remember(profile());
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            try (exchange) {
                String reply;
                if (exchange.getRequestURI().getPath().endsWith("/models")) {
                    reply = """
                            {"models":[{"slug":"gpt-6-astra","display_name":"Default","visibility":"list"},
                            {"slug":"math+proof","display_name":"Proof","visibility":"list",
                             "supported_reasoning_levels":["high+"]},
                            {"slug":"broken\\nprivate-marker","display_name":"Invalid","visibility":"list"},
                            {"slug":"sk-private-marker","display_name":"Sensitive","visibility":"list"}]}
                            """;
                } else {
                    requests.add(new Request(exchange.getRequestHeaders().getFirst("Authorization"),
                            JSON.readTree(exchange.getRequestBody())));
                    reply = """
                            data: {"type":"response.completed","response":{"status":"completed","output":[
                            data: {"type":"message","role":"assistant","status":"completed","content":[
                            data: {"type":"output_text","text":"回答%d"}]}]}}

                            """.formatted(requests.size());
                }
                byte[] bytes = reply.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
    }

    @AfterEach void stop() { server.stop(0); }

    private Path profile() { return home.resolve("profile"); }

    private ResearchSession open(String alias) throws Exception {
        var advisor = SyntheticAdvisor.open(home, profile(), server.getAddress().getPort());
        var room = new ResearchSession(home, profile(), false, advisor);
        room.accounts.refresh.close();
        room.execution.save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
        UUID owner = advisor.profiles().stream().filter(p -> alias.equals(p.alias())).map(p -> p.id())
                .findFirst().orElse(null);
        advisor.login(owner == null ? advisor.addAccount(alias) : owner);
        advisor.followPriority();
        advisor.refreshModels();
        room.chat.open(room);
        return room;
    }

    private static void click(ResearchSession room, String id) {
        var control = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen));
        var point = JSON.createObjectNode().put("x", control.get("x").asInt()).put("y", control.get("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }

    private void send(ResearchSession room, String question, boolean preview) throws Exception {
        int before = requests.size();
        assertEquals(preview, room.chat.dialogue.needsConsent(room));
        room.chatText(question);
        click(room, "chat_send");
        if (preview) {
            assertTrue(room.approval.showing());
            assertEquals(before, requests.size());
            click(room, "approval_confirm");
        }
        assertTrue(room.chat.busy(), room.chat.hint);
        while (room.chat.busy()) {
            room.tick();
            Thread.sleep(5);
        }
        assertEquals(before + 1, requests.size());
        assertEquals("Bearer synthetic-" + room.advisor.selectedAccount().orElseThrow(),
                requests.getLast().authorization());
        assertEquals("回答" + requests.size(), room.chat.dialogue.turns().getLast().answer());
    }

    private static void restore(ResearchSession room) {
        click(room, "chat_history");
        click(room, "chat_pick_" + room.chat.dialogue.threads().getFirst().id());
    }

    @Test void newCatalogChoiceAndEveryApprovedRoleSurviveAnotherRestartAndLoginChange() throws Exception {
        try (var room = open("甲")) {
            send(room, "初问", false);
        }
        try (var room = open("乙")) {
            restore(room);
            click(room, "chat_model");
            click(room, "choice_1");
            send(room, "换号追问", true);
            assertEquals("math+proof", requests.getLast().body().path("model").asText());
            assertEquals("high+", requests.getLast().body().at("/reasoning/effort").asText());
        }
        try (var room = open("甲")) {
            restore(room);
            assertEquals(2, room.chat.dialogue.turns().size());
            assertEquals(new Choice("math+proof", "high+"), room.chat.dialogue.choice());
            send(room, "再次追问", true);
            assertEquals(JSON.readTree("""
                    [{"role":"user","content":"初问"},{"role":"assistant","content":"回答1"},
                     {"role":"user","content":"换号追问"},{"role":"assistant","content":"回答2"},
                     {"role":"user","content":"再次追问"}]
                    """), requests.getLast().body().path("input"));
        }
        try (var room = open("甲")) {
            restore(room);
            send(room, "同一账号继续", false);
            var input = requests.getLast().body().path("input");
            assertEquals(7, input.size());
            assertEquals("换号追问", input.at("/2/content").asText());
            assertEquals("回答3", input.at("/5/content").asText());
        }
    }

    @Test void explicitlyPickingTheDisplayedFallbackSavesItWithoutAnotherMessage() throws Exception {
        try (var room = open("甲")) {
            send(room, "待恢复的问题", false);
            click(room, "chat_model");
            click(room, "choice_3");
        }
        var fallback = new Choice("gpt-6-astra", "xhigh");
        try (var room = open("甲")) {
            restore(room);
            assertEquals(fallback, room.chat.dialogue.choice());
            click(room, "chat_search");
        }
        var before = StudioChatArchive.decode(ProfileFiles.readChats(profile()).orElseThrow()).getFirst();
        assertNull(before.choice());
        assertFalse(before.autoSearch());
        try (var room = open("甲")) {
            restore(room);
            click(room, "chat_model");
            click(room, "choice_0");
        }
        var after = StudioChatArchive.decode(ProfileFiles.readChats(profile()).orElseThrow()).getFirst();
        assertEquals(fallback, after.choice());
        assertEquals(before.turns(), after.turns());
        assertFalse(after.autoSearch());
        assertEquals(1, requests.size());
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3})
    void unsafeCatalogPreferenceCannotPreventAnotherConversationFromBeingDeleted(int index) throws Exception {
        try (var room = open("甲")) {
            send(room, "删除这段", false);
            click(room, "chat_new");
            send(room, "保留这段", false);
        }
        try (var room = open("甲")) {
            restore(room);
            var dialogue = room.chat.dialogue;
            click(room, "chat_model");
            click(room, "choice_" + index);
            assertTrue(dialogue.choice().slug().contains("private-marker"));
            assertTrue(dialogue.select(dialogue.threads().getLast().id()));
            dialogue.remove();
        }
        byte[] saved = ProfileFiles.readChats(profile()).orElseThrow();
        String disk = new String(saved, UTF_8);
        assertFalse(disk.contains("删除这段"));
        assertFalse(disk.contains("private-marker"));
        try (var room = open("乙")) {
            restore(room);
            assertEquals(1, room.chat.dialogue.threadCount());
            assertEquals("保留这段", room.chat.dialogue.turns().getFirst().question());
            assertTrue(room.chat.storageNotice().contains("模型"));
        }
        assertArrayEquals(saved, ProfileFiles.readChats(profile()).orElseThrow());
        try (var room = open("乙")) {
            restore(room);
            assertTrue(room.chat.storageNotice().contains("模型"));
            send(room, "继续", true);
            assertFalse(requests.getLast().body().toString().contains("private-marker"));
            assertEquals("gpt-6-astra", requests.getLast().body().path("model").asText());
        }
    }
}
