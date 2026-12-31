package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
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
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.laevateinn.SinglePaperSteeringJourneyTest.click;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Headless room, real local paper and request checkpoints, loopback HTTP. No OS tray or desktop. */
@Timeout(90)
class StudioLongTaskTest {
    private enum Ending { EXIT, DISCONNECT, ACCEPTED_EOF, FORBIDDEN }
    private record Prompt(String form, Consumer<String> approve) {}
    private record Post(UUID id, boolean authorized, ObjectNode body, BudgetLog reserved) {}

    @TempDir Path home;
    private final CountDownLatch received = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final List<Post> posts = new CopyOnWriteArrayList<>();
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

    private static String fragment(int post) { return "unverified fragment" + ".".repeat(post); }

    private void start(Ending ending) throws Exception { start(ending, null); }

    private void start(Ending ending, Integer budget) throws Exception {
        profile = home.resolve("profile");
        StudioUsageNotice.remember(profile);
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
                var headers = exchange.getRequestHeaders();
                var id = UUID.fromString(headers.getFirst("X-Client-Request-Id"));
                boolean authorized = List.of("Bearer synthetic-" + owner).equals(headers.get("Authorization"));
                var body = JSON.readValue(exchange.getRequestBody(), ObjectNode.class);
                posts.add(new Post(id, authorized, body, BudgetLog.load(profile)));
                int post = posts.size();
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
                            data: {"type":"response.created","sequence_number":0,"response":{"id":"resp_partial_%d","status":"in_progress"}}

                            data: {"type":"response.output_text.delta","sequence_number":1,"delta":"%s"}

                            """.formatted(post, fragment(post)));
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
        String paper = Notebook.paperId(room.cards.get(room.selected));
        var settings = room.budget.template(paper);
        assertTrue(settings.contains(StudioBudget.DIRECT_RECONNECT));
        if (budget != null) {
            room.budget.save(paper, settings.replace("本篇累计请求=不限", "本篇累计请求=" + budget));
            assertTrue(room.budget.summary(paper).contains("累计 0/" + budget));
        }
        assertTrue(posts.isEmpty());
        click(room, "start");
        assertEquals(paper, room.paper.id());
        assertTrue(StudioConversationDesk.active(room));
        assertNull(prompt);
        assertFalse(room.approval.showing());
        assertTrue(received.await(15, TimeUnit.SECONDS), () -> room.message);
        room.tick();
        assertTrue(room.researchInProgress());
        assertEquals(Status.PENDING, room.run.status());
        attempt = room.run.pending();
        assertNotNull(attempt);
        assertEquals(1, posts.size());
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
        // Five backoffs alone take 7.75 s. Allow all six durable reservations and the final
        // paper checkpoint to finish under the test's @Timeout, even on a busy runner.
        while (room.researchInProgress()) {
            room.tick();
            Thread.sleep(10);
        }
        room.tick();
        assertFalse(room.researchInProgress());
    }

    private void checkPosts(BudgetLog log, String paper, Outcome expected, int reconnects) throws IOException {
        assertEquals(1 + reconnects, posts.size());
        var rows = log.receipts();
        assertEquals(posts.size(), rows.size());
        var ids = new HashSet<UUID>();
        var first = posts.getFirst().body();
        assertEquals("gpt-6-astra", first.path("model").asText());
        assertEquals(1, first.path("input").size());
        for (int i = 0; i < posts.size(); i++) {
            var post = posts.get(i);
            assertTrue(post.authorized());
            assertTrue(ids.add(post.id()), "Each research POST needs its own reservation");
            var row = rows.get(i);
            assertEquals(BudgetLog.request(owner, paper, attempt.step(), false, "gpt-6-astra", post.id()), row.request());
            assertEquals(i == 0 ? null : posts.get(i - 1).id(), row.reconnectOf());
            assertEquals(new Usage(expected, -1, -1), row.usage());

            // The server sees a durable reservation and all earlier outcomes before receiving this POST.
            var before = post.reserved().receipts();
            assertEquals(i + 1, before.size());
            assertEquals(rows.subList(0, i), before.subList(0, i));
            assertEquals(row.request(), before.getLast().request());
            assertEquals(row.reconnectOf(), before.getLast().reconnectOf());
            assertEquals(Outcome.UNKNOWN, before.getLast().usage().outcome());

            var position = BudgetLog.response(profile, post.id());
            if (expected == Outcome.FAILED) {
                var saved = position.orElseThrow();
                assertEquals("resp_partial_" + (i + 1), saved.responseId());
                assertEquals(1, saved.sequenceNumber());
            } else assertTrue(position.isEmpty());
            if (i == 0) continue;
            if (expected != Outcome.FAILED) {
                assertEquals(first, post.body());
            } else {
                var input = post.body().path("input");
                assertEquals(3, input.size());
                assertEquals(first.at("/input/0"), input.get(0));
                assertEquals("assistant", input.at("/1/role").asText());
                assertEquals(fragment(i), input.at("/1/content").asText());
                assertEquals("user", input.at("/2/role").asText());
                assertTrue(input.at("/2/content").asText().contains("接着"));
                assertEquals(first.deepCopy().without("input"), post.body().deepCopy().without("input"));
            }
        }
    }

    private BudgetLog restart(Outcome expected, int reconnects) throws Exception {
        String paper = room.paper.id();
        room.close();
        room = null;
        release.countDown();
        var log = BudgetLog.load(profile);
        checkPosts(log, paper, expected, reconnects);
        login();
        press("library");
        press("book_0");
        assertTrue(StudioConversationDesk.active(room));
        assertEquals(paper, room.paper.id());
        for (int i = 0; i < 5; i++) room.tick();
        assertFalse(room.researchInProgress());
        assertNull(control("auto_start"));
        assertEquals(log.receipts().size(), posts.size());
        assertEquals(log, BudgetLog.load(profile));
        assertEquals(List.of(attempt), room.run.history().stream().filter(e -> e.action() == Action.DISPATCH)
                .map(ResearchRun.Event::attempt).toList());
        return log;
    }

    private void keepUnknown(BudgetLog original) throws Exception {
        assertEquals(attempt, room.run.pending());
        var review = preview("desk_receipt");
        review.approve().accept(review.form().replaceFirst("选择=", "选择=保持未知"));
        room.tick();
        var saved = room.notebook.run(room.paper.id()).orElseThrow();
        assertEquals(Status.UNKNOWN, saved.status());
        assertEquals(0, saved.used());
        assertEquals(attempt, saved.pending());
        assertNull(control("auto_start"));
        assertEquals(original.receipts().size(), posts.size());
        assertEquals(original, BudgetLog.load(profile));
    }

    @Test void exitingDuringTheFirstResponseWaitKeepsTheOriginalReservation() throws Exception {
        start(Ending.EXIT);
        keepUnknown(restart(Outcome.UNKNOWN, 0));
    }

    @Test void aPausedConnectionLossSurvivesRestartAndResumeWithoutReplay() throws Exception {
        start(Ending.DISCONNECT);
        var sent = posts.getFirst();
        assertEquals("coordinator", sent.reserved().receipts().getFirst().request().role());
        // The server is still waiting on release. Persist the hold before the connection drops.
        click(room, "pause");
        var held = room.notebook.run(room.paper.id()).orElseThrow();
        assertEquals(Status.PAUSED, held.status());
        assertEquals(Status.PENDING, held.phase());
        assertEquals(attempt, held.pending());
        assertEquals(sent.reserved(), BudgetLog.load(profile));

        settle();
        var settled = room.notebook.run(room.paper.id()).orElseThrow();
        assertEquals(Status.PAUSED, settled.status());
        assertEquals(Status.UNKNOWN, settled.phase());
        assertEquals(attempt, settled.pending());
        assertEquals(0, settled.used());
        assertEquals(List.of(Action.DISPATCH, Action.PAUSE, Action.UNKNOWN),
                settled.history().stream().map(ResearchRun.Event::action).toList());
        assertEquals(List.of(sent), posts);

        var original = restart(Outcome.UNKNOWN, 0);
        assertEquals(settled, room.run);
        assertNull(control("desk_receipt"));
        click(room, "desk_resume");
        assertEquals(Status.UNKNOWN, room.run.status());
        assertEquals(Action.RESUME, room.run.history().getLast().action());
        assertFalse(room.researchInProgress());
        assertNull(control("auto_start"));
        assertEquals(original, BudgetLog.load(profile));
        keepUnknown(original);
        assertEquals(List.of(sent), posts);
    }

    @Test void anUnpausedConnectionLossExhaustsReconnectsBeforeReconciliation() throws Exception {
        start(Ending.DISCONNECT);
        settle();
        keepUnknown(restart(Outcome.UNKNOWN, 5));
    }

    @Test void admittedReconnectsConsumeSeparatePostsButOnlyOneWorkflowTurn() throws Exception {
        start(Ending.ACCEPTED_EOF);
        settle();
        restart(Outcome.FAILED, 5);
        interrupted();
    }

    @Test void anAdmittedStreamCannotReconnectPastTheApprovedPaperBudget() throws Exception {
        start(Ending.ACCEPTED_EOF, 2);
        settle();
        restart(Outcome.FAILED, 1);
        interrupted();
        assertTrue(room.run.gaps().stream().anyMatch(reason -> reason.contains("预算")));
    }

    private void interrupted() {
        assertEquals(Status.BLOCKED, room.run.status());
        assertEquals(1, room.run.used());
        assertEquals(Action.INTERRUPT, room.run.history().getLast().action());
        assertNull(room.run.history().getLast().report());
        assertNull(room.run.pending());
    }

    @Test void aPermissionRefusalBeforeAdmissionConsumesNoStepAndDoesNotRetry() throws Exception {
        start(Ending.FORBIDDEN);
        settle();
        restart(Outcome.REJECTED, 0);
        assertEquals(Status.BLOCKED, room.run.status());
        assertEquals(0, room.run.used());
        assertEquals(Action.REJECT, room.run.history().getLast().action());
        assertNull(room.run.pending());
        assertFalse(room.run.toString().contains("private diagnostic"));
    }
}
