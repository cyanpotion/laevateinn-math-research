package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcp;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions;
import com.xenoamess.cyan_potion.laevateinn.codex.SyntheticCodexPipe;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioMcpQuestionsTest {
    private static final String REQUEST = """
            {"id":"catalog","method":"mcpServer/elicitation/request","params":{"threadId":"T","turnId":"A",
            "serverName":"fixture","environmentId":null,"mode":"form","message":"Select categories",
            "requestedSchema":{"type":"object","properties":{"categories":{"type":"array",
            "items":{"type":"string","enum":["red","blue"]}},"name":{"type":"string","minLength":4}},
            "required":["categories","name"]}}}
            """.strip().replace("\n", "") + "\n";
    private static final String URL = """
            {"id":"browser","method":"mcpServer/elicitation/request","params":{"threadId":"T","turnId":"A","serverName":"fixture","mode":"url","message":"Go to the service","elicitationId":"abc","url":"https://library.example.org/?token=private"}}
            """;
    private static final String DONE = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"answer","phase":"final_answer","text":"ok"}}}
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;

    private static void click(ResearchSession room, String id) {
        var control = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id));
        assertTrue(control.path("nativeOnly").asBoolean());
        int x = control.required("x").asInt(), y = control.required("y").asInt();
        var point = JSON.createObjectNode().put("x", x).put("y", y);
        assertThrows(RuntimeException.class, () -> room.execute("ui_click", point));
        assertTrue(room.input("ui_click", point).path("ok").asBoolean());
        room.nativeRelease(x, y);
    }

    private static void awaitCount(ResearchSession room, int count) {
        while (room.questions.count() != count) {
            room.tick();
            if (Thread.currentThread().isInterrupted()) fail();
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
        }
    }

    @ParameterizedTest @Timeout(30) @ValueSource(strings = {"en", "zh-CN"})
    void onlyLocalButtonsCanSubmitOrDecline(String language, @TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        try (var room = new ResearchSession(home, profile, false, advisor);
             var wire = new SyntheticCodexPipe(); var server = wire.open(home, "")) {
            room.accounts.refresh.close();
            advisor.login(advisor.addAccount("Synthetic"));
            assertTrue(advisor.followPriority());
            var owner = advisor.selectedAccount().orElseThrow();
            var texts = StudioLanguage.chinese();
            room.bindLanguage(texts);
            assertTrue(texts.setLanguage(language));
            assertEquals(language.equals("en") ? "Accept" : "接受", texts.get("mcp.accept"));
            assertEquals(language.equals("en") ? "MCP tool finished" : "MCP 工具已完成",
                    room.language.caption("MCP 工具已完成"));
            var display = room.questions.receive(room, owner, "Chat");
            var shown = new CountDownLatch(2);
            server.questions(card -> { display.accept(card); shown.countDown(); }, CodexQuestions.Send::run);
            server.startRoundThread("chosen", "Local test");
            server.startTurn("Check", "high");
            server.mcp(Set.of(new CodexMcp.Server("fixture", null, Set.of(), Set.of("library.example.org"),
                    Set.of(), Set.of())));
            var completion = new FutureTask<>(() -> server.awaitCompletion(Duration.ofSeconds(20), ignored -> {}));
            Thread.startVirtualThread(completion);
            wire.send(REQUEST + URL);
            assertTrue(shown.await(5, TimeUnit.SECONDS));
            room.tick();
            click(room, "questions_open");
            click(room, "questions_choice_0");
            click(room, "questions_choice_1");
            click(room, "questions_choice_0");
            click(room, "questions_mcp_accept"); // The second field is required. Focus it without sending.
            room.chatText("private");
            assertFalse(room.state().toString().contains("private"));
            click(room, "questions_later");
            click(room, "questions_open");
            click(room, "questions_mcp_accept");
            awaitCount(room, 1);
            assertEquals("catalog", wire.sent(2).path("id").textValue());
            assertEquals(JSON.readTree("""
                    {"categories":["blue"],"name":"private"}
                    """), wire.sent(2).at("/result/content"));
            click(room, "questions_open");
            assertFalse(room.state().toString().contains("library.example.org"));
            var browser = room.state().path("controls").valueStream()
                    .filter(c -> "questions_mcp_open".equals(c.path("id").asText())).findFirst().orElseThrow();
            assertTrue(browser.path("nativeOnly").asBoolean());
            var point = JSON.createObjectNode().put("x", browser.path("x").asInt()).put("y", browser.path("y").asInt());
            assertThrows(RuntimeException.class, () -> room.execute("ui_click", point));
            click(room, "questions_mcp_decline");
            awaitCount(room, 0);
            assertEquals("browser", wire.sent(3).path("id").textValue());
            assertEquals("decline", wire.sent(3).at("/result/action").textValue());
            assertTrue(wire.sent(3).at("/result/content").isNull());
            wire.send(DONE);
            assertEquals("ok", completion.get(5, TimeUnit.SECONDS).text());
            assertTrue(texts.missing().isEmpty());
        }
    }

    @org.junit.jupiter.api.Test @Timeout(30)
    void explicitOpenHandsOffTheExactWebLinkWithoutSendingADecision(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        try (var room = new ResearchSession(home, profile, false, advisor);
             var wire = new SyntheticCodexPipe(); var server = wire.open(home, "")) {
            room.accounts.refresh.close();
            advisor.login(advisor.addAccount("Synthetic"));
            assertTrue(advisor.followPriority());
            var clicked = new java.util.concurrent.CompletableFuture<java.net.URI>();
            var questions = new StudioQuestions(clicked::complete);
            var output = questions.receive(room, advisor.selectedAccount().orElseThrow(), "Chat");
            var shown = new CountDownLatch(1);
            server.questions(card -> { output.accept(card); shown.countDown(); }, CodexQuestions.Send::run);
            server.startRoundThread("chosen", "Local test");
            server.startTurn("Check", "high");
            server.mcp(Set.of(new CodexMcp.Server("fixture", null, Set.of(), Set.of("library.example.org"),
                    Set.of(), Set.of())));
            var completion = new FutureTask<>(() -> server.awaitCompletion(Duration.ofSeconds(20), ignored -> {}));
            Thread.startVirtualThread(completion);
            wire.send(URL);
            assertTrue(shown.await(5, TimeUnit.SECONDS));
            room.tick();
            questions.press(room, "questions_open");
            assertFalse(clicked.isDone());
            questions.press(room, "questions_mcp_open");
            assertEquals("https://library.example.org/?token=private", clicked.get(5, TimeUnit.SECONDS).toString());
            assertEquals(1, questions.count());
            questions.press(room, "questions_mcp_cancel");
            assertEquals("cancel", wire.pendingControl().at("/result/action").asText());
            wire.send(DONE);
            assertEquals("ok", completion.get(5, TimeUnit.SECONDS).text());
            questions.close(room);
        }
    }
}
