package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Headless room, real local paper and request checkpoints, loopback HTTP. No OS tray or desktop. */
@Timeout(90)
class StudioLongTaskTest {
    private enum Ending { EXIT, DISCONNECT, ACCEPTED_EOF, FORBIDDEN }
    private record Prompt(String form, Consumer<String> approve) {}

    @TempDir Path home;
    private final CountDownLatch received = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicInteger sends = new AtomicInteger();
    private HttpServer server;
    private Path profile;
    private UUID owner;
    private ResearchSession room;
    private Prompt prompt;
    private ResearchRun.Attempt attempt;

    @AfterEach void stop() {
        release.countDown();
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private static void reply(HttpExchange exchange, int status, String content) throws IOException {
        byte[] bytes = content.getBytes(UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private void start(Ending ending) throws Exception {
        profile = home.resolve("profile");
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["shared.md"],"steps":{"1":["first.md"]}}
                """);
        Files.writeString(rules.resolve("shared.md"), "Synthetic common rule");
        Files.writeString(rules.resolve("first.md"), "Synthetic opening rule");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                reply(exchange, 200, """
                        {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                            "supported_reasoning_levels":["xhigh"]}]}
                        """);
            }
        });
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                sends.incrementAndGet();
                received.countDown();
                try {
                    if (!release.await(30, TimeUnit.SECONDS)) throw new IOException("Missing test signal");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException(interrupted);
                }
                switch (ending) {
                    case EXIT, DISCONNECT -> { /* Close without a status or admission signal. */ }
                    case ACCEPTED_EOF -> reply(exchange, 200, """
                            data: {"type":"response.created","response":{"status":"in_progress"}}

                            data: {"type":"response.output_text.delta","delta":"unverified fragment"}

                            """);
                    case FORBIDDEN -> reply(exchange, 403, """
                            {"error":{"code":"insufficient_permissions","message":"private diagnostic"}}
                            """);
                }
            }
        });
        server.start();
        login();
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        press("pool");
        room.execute("add_topic", JSON.createObjectNode().put("title", "Trees").put("question", "How many edges?"));
        press("start");
        room.execute("save_draft", JSON.createObjectNode().put("title", "Trees").put("body", "A path is a tree."));
        press("research_record");
        var proposal = preview("auto_start");
        proposal.approve().accept(proposal.form());
        assertTrue(received.await(15, TimeUnit.SECONDS), () -> room.message);
        room.tick();
        assertTrue(room.researchInProgress());
        assertEquals(Status.PENDING, room.run.status());
        attempt = room.run.pending();
        assertNotNull(attempt);
        assertEquals(Outcome.UNKNOWN, BudgetLog.load(profile).receipts().getFirst().usage().outcome());
        room.audioVisible(false);
    }

    private void login() throws Exception {
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, true, advisor);
        room.editor = (title, initial, accept) -> prompt = new Prompt(initial, accept);
        if (owner == null) owner = advisor.addAccount("离线模拟");
        advisor.login(owner);
        advisor.selectAccount(owner);
    }

    private void press(String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private JsonNode control(String id) {
        return room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElse(null);
    }

    private Prompt preview(String id) {
        var button = control(id);
        assertNotNull(button, id);
        assertTrue(button.path("nativeOnly").asBoolean());
        prompt = null;
        var at = JSON.createObjectNode().put("x", button.get("x").asInt()).put("y", button.get("y").asInt());
        assertTrue(room.input("ui_click", at).path("ok").asBoolean(), id);
        assertNotNull(prompt, () -> room.message);
        return prompt;
    }

    private void settle() throws Exception {
        release.countDown();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (room.researchInProgress() && System.nanoTime() < deadline) {
            room.tick();
            Thread.sleep(10);
        }
        assertFalse(room.researchInProgress());
        room.tick();
    }

    private void restart(Outcome expected) throws Exception {
        String paper = room.paper.id();
        room.close();
        room = null;
        release.countDown();
        var log = BudgetLog.load(profile);
        assertEquals(1, log.receipts().size());
        assertEquals(expected, log.receipts().getFirst().usage().outcome());
        login();
        press("library");
        press("book_0");
        press("research_record");
        assertEquals(paper, room.paper.id());
        for (int i = 0; i < 5; i++) room.tick();
        assertFalse(room.researchInProgress());
        assertNull(control("auto_start"));
        assertEquals(1, sends.get());
        assertEquals(log, BudgetLog.load(profile));
        assertEquals(1, room.run.history().stream().filter(e -> e.action() == Action.DISPATCH).count());
    }

    private void keepUnknown() throws Exception {
        assertEquals(attempt, room.run.pending());
        var review = preview("reconcile");
        review.approve().accept(review.form().replaceFirst("选择=", "选择=保持未知"));
        room.tick();
        var saved = room.notebook.run(room.paper.id()).orElseThrow();
        assertEquals(Status.UNKNOWN, saved.status());
        assertEquals(0, saved.used());
        assertEquals(attempt, saved.pending());
        assertNull(control("auto_start"));
        assertEquals(1, sends.get());
    }

    @Test void exitingDuringTheFirstResponseWaitKeepsTheOriginalReservation() throws Exception {
        start(Ending.EXIT);
        restart(Outcome.UNKNOWN);
        keepUnknown();
    }

    @Test void aPausedConnectionLossSurvivesReauthorizationAndResumeWithoutReplay() throws Exception {
        start(Ending.DISCONNECT);
        press("pause");
        settle();
        restart(Outcome.UNKNOWN);
        assertEquals(Status.PAUSED, room.run.status());
        press("resume");
        keepUnknown();
    }

    @Test void anAdmittedButIncompleteStreamIsChargedOnceAndCannotAdvance() throws Exception {
        start(Ending.ACCEPTED_EOF);
        settle();
        restart(Outcome.FAILED);
        assertEquals(Status.BLOCKED, room.run.status());
        assertEquals(1, room.run.used());
        assertEquals(Action.INTERRUPT, room.run.history().getLast().action());
        assertNull(room.run.history().getLast().report());
        assertNull(room.run.pending());
    }

    @Test void aPermissionRefusalBeforeAdmissionConsumesNoStepAndDoesNotRetry() throws Exception {
        start(Ending.FORBIDDEN);
        settle();
        restart(Outcome.REJECTED);
        assertEquals(Status.BLOCKED, room.run.status());
        assertEquals(0, room.run.used());
        assertEquals(Action.REJECT, room.run.history().getLast().action());
        assertNull(room.run.pending());
        assertFalse(room.run.toString().contains("private diagnostic"));
    }
}
