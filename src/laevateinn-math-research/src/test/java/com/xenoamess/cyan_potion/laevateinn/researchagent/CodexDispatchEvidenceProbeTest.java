package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Reason;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Stage;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexWebSearchProbeTest;
import com.xenoamess.cyan_potion.laevateinn.codex.SyntheticCodexPipe;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent.Delivery;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent.FailureDiagnostic;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent.RoundFailure;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class CodexDispatchEvidenceProbeTest {
    private static final Duration WAIT = Duration.ofSeconds(30);
    private static final Message MESSAGE = new Message("Synthetic rules.", "Check the example.");
    @TempDir Path home;

    private ResearchAgent agent(CodexAppServer server, UUID id, String model) {
        return new ResearchAgent(home.resolve("runs"), id, new RuleLoader(home.resolve("rules")), model, "medium",
                ignored -> new ResearchSession.Native(server, () -> {}, () -> true), ignored -> {});
    }

    private static ResearchTools tools() {
        var schema = JsonNodeFactory.instance.objectNode().put("type", "object");
        schema.putObject("properties");
        return new ResearchTools(List.of(new ResearchTools.Definition("read_example", "Read the fixture.", schema)),
                (name, args) -> "Synthetic data.");
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void idleCoordinatorCanDisconnectDuringTheNextGrantBeforeAnyWrite() throws Exception {
        var posts = new AtomicInteger();
        CodexRoundProbeTest.runLocal(home.resolve("native"), exchange -> {
            try (exchange) {
                posts.incrementAndGet();
                exchange.getRequestBody().transferTo(OutputStream.nullOutputStream());
                CodexRoundProbeTest.stream(exchange, CodexWebSearchProbeTest.chatResponse("First reply.", null, null));
            }
        }, server -> {
            UUID first = UUID.randomUUID(), next = UUID.randomUUID();
            try (var agent = agent(server, first, "gpt-6.3-astra")) {
                assertEquals("First reply.", agent.executeCoordinatorTurn(first, MESSAGE, WAIT, tools(), () -> {}).text());
                assertTrue(agent.canContinueCoordinator());
                var stopped = assertThrows(RoundFailure.class,
                        () -> agent.executeCoordinatorTurn(next, MESSAGE, WAIT, tools(), server::close));
                assertEquals(Delivery.REJECTED, stopped.delivery());
                assertEquals(new FailureDiagnostic.Exchange(Stage.BEFORE_WRITE, Reason.DISCONNECTED), stopped.diagnostic());
                assertTrue(Files.isDirectory(home.resolve("runs").resolve(next.toString())));
                assertFalse(agent.canContinueCoordinator());
            }
        });
        assertEquals(1, posts.get());
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void lossAfterACompletedHostedToolRetainsAcceptanceWithoutAnyAnswer() throws Exception {
        var closed = new CountDownLatch(1);
        var posts = new AtomicInteger();
        String full = CodexWebSearchProbeTest.chatResponse("Do not send.", "https://example.org/page", null);
        String pageOnly = full.substring(0, full.lastIndexOf("data:", full.indexOf("\"message\"")));
        CodexRoundProbeTest.runLocal(home.resolve("native"), "unused-loopback-probe", true, exchange -> {
            try (exchange) {
                posts.incrementAndGet();
                exchange.getRequestBody().transferTo(OutputStream.nullOutputStream());
                CodexRoundProbeTest.stream(exchange, pageOnly);
                assertTrue(closed.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        }, server -> {
            try (var agent = agent(server, UUID.randomUUID(), "gpt-6.3-astra")) {
                var deltas = new AtomicInteger();
                var observer = new ResponseActivity() {
                    @Override public void accept(String text) { deltas.incrementAndGet(); }
                    @Override public void activity(Phase phase) {
                        if (phase == Phase.SEARCHED) {
                            server.close();
                            closed.countDown();
                        }
                    }
                };
                var stopped = assertThrows(RoundFailure.class, () -> agent.executeMeteredRound(MESSAGE, WAIT, observer));
                assertEquals(0, closed.getCount());
                assertEquals(0, deltas.get());
                assertEquals(Delivery.ACCEPTED, stopped.delivery());
                assertEquals(new FailureDiagnostic.Exchange(Stage.COMPLETION, Reason.CLOSED), stopped.diagnostic());
                assertEquals(-1, stopped.inputTokens());
                assertEquals(-1, stopped.outputTokens());
            } finally {
                closed.countDown();
            }
        });
        assertEquals(1, posts.get());
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void genericBadRequestOnTheWireRemainsUnconfirmed() throws Exception {
        var posts = new AtomicInteger();
        CodexRoundProbeTest.runLocal(home.resolve("native"), exchange -> {
            try (exchange) {
                posts.incrementAndGet();
                exchange.getRequestBody().transferTo(OutputStream.nullOutputStream());
                byte[] body = """
                        {"error":{"type":"invalid_request_error","code":"fixture_unknown","message":"private reason"}}
                        """.getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(400, body.length);
                exchange.getResponseBody().write(body);
            }
        }, server -> {
            try (var agent = agent(server, UUID.randomUUID(), "gpt-6.3-astra")) {
                var failure = assertThrows(RoundFailure.class, () -> agent.executeMeteredRound(MESSAGE, WAIT, t -> fail()));
                assertEquals(Delivery.UNKNOWN, failure.delivery());
                assertEquals(new FailureDiagnostic.Turn(CodexAppServer.FailureKind.FAILED,
                        CodexAppServer.ConnectionFailure.NONE, 0), failure.diagnostic());
                assertFalse(failure.getMessage().contains("private"));
            }
        });
        assertEquals(1, posts.get());
    }

    private static final String RETRY = """
            {"method":"error","params":{"threadId":"T","turnId":"A","willRetry":true}}
            """;
    private static final String MALFORMED = """
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"unknown"}}}
            """;
    private static final String SEARCH = """
            {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"W"}}}
            """;
    private static final String UI = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"W",\
            "action":{"type":"openPage","url":"https://example.org/page"}}}}
            """;
    private static final String RAW = """
            {"method":"rawResponseItem/completed","params":{"threadId":"T","turnId":"A","item":{"type":"web_search_call",\
            "id":"W","status":"completed","action":{"type":"open_page","url":"https://example.org/page"}}}}
            """;

    @Test void aReturnedWorkspaceResultBelongsOnlyToItsOwnAttempt() throws Exception {
        String call = """
                {"method":"item/tool/call","id":9,"params":{"threadId":"T","turnId":"A","namespace":"research_tools",\
                "callId":"call_1","tool":"read_example","arguments":{}}}
                """;
        for (boolean retry : List.of(false, true)) {
            try (var pipe = new SyntheticCodexPipe();
                 var agent = agent(pipe.open(home, call), UUID.randomUUID(), "chosen")) {
                var replies = new AtomicInteger();
                pipe.afterTool(result -> {
                    if (result.at("/result/success").asBoolean()) replies.incrementAndGet();
                    return (retry ? RETRY : "") + MALFORMED;
                });
                var failure = assertThrows(RoundFailure.class,
                        () -> agent.executeMeteredRound(MESSAGE, WAIT, t -> fail(), tools()));
                assertEquals(1, replies.get());
                assertEquals(retry ? Delivery.UNKNOWN : Delivery.ACCEPTED, failure.delivery());
                assertEquals(new FailureDiagnostic.Exchange(Stage.COMPLETION, Reason.MALFORMED), failure.diagnostic());
            }
        }
    }

    @Test void onlyAPairedCurrentSearchCanSurviveAMalformedTerminal() throws Exception {
        String complete = SEARCH + UI + RAW;
        for (String events : List.of(SEARCH, SEARCH + UI, SEARCH + RAW, complete.replace("\"A\"", "\"old\""),
                complete.replace("\"completed\"", "\"failed\""), SEARCH + UI + RETRY + RAW, complete + RETRY,
                complete, RETRY + complete)) {
            try (var pipe = new SyntheticCodexPipe();
                 var agent = agent(pipe.open(home, events + MALFORMED, true), UUID.randomUUID(), "chosen")) {
                var failure = assertThrows(RoundFailure.class, () -> agent.executeMeteredRound(MESSAGE, WAIT, t -> fail()));
                assertEquals(events.endsWith(complete) ? Delivery.ACCEPTED : Delivery.UNKNOWN, failure.delivery());
                assertEquals(new FailureDiagnostic.Exchange(Stage.COMPLETION, Reason.MALFORMED), failure.diagnostic());
            }
        }
    }
}
