package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER;

/** Local desktop input and headless rendering against a synthetic, loopback-only account. */
@Timeout(45)
final class StudioDirectQuestionsTest {
    private static final String ASK = """
            {"questions":[{"id":"example","header":"Case","question":"Which tree?",
                           "options":[{"label":"Singleton","description":"Start small"}]}]}
            """;

    private static void click(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen));
        if (id.startsWith("questions_")) assertTrue(button.path("nativeOnly").asBoolean());
        int x = button.path("x").asInt(), y = button.path("y").asInt();
        assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y)).path("ok").asBoolean());
        room.nativeRelease(x, y);
    }

    @ParameterizedTest @CsvSource({"en,false", "zh-CN,false", "en,true", "zh-CN,true"})
    void explicitAnswerStaysInTheApprovedConversation(String language, boolean inline, @TempDir Path home) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var posts = new ConcurrentLinkedQueue<JsonNode>();
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                posts.add(JSON.readTree(exchange.getRequestBody()));
                var event = JSON.createObjectNode().put("type", "response.completed");
                var item = event.putObject("response").put("status", "completed")
                        .putArray("output").addObject().put("status", "completed");
                if (posts.size() == 1) {
                    item.put("type", "function_call").put("namespace", "message_user")
                            .put("name", "request_user_input").put("call_id", "local").put("arguments", ASK);
                } else {
                    item.put("type", "message").put("role", "assistant").putArray("content")
                            .addObject().put("type", "output_text").put("text", "No edges.");
                }
                byte[] data = ("data: " + event + "\n\n").getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, data.length);
                exchange.getResponseBody().write(data);
            }
        });
        server.start();
        var profile = home.resolve("profile");
        StudioUsageNotice.remember(profile);
        new StudioExecution(profile).save(StudioExecution.Feature.CHAT, StudioExecution.Mode.DIRECT);
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        try (var room = new ResearchSession(home, profile, true, advisor)) {
            room.accounts.refresh.close();
            room.language.texts().setLanguage(language);
            assertTrue(room.language.texts().get("questions.directPrivate").contains("en".equals(language)
                    ? "private" : "私人"));
            var owner = advisor.addAccount("Synthetic");
            advisor.login(owner);
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("test", "Test", List.of("high"))));
            advisor.select("test", "high");
            click(room, "chat");
            room.chatText("A finite tree");
            room.chatKey(GLFW_KEY_ENTER, 0);
            while (room.chat.busy() && room.questions.count() == 0) {
                room.tick();
                Thread.sleep(5);
            }
            assertEquals(1, posts.size(), () -> room.chat.hint);
            assertEquals(1, room.questions.count(), () -> room.chat.hint);
            assertFalse(room.state().toString().contains("Which tree?"));
            click(room, inline ? "questions_inline_full" : "questions_open");
            room.chatText("token: hidden");
            click(room, "questions_send");
            room.tick();
            assertEquals(1, posts.size());
            assertFalse(room.state().toString().contains("hidden"));
            if (!inline) click(room, "questions_choice_0");
            click(room, "questions_later");
            if (inline) {
                click(room, "questions_inline_choice_0");
                click(room, "questions_inline_send");
            } else {
                click(room, "questions_open");
                click(room, "questions_send");
            }
            while (room.chat.busy()) {
                room.tick();
                Thread.sleep(5);
            }
            assertEquals(2, posts.size());
            assertFalse(posts.toString().contains("hidden"));
            assertEquals(0, room.questions.count());
            assertEquals(List.of(new Turn("A finite tree\n\n> Which tree?\n\nSingleton", "No edges.")),
                    room.chat.dialogue.context());
        } finally {
            server.stop(0);
        }
    }
}
