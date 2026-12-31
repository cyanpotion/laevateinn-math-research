package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.SinglePaperSteeringJourneyTest.click;
import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode.CODEX;
import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode.DIRECT;
import static com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status.PAUSED;
import static com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status.PENDING;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Reopen real checkpoints with a new desktop session and a loopback-only account. */
@Timeout(60)
final class StudioDeskRestartTest {
    @TempDir Path home;
    private final List<String> posts = new CopyOnWriteArrayList<>();
    private final CountDownLatch received = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private HttpServer server;
    private Path profile;
    private Notebook book;
    private Advisor original;
    private UUID owner;

    @BeforeEach void prepare() throws Exception {
        profile = home.resolve("profile");
        // The returning player has seen the usage notice. Paper bindings and resume entries are still independent.
        StudioUsageNotice.remember(profile);
        new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, DIRECT);
        Path rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("opening.md"), "Check the original question.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", this::respond);
        server.start();
        book = new Notebook(home, profile);
        original = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        owner = original.addAccount("合成账号");
        login(original);
    }

    @AfterEach void close() {
        release.countDown();
        if (original != null) original.close();
        if (server != null) server.stop(0);
    }

    private void login(Advisor advisor) throws Exception {
        advisor.login(owner);
        advisor.followPriority();
        assertEquals(owner, advisor.selectedAccount().orElseThrow());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
    }

    private ResearchSession reopen() throws IOException {
        original.close();
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        var room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        room.nativeEditor();
        room.tick();
        assertFalse(advisor.signedIn());
        assertEquals(0, room.delegatedPapers());
        return room;
    }

    private ResearchRun paper(String title, String question) throws IOException {
        var run = unbound(title, question);
        new StudioConsent(profile).bind(run.id(), original.profiles().getFirst(), original::profiles, () -> {});
        return run;
    }

    private ResearchRun unbound(String title, String question) throws IOException {
        var card = book.topics().add(title, question);
        String id = book.startReviewed(card, "", ResearchRun.UNLIMITED, Notebook.Harness.DIRECT).id();
        return book.run(id).orElseThrow();
    }

    private StudioDeskResume.Entry remember(ResearchRun run) throws IOException {
        var entry = new StudioDeskResume.Entry(run.id(), owner, DIRECT, 70, Instant.now());
        StudioDeskResume.remember(profile, book.collection(), entry);
        return entry;
    }

    private UUID firstPost(ResearchRun pending, Outcome outcome) throws IOException {
        var receipt = new StudioDispatchReceipt(profile, book.collection(), remember(pending));
        var request = UUID.randomUUID();
        try (var ticket = new StudioBudget(profile).begin(owner, pending.id(), pending.step(), false, "model", request)) {
            receipt.observe(book, request, false);
            ticket.finish(outcome);
        }
        assertEquals(request, receipt.first(pending).orElseThrow());
        return request;
    }

    @Test void signingInDoesNotEnrollAnOlderPaperEvenIfItsAccountIsAlreadyBound() throws Exception {
        var old = paper("Paths", "What is the diameter of a path?");
        try (var room = reopen()) {
            login(room.advisor);
            room.tick();
            click(room, "library");
            click(room, "book_0");
            room.tick();
            assertEquals(old, room.run);
            assertEquals(0, room.delegatedPapers());
            assertTrue(StudioDeskResume.read(profile, book.collection()).isEmpty());
            assertTrue(posts.isEmpty());
            assertTrue(BudgetLog.load(profile).receipts().isEmpty());
        }
    }

    @Test void unsettledReservationsKeepTheirOriginalAttemptsAcrossLoginAndAnotherRestart() throws Exception {
        var pending = reserve(paper("Pairs", "Count unordered pairs in a set."));
        var sent = reserve(paper("Cycles", "Which cycles admit a perfect matching?"));
        var unknown = book.saveRun(sent.id(), sent.uncertain(sent.pending().id()));
        remember(pending);
        remember(unknown);
        for (int restart = 0; restart < 2; restart++) {
            try (var room = reopen()) {
                login(room.advisor);
                for (var saved : List.of(pending, unknown)) {
                    room.tick();
                    room.openQueued(saved.id());
                    room.tick();
                    assertEquals(saved, room.run);
                    assertEquals(saved, room.notebook.run(saved.id()).orElseThrow());
                    assertFalse(room.automating());
                }
                assertEquals(0, room.delegatedPapers());
                assertTrue(posts.isEmpty());
                assertTrue(BudgetLog.load(profile).receipts().isEmpty());
            }
        }
    }

    private ResearchRun reserve(ResearchRun run) throws IOException {
        String rules = book.rules().snapshot(1, RuleLoader.Role.COORDINATOR).digest();
        return book.saveRun(run.id(), run.dispatch(Stage.revisionOf(book, run.id()), rules));
    }

    @Test void provenRefusalReleasesOnlyTheResearchSlotAndWaitsForABudgetIncrease() throws Exception {
        var sent = reserve(paper("Triangles", "Count labelled triangles in a graph."));
        UUID refused = firstPost(sent, Outcome.REJECTED);
        var unknown = book.saveRun(sent.id(), sent.uncertain(sent.pending().id()));
        var budget = new StudioBudget(profile);
        budget.save(null, budget.template(null).replace("全室累计请求=不限", "全室累计请求=1"));
        try (var room = reopen()) {
            login(room.advisor);
            room.openQueued(sent.id());
            room.tick();
            assertEquals(ResearchRun.Status.READY, room.run.status());
            assertEquals(unknown.used(), room.run.used());
            assertEquals(0, room.delegatedPapers());
            assertTrue(room.queuedProgress(sent.id()).contains("全室预算"));
            assertTrue(posts.isEmpty());
            assertEquals(1, BudgetLog.load(profile).receipts().size());
            room.budget.save(null, room.budget.template(null).replace("全室累计请求=1", "全室累计请求=2"));
            while (room.delegatedPapers() == 0) {
                room.tick();
                assertFalse(room.approval.showing(), "Restoring the budget should not require another confirmation");
                Thread.sleep(10);
            }
            try {
                assertTrue(received.await(15, TimeUnit.SECONDS), () -> room.queuedProgress(sent.id()));
                room.tick();
                var retry = book.run(sent.id()).orElseThrow();
                assertEquals(sent.pending().number(), retry.pending().number());
                assertNotEquals(sent.pending().id(), retry.pending().id());
                var receipt = new StudioDispatchReceipt(profile, book.collection(),
                        StudioDeskResume.read(profile, book.collection()).getFirst());
                var current = receipt.first(retry).orElseThrow();
                assertNotEquals(refused, current);
                var rows = BudgetLog.load(profile).receipts();
                assertEquals(2, rows.size());
                assertEquals(refused.toString(), rows.getFirst().request().requestId());
                assertEquals(Outcome.REJECTED, rows.getFirst().usage().outcome());
                assertEquals(current.toString(), rows.getLast().request().requestId());
                assertEquals(1, posts.size());
                click(room, "pause");
            } finally {
                release.countDown();
            }
            while (room.delegatedPapers() > 0) {
                room.tick();
                Thread.sleep(5);
            }
        }
    }

    @Test void incompleteReceiptsParkOnlyTheirPapersAndAWithdrawnStartCannotRevive() throws Exception {
        var paid = reserve(paper("Faces", "Count the faces of a cube."));
        var uncertain = reserve(paper("Vertices", "Count the vertices of a cube."));
        firstPost(paid, Outcome.COMPLETED);
        firstPost(uncertain, Outcome.UNKNOWN);
        var withdrawn = paper("Edges", "Count the edges of a cube.");
        remember(withdrawn);
        String question = "How many diagonals are in a polygon?";
        var ready = paper("Diagonals", question);
        remember(ready);
        try (var room = reopen()) {
            StudioDeskResume.forget(profile, book.collection(), withdrawn.id());
            login(room.advisor);
            for (int i = 0; i < 4; i++) room.tick();
            try {
                assertTrue(received.await(15, TimeUnit.SECONDS), () -> room.queuedProgress(ready.id()));
                assertEquals(1, posts.size());
                assertTrue(posts.getFirst().contains(question));
                assertEquals(1, room.delegatedPapers());
                assertEquals(withdrawn, book.run(withdrawn.id()).orElseThrow());
                for (var pending : List.of(paid, uncertain)) {
                    assertEquals(pending, book.run(pending.id()).orElseThrow());
                    assertTrue(room.queuedProgress(pending.id()).contains("待核对"));
                    assertTrue(StudioDeskResume.read(profile, book.collection()).stream()
                            .anyMatch(entry -> entry.paperId().equals(pending.id())));
                }
                room.openQueued(ready.id());
                room.tick();
                click(room, "pause");
            } finally {
                release.countDown();
            }
            while (room.delegatedPapers() > 0) {
                room.tick();
                Thread.sleep(5);
            }
        }
    }

    @Test void staleAccountChannelGoalAndPausedCheckpointCannotResume() throws Exception {
        var missing = unbound("Partitions", "Enumerate all partitions of an integer.");
        var account = paper("Groups", "Find the subgroups of a cyclic group.");
        var channel = paper("Squares", "Classify integral sums of two squares.");
        var target = paper("Graphs", "Give a coloring bound in terms of maximum degree.");
        var ready = paper("Sequences", "Which real sequences are convergent?");
        remember(ready);
        var paused = book.saveRun(ready.id(), ready.pause());
        remember(missing);
        remember(target);
        StudioGoal.save(profile, target.id(), "80");
        StudioDeskResume.remember(profile, book.collection(),
                new StudioDeskResume.Entry(account.id(), UUID.randomUUID(), DIRECT, 70, Instant.now()));
        StudioDeskResume.remember(profile, book.collection(),
                new StudioDeskResume.Entry(channel.id(), owner, CODEX, 70, Instant.now()));
        try (var room = reopen()) {
            login(room.advisor);
            var unchanged = List.of(paused, missing, target, account, channel);
            for (var ignored : unchanged) room.tick();
            for (var saved : unchanged) assertEquals(saved, room.notebook.run(saved.id()).orElseThrow());
            assertNull(room.consent.binding(missing.id()));
            assertTrue(StudioDeskResume.read(profile, book.collection()).stream()
                    .noneMatch(entry -> entry.paperId().equals(paused.id())));
            assertEquals(0, room.delegatedPapers());
            assertTrue(posts.isEmpty());
        }
    }

    @Test void matchingReadyPaperStartsOnceAfterLoginAndAnExplicitPauseSurvivesRestart() throws Exception {
        String question = "How many leaves can a tree have?";
        var ready = paper("Trees", question);
        remember(ready);
        try (var room = reopen()) {
            login(room.advisor);
            room.tick();
            assertEquals(1, room.delegatedPapers(), () -> room.queuedProgress(ready.id()));
            try {
                assertTrue(received.await(15, TimeUnit.SECONDS), () -> room.queuedProgress(ready.id()));
                room.tick();
                room.openQueued(ready.id());
                room.tick();
                assertTrue(room.automating());
                assertEquals(PENDING, room.run.status());
                assertEquals(1, posts.size());
                assertTrue(posts.getFirst().contains(question));
                click(room, "pause");
                assertEquals(PAUSED, room.run.status());
                assertTrue(StudioDeskResume.read(profile, book.collection()).isEmpty());
            } finally {
                release.countDown();
            }
            while (room.delegatedPapers() > 0) {
                room.tick();
                Thread.sleep(5);
            }
            room.tick();
        }
        try (var room = reopen()) {
            login(room.advisor);
            room.tick();
            assertEquals(PAUSED, room.notebook.run(ready.id()).orElseThrow().status());
            assertEquals(0, room.delegatedPapers());
            assertEquals(1, posts.size());
        }
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            posts.add(new String(exchange.getRequestBody().readAllBytes(), UTF_8));
            received.countDown();
            try {
                if (!release.await(30, TimeUnit.SECONDS)) throw new IOException("No pause");
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                throw new IOException(cancelled);
            }
            byte[] event = """
                    data: {"type":"response.completed","response":{"status":"completed",\
                    "usage":{"input_tokens":10,"output_tokens":2},"output":[{"type":"message","role":"assistant",\
                    "status":"completed","content":[{"type":"output_text","text":"Paused reply"}]}]}}

                    """.getBytes(UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, event.length);
            exchange.getResponseBody().write(event);
        }
    }
}
