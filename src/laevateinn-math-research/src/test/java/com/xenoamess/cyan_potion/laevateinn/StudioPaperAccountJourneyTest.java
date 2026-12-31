package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** The real queue, paper checkpoint and explicit account transfers on two synthetic loopback registrations. */
@Timeout(180)
class StudioPaperAccountJourneyTest {
    private static final String FIRST = "How many leaves can a binary tree of height seven have?";
    private static final String SECOND = "Which polygons tile the plane by translations?";
    private record Call(String authorization, JsonNode body) {}
    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Void> rejectOpening = new CompletableFuture<>();
    private final CompletableFuture<Void> finishRetry = new CompletableFuture<>();
    private int rejectedOpenings;

    private void serve(HttpExchange exchange) throws IOException {
        try (exchange) {
            int status = 200;
            String body;
            if (exchange.getRequestURI().getPath().equals("/v1/models")) {
                body = """
                        {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                        "supported_reasoning_levels":["xhigh"]}]}
                        """;
            } else {
                calls.add(new Call(exchange.getRequestHeaders().getFirst("Authorization"),
                        JSON.readTree(exchange.getRequestBody())));
                if (calls.size() <= rejectedOpenings) {
                    rejectOpening.orTimeout(30, TimeUnit.SECONDS).join();
                    status = 429;
                    body = """
                            {"error":{"code":"subscription_sharing_usage_limit_exceeded","message":"A_ONLY"}}
                            """;
                } else {
                    finishRetry.orTimeout(30, TimeUnit.SECONDS).join();
                    var event = JSON.createObjectNode().put("type", "response.completed");
                    var output = event.putObject("response").put("status", "completed").putArray("output");
                    output.addObject().put("type", "web_search_call").put("status", "completed")
                            .putObject("action").put("type", "search").putArray("sources")
                            .addObject().put("type", "url").put("url", "https://math.example.test/reference");
                    output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                            .putArray("content").addObject().put("type", "output_text").put("text", """
                                    {"status":"INCOMPLETE","summary":"尚未核对原始定理。","quote":"尚未核对原始定理。",
                                    "gaps":["需要核对原文"],"data":{}}
                                    """);
                    body = "data: " + event + "\n\n";
                }
            }
            byte[] bytes = body.getBytes(UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private static void click(ResearchSession room, String id) {
        var control = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").textValue()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen + " " + room.message));
        var point = JSON.createObjectNode().put("x", control.path("x").intValue()).put("y", control.path("y").intValue());
        if (id.equals("queue_start") || id.equals("auto_start") || id.equals("desk_retry") || id.equals("transfer_confirm")) {
            assertTrue(control.path("nativeOnly").asBoolean(), id);
            assertThrows(IllegalArgumentException.class, () -> room.execute("press", JSON.createObjectNode().put("id", id)));
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
        }
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }

    private static void openRecord(ResearchSession room, int index) {
        click(room, "queue_paper_" + index);
        click(room, "paper_tools");
        click(room, "research_record");
    }

    private static void saveAccountChange(ResearchSession room, String id) throws InterruptedException {
        click(room, id);
        assertTrue(room.accounts.saving(), id);
        assertTrue(room.progress.isEmpty(), id);
        await(room, () -> !room.accounts.saving());
    }

    private static ResearchSession openWithLogins(Path home, Path profile, Advisor advisor)
            throws IOException, InterruptedException {
        StudioUsageNotice.remember(profile);
        advisor.login(advisor.addAccount("甲"));
        advisor.login(advisor.addAccount("乙"));
        var room = new ResearchSession(home, profile, true, advisor);
        room.editor = (title, text, submit) -> fail("Unexpected prompt: " + title);
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        return room;
    }

    private static void await(ResearchSession room, BooleanSupplier done) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        do {
            room.tick();
            if (done.getAsBoolean()) return;
            Thread.sleep(15);
        } while (System.nanoTime() < deadline);
        fail(room.message);
    }

    private static void settle(ResearchSession room, UUID owner) throws InterruptedException {
        await(room, () -> !room.researchInProgress() && room.progress.isEmpty()
                && room.advisor.selectedAccount().filter(owner::equals).isPresent()
                && !room.advisor.listModels().isEmpty());
        room.tick();
        assertEquals(owner, room.advisor.selectedAccount().orElseThrow());
    }

    private HttpServer startServer(Path home, Path profile, int parallel) throws IOException {
        StudioSchedule.INITIAL.save(profile, new StudioSchedule(parallel, 1).template());
        var root = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        Files.writeString(root.resolve("opening.md"), "Check the opening conditions.");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", this::serve);
        server.createContext("/v1/responses", this::serve);
        rejectedOpenings = parallel;
        if (parallel > 1) server.setExecutor(Thread::startVirtualThread);
        server.start();
        return server;
    }

    private void startQueue(ResearchSession room, UUID owner) throws Exception {
        settle(room, owner);
        click(room, "pool");
        room.execute("add_topic", JSON.createObjectNode().put("title", "Tree leaves").put("question", FIRST));
        click(room, "queue_add");
        room.execute("add_topic", JSON.createObjectNode().put("title", "Polygon tilings").put("question", SECOND));
        click(room, "queue_open");
        click(room, "queue_add_all");
        click(room, "queue_start");
        assertFalse(room.approval.showing());
        assertTrue(room.queue.active(), () -> room.message);
        assertTrue(calls.isEmpty());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void oneDesktopClickStartsTheCardOrContinuesALocalPaperExactlyOnce(boolean alreadyCreated, @TempDir Path home)
            throws Exception {
        var profile = home.resolve("profile");
        var server = startServer(home, profile, 1);
        try (var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
             var room = openWithLogins(home, profile, advisor)) {
            var owner = advisor.profiles().getFirst().id();
            var backup = advisor.profiles().getLast().id();
            settle(room, owner);
            click(room, "pool");
            room.execute("add_topic", JSON.createObjectNode().put("title", "Tree leaves").put("question", FIRST));
            if (alreadyCreated) {
                room.execute("press", JSON.createObjectNode().put("id", "start"));
                assertEquals(Status.READY, room.run.status());
                assertNull(room.consent.binding(room.paper.id()));
                assertFalse(room.researchInProgress());
                assertTrue(calls.isEmpty());
                click(room, "auto_start");
            } else {
                click(room, "start");
            }
            assertFalse(room.approval.showing());
            String paper = room.paper.id();
            assertEquals(owner, room.consent.binding(paper));
            await(room, () -> !calls.isEmpty());
            assertIsolated(calls.getFirst(), owner, FIRST, SECOND);

            // Reopening the card during its first turn must reuse the existing request.
            click(room, "pool");
            click(room, "deck_row_0");
            click(room, "start");
            assertEquals(paper, room.paper.id());
            assertEquals(1, room.delegatedPapers());
            rejectOpening.complete(null);
            settle(room, backup);
            assertEquals(1, calls.size());
            assertEquals(1, room.notebook.store().list().size());
            var blocked = room.notebook.run(paper).orElseThrow();
            assertEquals(Status.BLOCKED, blocked.status());
            // An ordinary retry cannot give the backup access or discard the option to transfer.
            click(room, "desk_retry");
            assertFalse(room.researchInProgress());
            assertFalse(room.approval.showing());
            assertEquals(blocked, room.notebook.run(paper).orElseThrow());
            assertEquals(owner, room.consent.binding(paper));
            assertEquals(1, calls.size());
            assertEquals(1, BudgetLog.load(profile).receipts().size());
        } finally {
            rejectOpening.complete(null);
            finishRetry.complete(null);
            server.stop(0);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void aRejectedOpeningStaysPutUntilThePlayerConfirmsTheNewOwner(boolean restoreFirst, @TempDir Path home)
            throws Exception {
        var profile = home.resolve("profile");
        var server = startServer(home, profile, 1);
        try (var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
             var room = openWithLogins(home, profile, advisor)) {
            var a = advisor.profiles().getFirst().id();
            var b = advisor.profiles().getLast().id();
            startQueue(room, a);
            var associations = profile.resolve("send-accounts.json");
            byte[] original = Files.readAllBytes(associations);
            var approved = JSON.readValue(original, ObjectNode.class);
            assertEquals(2, approved.size());
            assertTrue(approved.valueStream().allMatch(id -> a.toString().equals(id.textValue())));
            await(room, () -> !calls.isEmpty());
            assertEquals(1, calls.size());
            assertEquals("Bearer synthetic-" + a, calls.getFirst().authorization());
            assertTrue(calls.getFirst().body().at("/input/0/content").asText().contains(FIRST));
            assertFalse(calls.getFirst().body().toString().contains(SECOND));

            // One paper is in flight and the other still waits for a slot with the same owner.
            click(room, "settings");
            click(room, "accounts");
            saveAccountChange(room, "account_up_1");
            assertEquals(b, advisor.profiles().getFirst().id());
            assertEquals(a, advisor.selectedAccount().orElseThrow());
            saveAccountChange(room, "account_toggle_1");
            assertFalse(advisor.profiles().getLast().enabled());
            assertEquals(a, advisor.selectedAccount().orElseThrow());
            assertTrue(room.queue.active());
            assertEquals(1, room.delegatedPapers());
            assertArrayEquals(original, Files.readAllBytes(associations));
            saveAccountChange(room, "account_toggle_1");
            assertTrue(advisor.profiles().getLast().enabled());
            assertEquals(a, advisor.selectedAccount().orElseThrow());
            rejectOpening.complete(null);
            settle(room, b);
            assertTrue(advisor.profiles().getLast().usageLimited());
            assertFalse(advisor.usageLimited());
            assertEquals(1, calls.size());
            assertArrayEquals(original, Files.readAllBytes(associations));
            var papers = room.notebook.store().list();
            assertEquals(1, papers.size(), "The waiting paper cannot move to the next registration");
            String paper = papers.getFirst().id();
            var blocked = room.notebook.run(paper).orElseThrow();
            assertEquals(Status.BLOCKED, blocked.status());
            assertEquals(0, blocked.used());

            click(room, "pool");
            click(room, "queue_open");
            click(room, "queue_start");
            assertTrue(room.message.contains("逐篇复核"), room.message);
            assertFalse(room.queue.active());
            assertFalse(room.approval.showing());
            openRecord(room, 0);
            assertEquals(blocked, room.run);
            click(room, "transfer_open");
            assertTrue(room.handoff.showing());
            click(room, "transfer_cancel");
            assertFalse(room.handoff.showing());
            settle(room, b);
            assertEquals(blocked, room.notebook.run(paper).orElseThrow());
            assertArrayEquals(original, Files.readAllBytes(associations));
            assertEquals(1, calls.size());

            click(room, "transfer_open");
            assertTrue(room.handoff.showing());
            assertEquals(1, calls.size());
            assertArrayEquals(original, Files.readAllBytes(associations));
            click(room, "transfer_confirm");
            await(room, () -> calls.size() >= 2);
            assertTrue(advisor.profiles().getLast().usageLimited());
            if (restoreFirst) {
                // A successful turn must finish under its approved login even if both plans are now usable.
                click(room, "settings");
                click(room, "accounts");
                saveAccountChange(room, "account_resume_1");
                saveAccountChange(room, "account_up_1");
                assertEquals(a, advisor.profiles().getFirst().id());
                assertTrue(advisor.profiles().getFirst().availableForNewTask());
                assertEquals(b, advisor.selectedAccount().orElseThrow());
                assertEquals(1, room.delegatedPapers());
            }
            finishRetry.complete(null);
            settle(room, restoreFirst ? a : b);
            assertEquals(2, calls.size());
            assertEquals("Bearer synthetic-" + b, calls.getLast().authorization());
            var sent = calls.getLast().body();
            assertTrue(sent.at("/input/0/content").asText().contains(FIRST));
            assertFalse(sent.has("previous_response_id") || sent.has("thread_id") || sent.has("conversation"));
            for (String withheld : List.of(a.toString(), "A_ONLY", SECOND)) assertFalse(sent.toString().contains(withheld));
            if (!restoreFirst) assertTrue(advisor.profiles().getLast().usageLimited());
            assertEquals(Status.LIMIT, room.notebook.run(paper).orElseThrow().status());
            var updated = JSON.readTree(associations.toFile());
            assertEquals(approved.deepCopy().put(paper, b.toString()), updated);
            assertEquals(b.toString(), updated.path(paper).textValue());
            assertEquals(1, updated.valueStream().filter(id -> a.toString().equals(id.textValue())).count());
            var receipts = BudgetLog.load(profile).receipts();
            assertEquals(2, receipts.size());
            assertEquals(a, receipts.getFirst().request().owner().registration());
            assertEquals(Outcome.REJECTED, receipts.getFirst().usage().outcome());
            assertEquals(b, receipts.getLast().request().owner().registration());
            assertEquals(Outcome.COMPLETED, receipts.getLast().usage().outcome());
            assertNotEquals(receipts.getFirst().request().requestId(), receipts.getLast().request().requestId());
        } finally {
            rejectOpening.complete(null);
            finishRetry.complete(null);
            server.stop(0);
        }
    }

    @Test void twoRejectedPapersNeedIndependentTransfersEvenWithOneBackup(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var server = startServer(home, profile, 2);
        finishRetry.complete(null);
        try (var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
             var room = openWithLogins(home, profile, advisor)) {
            var a = advisor.profiles().getFirst().id();
            var b = advisor.profiles().getLast().id();
            startQueue(room, a);
            await(room, () -> calls.size() >= 2);
            assertEquals(2, calls.size());
            assertTrue(calls.stream().allMatch(c -> ("Bearer synthetic-" + a).equals(c.authorization())));
            rejectOpening.complete(null);
            settle(room, b);
            assertEquals(2, calls.size());
            assertTrue(advisor.profiles().getFirst().usageLimited());
            assertEquals(2, room.notebook.store().list().size());
            click(room, "queue_refresh");
            openRecord(room, 0);
            var first = room.run.id();
            assertEquals(Status.BLOCKED, room.run.status());
            var second = room.notebook.store().list().stream().map(p -> p.id()).filter(id -> !first.equals(id))
                    .findFirst().orElseThrow();
            var previous = room.notebook.run(second).orElseThrow();
            assertEquals(Status.BLOCKED, previous.status());
            assertEquals(a, room.consent.binding(first));
            assertEquals(a, room.consent.binding(second));
            click(room, "transfer_open");
            click(room, "transfer_confirm");
            settle(room, b);
            var done = room.notebook.run(first).orElseThrow();
            assertEquals(Status.LIMIT, done.status());
            assertEquals(b, room.consent.binding(first));
            assertEquals(a, room.consent.binding(second));
            assertEquals(previous, room.notebook.run(second).orElseThrow());
            assertEquals(3, calls.size());
            assertIsolated(calls.getLast(), b, FIRST, SECOND);
            var ledger = BudgetLog.load(profile);
            assertEquals(3, ledger.receipts().size());

            click(room, "pool");
            click(room, "queue_open");
            openRecord(room, 1);
            assertEquals(previous, room.run);
            click(room, "transfer_open");
            // A second window disables the recipient between preview and confirmation.
            SyntheticAccounts.open(profile).setEnabled(b, false);
            click(room, "transfer_confirm");
            assertFalse(room.handoff.showing());
            assertFalse(room.researchInProgress());
            assertEquals(3, calls.size());
            assertEquals(ledger, BudgetLog.load(profile));
            assertEquals(done, room.notebook.run(first).orElseThrow());
            assertEquals(previous, room.notebook.run(second).orElseThrow());
            assertEquals(b, room.consent.binding(first));
            assertEquals(a, room.consent.binding(second));
            assertFalse(advisor.profiles().getLast().enabled());

            // Enabling the same registration again must not reactivate that preview.
            click(room, "settings");
            click(room, "accounts");
            saveAccountChange(room, "account_toggle_1");
            settle(room, b);
            assertEquals(3, calls.size());
            assertEquals(ledger, BudgetLog.load(profile));
            click(room, "pool");
            click(room, "queue_open");
            openRecord(room, 1);
            click(room, "transfer_open");
            assertEquals(3, calls.size());
            assertEquals(a, room.consent.binding(second));
            click(room, "transfer_confirm");
            settle(room, b);
            assertEquals(4, calls.size());
            assertIsolated(calls.getLast(), b, SECOND, FIRST);
            assertEquals(done, room.notebook.run(first).orElseThrow());
            assertEquals(Status.LIMIT, room.notebook.run(second).orElseThrow().status());
            assertEquals(b, room.consent.binding(first));
            assertEquals(b, room.consent.binding(second));
            var receipts = BudgetLog.load(profile).receipts();
            assertEquals(4, receipts.size());
            assertEquals(4, receipts.stream().map(r -> r.request().requestId()).distinct().count());
            for (String id : List.of(first, second)) {
                var paper = receipts.stream().filter(r -> id.equals(r.request().paper())).toList();
                assertEquals(2, paper.size());
                assertEquals(a, paper.getFirst().request().owner().registration());
                assertEquals(Outcome.REJECTED, paper.getFirst().usage().outcome());
                assertEquals(b, paper.getLast().request().owner().registration());
                assertEquals(Outcome.COMPLETED, paper.getLast().usage().outcome());
                assertNull(paper.getLast().reconnectOf());
            }
        } finally {
            rejectOpening.complete(null);
            server.stop(0);
        }
    }

    private static void assertIsolated(Call call, UUID owner, String included, String withheld) {
        assertEquals("Bearer synthetic-" + owner, call.authorization());
        assertTrue(call.body().at("/input/0/content").asText().contains(included));
        assertFalse(call.body().toString().contains(withheld));
        assertFalse(call.body().toString().contains("A_ONLY"));
        var body = call.body();
        assertFalse(body.has("previous_response_id") || body.has("thread_id") || body.has("conversation"));
    }
}
