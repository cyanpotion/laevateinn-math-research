package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpForm.Action;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

final class CodexMcpTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final Set<CodexMcp.Server> SERVICES = Set.of(new CodexMcp.Server("catalog", "lab",
            Set.of("lookup"), Set.of("library.example.org"), Set.of("login-1", "login-2"), Set.of("sub")));
    private static final String FORM = """
            {"id":31,"method":"mcpServer/elicitation/request","params":{"threadId":"T","turnId":"A","serverName":"catalog",
            "environmentId":"lab","mode":"form","message":"Choose an entry","_meta":{"opaque":"private"},
            "requestedSchema":{"type":"object","properties":{
            "label":{"type":"string","minLength":2,"maxLength":2,"default":"ignore"},
            "level":{"type":"integer","minimum":2,"maximum":4},"ratio":{"type":"number","maximum":0.75},
            "approved":{"type":"boolean"},"kind":{"type":"string","oneOf":[{"const":"a","title":"Title A"}]},
            "tags":{"type":"array","minItems":1,"maxItems":2,"items":{"anyOf":[{"const":"x","title":"X"},{"const":"y","title":"Y"}]}},
            "extra":{"type":"string","format":"date"},"opt":{"type":"string","enum":["p"],"enumNames":["P"]}},
            "required":["label","level","kind","tags","approved"]}}}
            """.strip().replace("\n", "") + "\n";
    private static final String LINK = """
            {"id":"link","method":"mcpServer/elicitation/request","params":{"threadId":"T","turnId":"A","serverName":"catalog","environmentId":"lab","mode":"url","message":"Continue in the service","elicitationId":"token-42","url":"https://library.example.org/private?token=hidden#data"}}
            """;
    private static final String CALL = """
            {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"mcpToolCall","id":"lookup-id","server":"catalog","environmentId":"lab","tool":"lookup","status":"inProgress","arguments":"private"}}}
            """;
    private static final String PROGRESS = """
            {"method":"item/mcpToolCall/progress","params":{"threadId":"T","turnId":"A","itemId":"lookup-id","message":"private"}}
            """;
    private static final String COMPLETE = CALL.replace("item/started", "item/completed")
            .replace("inProgress", "completed").replace("\"arguments\":\"private\"",
                    "\"result\":{\"content\":[{\"url\":\"https://example.org/private\"}]}");
    private static final String DONE = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"answer","phase":"final_answer","text":"done"}}}
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;
    private static final String RETRY = """
            {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":true}}
            """;
    private static final List<String> VALUES = List.of("数🧮", "3", "0.75", "false", "a", "x\ny", "", "p");

    private static final class Progress implements ResponseActivity {
        final List<String> events = new ArrayList<>();
        @Override public boolean stageReply() { return true; }
        @Override public void accept(String text) { }
        @Override public void activity(Phase phase) { }
        @Override public void chatActivity(String action, String detail) {
            if ("Codex".equals(action)) events.add(detail);
        }
    }

    @Test void typedValuesAndNoTranscriptOrMetadata(@TempDir Path root) throws Exception {
        for (String mode : List.of("form", "openai/form", "openaiForm")) {
            var wire = new CodexAppServerTest.FakeProcess();
            try (var server = wire.openTurn(root)) {
                var count = new AtomicInteger();
                server.mcp(SERVICES);
                server.questions(card -> {
                    count.incrementAndGet();
                    assertFalse(card.async());
                    assertFalse(card.mcp().url());
                    assertFalse(card.notice().contains("private"));
                    assertEquals("Title A", card.questions().get(4).options().getFirst().description());
                    card.onConfirmation(ignored -> fail("External form leaked to chat"));
                    assertFalse(card.submit(VALUES));
                    var invalid = List.of("数", "1.5", "1", "yes", "Title A", "x\nx", "2026-02-30", "invalid");
                    for (int i = 0; i < invalid.size(); i++) {
                        var values = new ArrayList<>(VALUES);
                        values.set(i, invalid.get(i));
                        assertEquals(i, card.mcp().invalidField(values));
                        assertFalse(card.respond(Action.ACCEPT, values));
                        assertEquals(CodexQuestions.Status.OPEN, card.status());
                    }
                    assertTrue(card.respond(Action.ACCEPT, VALUES));
                    assertFalse(card.respond(Action.CANCEL, List.of()));
                }, CodexQuestions.Send::run);
                wire.send(FORM.replace("\"form\"", "\"" + mode + "\"") + FORM + DONE);
                assertEquals("done", server.awaitCompletion(TIMEOUT, ignored -> {}).text());
                assertEquals(1, count.get());
                JsonNode frame = wire.reply("31");
                assertTrue(frame.path("id").isIntegralNumber());
                assertEquals(JSON.readTree("""
                        {"action":"accept","content":{"label":"数🧮","level":3,"ratio":0.75,"approved":false,
                        "kind":"a","tags":["x","y"],"opt":"p"},"_meta":null}
                        """), frame.path("result"));
            }
        }
    }

    @ParameterizedTest @EnumSource(Action.class)
    void explicitUrlDecisionNeverSendsUrlOrFormData(Action decision, @TempDir Path root) throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        try (var server = wire.openTurn(root)) {
            server.mcp(SERVICES);
            server.questions(card -> {
                assertTrue(card.mcp().url());
                assertEquals("catalog / lab\nhttps://library.example.org\nContinue in the service", card.notice());
                assertFalse(card.respond(decision, List.of("secret")));
                assertTrue(card.respond(decision, List.of()));
                assertFalse(card.respond(decision, List.of()));
            }, CodexQuestions.Send::run);
            wire.send(LINK + DONE);
            assertEquals("done", server.awaitCompletion(TIMEOUT, ignored -> {}).text());
            var response = wire.reply("link");
            assertTrue(response.path("id").isTextual());
            assertEquals(JSON.readTree("""
                    {"action":"%s","content":null,"_meta":null}
                    """.formatted(decision.name().toLowerCase(java.util.Locale.ROOT))), response.path("result"));
        }
    }

    @Test void unavailableDoesNotStartAServiceOrFailAnOrdinaryTurn(@TempDir Path root) throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        try (var server = wire.openTurn(root)) {
            var cards = new ArrayList<CodexQuestions.Card>();
            server.questions(cards::add, CodexQuestions.Send::run);
            wire.send(LINK.replace("\"link\"", "\"startup\"").replace("\"turnId\":\"A\"", "\"turnId\":null")
                    + FORM + LINK + PROGRESS + DONE);
            var result = server.awaitCompletion(TIMEOUT, ignored -> {});
            assertEquals("done", result.text());
            assertTrue(result.searchSources().isEmpty());
            for (String id : List.of("startup", "31", "link"))
                assertEquals("cancel", wire.reply(id).at("/result/action").textValue());
            assertEquals(1, cards.size());
            assertTrue(cards.getFirst().mcpNotice());
            assertEquals("当前会话未配置此 MCP 服务", cards.getFirst().notice());
        }
    }

    @Test void cannotApprovePrivilegedFormsUntrustedUrlsOrAnotherTurn(@TempDir Path root) throws Exception {
        for (String bad : List.of(LINK.replace("library.example.org", "evil.example.org"),
                LINK.replace("https:", "file:"), LINK.replace("https://", "https://a@"),
                LINK.replace("\"lab\"", "\"different\""), LINK.replace("\"T\"", "\"other\""),
                LINK.replace("\"A\"", "\"other\""), LINK.replace("\"url\",\"message\"", "\"openai/userVerification\",\"message\""),
                FORM.replace("opaque", "codex_approval_kind"), FORM.replace("\"label\":", "\"password\":"),
                FORM.replace("maxLength", "arbitraryCheck"))) {
            var wire = new CodexAppServerTest.FakeProcess();
            try (var server = wire.openTurn(root)) {
                server.mcp(SERVICES);
                server.questions(card -> fail("Unexpected question"), CodexQuestions.Send::run);
                wire.send(bad + DONE);
                var progress = new Progress();
                assertEquals("done", server.awaitCompletion(TIMEOUT, progress).text());
                assertFalse(progress.events.toString().contains("private"));
                assertEquals("cancel", wire.reply(JSON.readTree(bad).path("id").asText()).at("/result/action").textValue());
            }
        }
    }

    @Test void expirationAndAuthorizationNeverSendLateAnswers(@TempDir Path root) throws Exception {
        for (String event : List.of(RETRY, """
                {"method":"serverRequest/resolved","params":{"threadId":"T","requestId":"link"}}
                """, "")) {
            var wire = new CodexAppServerTest.FakeProcess();
            try (var server = wire.openTurn(root)) {
                var cards = new ArrayList<CodexQuestions.Card>();
                server.mcp(SERVICES);
                server.questions(card -> {
                    if (card.mcp().url()) cards.add(card);
                    else {
                        if (!event.isEmpty()) assertEquals(CodexQuestions.Status.EXPIRED, cards.getFirst().status());
                        assertFalse(card.respond(Action.ACCEPT, VALUES));
                        assertEquals(CodexQuestions.Status.UNCERTAIN, card.status());
                    }
                }, send -> { throw new java.io.IOException("revoked"); });
                wire.send(LINK + event + FORM + DONE);
                assertEquals("done", server.awaitCompletion(TIMEOUT, ignored -> {}).text());
                assertFalse(cards.getFirst().respond(Action.ACCEPT, List.of()));
                assertThrows(AssertionError.class, () -> wire.reply("link"));
                assertThrows(AssertionError.class, () -> wire.reply("31"));
            }
        }
    }

    @Test void onlyTrustedEventsSurfaceAndNeverBecomeEvidence(@TempDir Path root) throws Exception {
        var wire = new CodexAppServerTest.FakeProcess();
        try (var server = wire.openTurn(root)) {
            server.mcp(SERVICES);
            var progress = new Progress();
            wire.send("""
                    {"method":"mcpServer/startupStatus/updated","params":{"threadId":null,"name":"catalog","environmentId":"lab","status":"starting"}}
                    {"method":"mcpServer/startupStatus/updated","params":{"threadId":"T","name":"catalog","environmentId":"lab","status":"failed","error":"private","failureReason":"reauthenticationRequired"}}
                    {"method":"mcpServer/oauthLogin/completed","params":{"threadId":"T","name":"catalog","loginId":"foreign","success":true}}
                    {"method":"mcpServer/oauthLogin/completed","params":{"threadId":null,"name":"catalog","loginId":"login-1","success":true}}
                    {"method":"mcpServer/oauthLogin/completed","params":{"threadId":"T","name":"catalog","loginId":"login-1","success":false}}
                    {"method":"mcpServer/oauthLogin/completed","params":{"threadId":"T","name":"catalog","loginId":"login-2","success":false,"error":"private"}}
                    {"method":"mcpServer/event/stream/notification","params":{"subscriptionId":"other","notification":{"method":"private","params":"private"}}}
                    {"method":"mcpServer/event/stream/notification","params":{"subscriptionId":"sub","notification":{"method":"private","params":"private"}}}
                    """ + PROGRESS + CALL + PROGRESS.replace("\"T\"", "\"other\"") + PROGRESS + COMPLETE
                    + PROGRESS + DONE.replace("\"items\":[]", "\"items\":[" + JSON.readTree(COMPLETE).at("/params/item") + "]"));
            var result = server.awaitCompletion(TIMEOUT, progress);
            assertEquals("done", result.text());
            assertTrue(result.searchSources().isEmpty());
            assertEquals(List.of("MCP 服务正在启动", "MCP 服务需要重新登录", "MCP 授权已完成", "MCP 授权失败",
                    "MCP 服务收到更新", "MCP 工具已开始", "MCP 工具正在处理", "MCP 工具已完成"), progress.events);
        }
    }

    @Test void noToolGrantFromWebSearchOrPreviousTurn(@TempDir Path root) throws Exception {
        try (var wire = new SyntheticCodexPipe(); var server = wire.open(root, DONE, true)) {
            server.startRoundThread("chosen", "Select a paper.");
            server.startTurn("First question", "high");
            server.mcp(SERVICES);
            assertTrue(server.awaitCompletion(TIMEOUT, ignored -> {}).successful());
            wire.send("""
                    {"id":3,"result":{"turn":{"id":"B"}}}
                    """ + (CALL + DONE).replace("\"turnId\":\"A\"", "\"turnId\":\"B\""));
            server.startTurn("Second question", "high");
            assertEquals(CodexAppServer.FailureKind.UNEXPECTED_TOOL,
                    server.awaitCompletion(TIMEOUT, ignored -> {}).failureKind());
        }
    }

    @Test void noSearchSourceOrCitationFromMcpEvenWithHostedSearch(@TempDir Path root) throws Exception {
        String citation = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"answer","phase":"final_answer","text":""}}}
                {"method":"rawResponseItem/completed","params":{"threadId":"T","turnId":"A","item":{"type":"message","id":"answer","status":"completed","role":"assistant","content":[{"type":"output_text","text":"done","annotations":[{"type":"url_citation","url":"https://example.org/private"}]}]}}}
                """;
        try (var wire = new SyntheticCodexPipe(); var server = wire.open(root, CALL + COMPLETE + citation + DONE, true)) {
            server.enableChatCitations();
            server.startRoundThread("chosen", "Select a paper.");
            server.startTurn("First question", "high");
            server.mcp(SERVICES);
            var result = server.awaitCompletion(TIMEOUT, ignored -> {});
            assertEquals("done", result.text());
            assertTrue(result.searchSources().isEmpty());
        }
    }

    @Test void aCompletedMcpItemCannotSettleAnInterruptedSearch(@TempDir Path root) throws Exception {
        String page = """
                {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"page"}}}
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"page","action":{"type":"openPage","url":"https://example.org/paper"}}}}
                {"method":"rawResponseItem/completed","params":{"threadId":"T","turnId":"A","item":{"type":"web_search_call","id":"page","status":"completed","action":{"type":"open_page","url":"https://example.org/paper"}}}}
                """;
        String usage = """
                {"method":"thread/tokenUsage/updated","params":{"threadId":"T","turnId":"A","tokenUsage":{"total":{"inputTokens":%d,"outputTokens":%d,"cachedInputTokens":0,"reasoningOutputTokens":0,"totalTokens":%d},"last":{"inputTokens":2,"outputTokens":1,"cachedInputTokens":0,"reasoningOutputTokens":0,"totalTokens":3}}}}
                """;
        for (boolean retry : List.of(false, true)) {
            String events = page + CALL + COMPLETE + usage.formatted(2, 1, 3)
                    + (retry ? RETRY + usage.formatted(4, 2, 6) : "") + DONE;
            try (var wire = new SyntheticCodexPipe(); var server = wire.open(root, events, true)) {
                server.startRoundThread("chosen", "Select a paper.");
                server.startTurn("Review", "high");
                server.mcp(SERVICES);
                var result = server.awaitCompletion(TIMEOUT, ignored -> {});
                assertEquals("done", result.text());
                assertEquals(retry ? 4 : 2, result.inputTokens());
                assertEquals(retry ? List.of() : List.of("https://example.org/paper"), result.searchSources());
            }
        }
    }

    @Test void declineAndCancelFormsNeverSendEnteredAnswers(@TempDir Path root) throws Exception {
        for (Action action : List.of(Action.DECLINE, Action.CANCEL)) {
            var wire = new CodexAppServerTest.FakeProcess();
            try (var server = wire.openTurn(root)) {
                server.mcp(SERVICES);
                server.questions(card -> {
                    assertFalse(card.respond(action, VALUES));
                    assertTrue(card.respond(action, List.of()));
                    assertFalse(card.respond(Action.ACCEPT, VALUES));
                    assertEquals(CodexQuestions.Status.DISMISSED, card.status());
                }, CodexQuestions.Send::run);
                wire.send(FORM + DONE);
                assertEquals("done", server.awaitCompletion(TIMEOUT, ignored -> {}).text());
                assertEquals(action.name().toLowerCase(java.util.Locale.ROOT),
                        wire.reply("31").at("/result/action").textValue());
                assertTrue(wire.reply("31").at("/result/content").isNull());
            }
        }
    }
}
