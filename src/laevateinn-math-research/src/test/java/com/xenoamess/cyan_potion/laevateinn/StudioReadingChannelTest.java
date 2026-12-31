package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Feature.RESEARCH;
import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode.CODEX;
import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode.DIRECT;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic login, loopback Responses, and a Codex stdio fixture. No external service or executable. */
@Timeout(40)
final class StudioReadingChannelTest {
    private static final String FIRST = StudioTranslation.prompt(1, 1, "Three leaves.");
    private static final String SECOND = StudioTranslation.prompt(1, 2, "Four branches.");
    private record Post(String id, JsonNode body) {}
    private final ConcurrentLinkedQueue<Post> posts = new ConcurrentLinkedQueue<>();
    private HttpServer server;
    private ResearchSession room;
    private UUID owner;
    private volatile boolean stopAfterSend;
    private volatile boolean interruptFirst;
    @TempDir Path home;

    @BeforeEach void open() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                posts.add(new Post(exchange.getRequestHeaders().getFirst("X-Client-Request-Id"),
                        JSON.readTree(exchange.getRequestBody())));
                if (stopAfterSend) SyntheticAccounts.open(room.profile).markUsageLimited(owner);
                byte[] body = interruptFirst && posts.size() == 1 ? """
                        data: {"type":"response.created","sequence_number":0,"response":{"id":"resp_interrupted","status":"in_progress"}}

                        """.getBytes(UTF_8) : """
                        data: {"type":"response.completed","response":{"status":"completed","usage":{"input_tokens":9,"output_tokens":4},"output":[
                        data: {"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"Raw answer"}]}]}}

                        """.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        Path profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        owner = advisor.addAccount("合成账号");
        login();
    }

    private void login() throws Exception {
        var advisor = room.advisor;
        advisor.login(owner);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("chosen", "Test", List.of("high", "low"))));
        advisor.select("chosen", "high");
    }

    @AfterEach void close() {
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private void openBook(Notebook.Harness pinned) throws Exception {
        var book = room.notebook;
        if (pinned == null) {
            book.importPdf(Files.write(home.resolve("Private.pdf"), PaperPdf.draft("Trees", "Three leaves.")));
            room.execution.save(RESEARCH, DIRECT);
        } else {
            var card = book.topics().add("Trees", "Private question");
            String id = book.startReviewed(card, "", 1, pinned).id();
            book.saveDraft(id, "Trees", "Private draft");
            room.execution.save(RESEARCH, pinned == Notebook.Harness.DIRECT ? CODEX : DIRECT);
        }
        for (String button : List.of("library", "book_0")) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", button)).path("ok").asBoolean());
        }
        assertNotNull(room.pdf);
    }

    private void untouched() throws IOException {
        assertTrue(posts.isEmpty());
        assertTrue(BudgetLog.load(room.profile).receipts().isEmpty());
    }

    @Test void importsUseCurrentPreferencesAndOneBudgetTicketPerPassageWithoutBinding() throws Exception {
        openBook(null);
        String id = room.paper.id();
        room.budget.save(id, room.budget.template(id).replace("本篇累计请求=不限", "本篇累计请求=2"));
        try (var channel = StudioReadingChannel.preview(room)) {
            untouched();
            for (String label : List.of("合成账号", "Responses", "不检索", "chosen", "high", "全室", "本篇", "0/2",
                    "每次补译另计请求")) {
                assertTrue(channel.description().contains(label), label);
            }
            assertEquals("Raw answer", channel.send(FIRST));
            assertEquals("Raw answer", channel.send(SECOND));
            assertTrue(assertThrows(IOException.class, () -> channel.send(SECOND)).getMessage().contains("本篇"));
        }
        var rows = BudgetLog.load(room.profile).receipts();
        assertEquals(2, rows.size());
        assertNotEquals(rows.getFirst().request().requestId(), rows.getLast().request().requestId());
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            var post = posts.remove();
            assertEquals(row.request().requestId(), post.id());
            assertEquals(id, row.request().paper());
            assertEquals(owner, row.request().owner().registration());
            assertEquals(new Usage(Outcome.COMPLETED, 9, 4), row.usage());
            var body = post.body();
            assertEquals("chosen", body.path("model").asText());
            assertEquals("high", body.at("/reasoning/effort").asText());
            assertTrue(body.path("tools").isEmpty());
            assertEquals(1, body.path("input").size());
            assertEquals(i == 0 ? FIRST : SECOND, body.path("instructions").asText() + "\n"
                    + body.at("/input/0/content").asText());
            for (String secret : List.of("Private.pdf", "合成账号", id, owner.toString())) {
                assertFalse(body.toString().contains(secret));
            }
        }
        assertTrue(posts.isEmpty());
        assertNull(room.consent.binding(id));
        assertTrue(room.notebook.harness(id).isEmpty());
        assertTrue(room.notebook.run(id).isEmpty());
    }

    @Test void openedPaperKeepsItsRouteAndAChangedBudgetStopsTheNextPassage() throws Exception {
        openBook(Notebook.Harness.DIRECT);
        String id = room.paper.id();
        var run = room.notebook.run(id);
        Files.writeString(room.profile.resolve("send-accounts.json"),
                JSON.createObjectNode().put(id, owner.toString()).toString());
        assertTrue(room.execution.codex(RESEARCH));
        try (var channel = StudioReadingChannel.preview(room)) {
            assertTrue(channel.description().contains("Responses"));
            assertEquals("Raw answer", channel.send(FIRST));
            // Still enough room for the next request, but the player reviewed the previous policy.
            room.budget.save(id, room.budget.template(id).replace("本篇累计请求=不限", "本篇累计请求=3"));
            assertThrows(StudioConsent.Unavailable.class, () -> channel.send(SECOND));
        }
        assertEquals(1, BudgetLog.load(room.profile).receipts().size());
        assertEquals(1, posts.size());
        assertFalse(posts.remove().body().toString().contains("Private"));
        assertEquals(run, room.notebook.run(id));
        assertEquals(room.paper, room.notebook.store().open(id));
        assertEquals(owner, room.consent.binding(id));
    }

    @Test void interruptedPassageReservesAnotherReadingTicketForTheSameTextOnly() throws Exception {
        openBook(null);
        interruptFirst = true;
        var id = room.paper.id();
        room.budget.save(id, room.budget.template(id).replace("本篇累计请求=不限", "本篇累计请求=2"));
        try (var channel = StudioReadingChannel.preview(room)) {
            assertTrue(channel.description().contains(StudioBudget.DIRECT_RECONNECT));
            assertEquals("Raw answer", channel.send(FIRST));
            assertThrows(StudioConsent.Unavailable.class, () -> channel.send(SECOND));
        }
        assertEquals(2, posts.size());
        var first = posts.remove();
        var second = posts.remove();
        assertNotEquals(first.id(), second.id());
        assertEquals(first.body(), second.body());
        assertTrue(second.body().path("tools").isEmpty());
        var rows = BudgetLog.load(room.profile).receipts();
        assertEquals(2, rows.size());
        var initial = UUID.fromString(first.id());
        assertEquals(BudgetLog.request(owner, id, 0, false, "chosen", initial), rows.getFirst().request());
        assertEquals(BudgetLog.request(owner, id, 0, false, "chosen", UUID.fromString(second.id())), rows.getLast().request());
        assertEquals(new Usage(Outcome.FAILED, -1, -1), rows.getFirst().usage());
        assertEquals(new Usage(Outcome.COMPLETED, 9, 4), rows.getLast().usage());
        assertEquals("resp_interrupted", BudgetLog.response(room.profile, initial).orElseThrow().responseId());
        assertNull(room.consent.binding(id));
    }

    @Test void interruptedPassageCannotReconnectWithoutANewBudgetSlot() throws Exception {
        openBook(null);
        interruptFirst = true;
        room.budget.save(null, room.budget.template(null).replace("全室累计请求=不限", "全室累计请求=1"));
        try (var channel = StudioReadingChannel.preview(room)) {
            var stopped = assertThrows(StudioConsent.Unavailable.class, () -> channel.send(FIRST));
            assertTrue(stopped.getMessage().contains("本段已受理"));
            assertTrue(stopped.getMessage().contains("本机预算不足"));
        }
        assertEquals(1, posts.size());
        var rows = BudgetLog.load(room.profile).receipts();
        assertEquals(1, rows.size());
        assertEquals(Outcome.FAILED, rows.getFirst().usage().outcome());
    }

    @Test void codexNeverFallsBackAndChecksForAChangedBindingDuringStartup() throws Exception {
        openBook(Notebook.Harness.CODEX);
        assertThrows(StudioConsent.Unavailable.class, () -> StudioReadingChannel.preview(room));
        untouched();
        var accounts = SyntheticAccounts.restore(room.profile, ignored -> SyntheticAccounts.Refresh.OK);
        accounts.select(owner);
        var codex = new SyntheticCodexCheck();
        codex.events = """
                {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":"Codex answer"}}}
                {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                """;
        var provider = new CodexResearchProvider(request -> {
            assertFalse(request.search());
            return codex.bind(accounts, owner, home.resolve("unused"), home.resolve("turns"), request.id(),
                    room.notebook.rules(), request.model(), request.effort(), ignored -> {});
        }, room.network);
        try (var channel = new StudioReadingChannel(room, new ResearchRoutes(List.of(provider)))) {
            assertTrue(channel.description().contains("Codex"));
            assertFalse(channel.description().contains(StudioBudget.DIRECT_RECONNECT));
            assertEquals("Codex answer", channel.send(FIRST));
            assertFalse(codex.pipe.isAlive());
            var thread = codex.pipe.sent(0).path("params");
            assertEquals(BooleanNode.FALSE, thread.path("ephemeral"));
            assertFalse(thread.path("baseInstructions").asText().contains("Three leaves."));
            var turn = codex.pipe.sent(1).path("params");
            assertEquals("high", turn.path("effort").asText());
            assertFalse(turn.at("/sandboxPolicy/networkAccess").asBoolean(true));
            assertEquals("{\"original\":\"Three leaves.\"}", turn.at("/input/0/text").asText());
            codex.beforeTurn = () -> assertDoesNotThrow(() -> bindOther());
            assertThrows(IOException.class, () -> channel.send(SECOND));
            assertThrows(IndexOutOfBoundsException.class, () -> codex.pipe.sent(1));
        }
        assertTrue(posts.isEmpty());
        var rows = BudgetLog.load(room.profile).receipts();
        assertEquals(2, rows.size());
        assertEquals(Outcome.COMPLETED, rows.getFirst().usage().outcome());
        assertEquals(Outcome.REJECTED, rows.getLast().usage().outcome());
    }

    private void bindOther() throws IOException {
        Files.writeString(room.profile.resolve("send-accounts.json"),
                JSON.createObjectNode().put(room.paper.id(), UUID.randomUUID().toString()).toString());
    }

    @Test void anotherRegistrationCannotReceiveAPaperEvenWithAFreshPreview() throws Exception {
        openBook(null);
        try (var channel = StudioReadingChannel.preview(room)) {
            bindOther();
            assertThrows(IOException.class, () -> channel.send(FIRST));
        }
        assertThrows(StudioConsent.Unavailable.class, () -> StudioReadingChannel.preview(room));
        untouched();
    }

    @Test void oldApprovalExpiresOnNewLoginModelEditionPolicyOrRouteRevision() throws Exception {
        openBook(null);
        try (var channel = StudioReadingChannel.preview(room)) {
            room.advisor.logout(owner);
            login();
            assertThrows(IOException.class, () -> channel.send(FIRST));
        }
        try (var channel = StudioReadingChannel.preview(room)) {
            room.advisor.select("chosen", "low");
            assertThrows(IOException.class, () -> channel.send(FIRST));
        }
        try (var channel = StudioReadingChannel.preview(room)) {
            room.edition++;
            assertThrows(IOException.class, () -> channel.send(FIRST));
            room.edition--;
        }
        try (var channel = StudioReadingChannel.preview(room)) {
            room.budget.save(null, room.budget.template(null).replace("全室累计请求=不限", "全室累计请求=3"));
            assertThrows(IOException.class, () -> channel.send(FIRST));
        }
        try (var channel = StudioReadingChannel.preview(room)) {
            room.execution.save(RESEARCH, CODEX);
            room.execution.save(RESEARCH, DIRECT);
            assertThrows(IOException.class, () -> channel.send(FIRST));
        }
        var closed = StudioReadingChannel.preview(room);
        closed.close();
        assertThrows(IOException.class, () -> closed.send(FIRST));
        untouched();
    }

    @Test void lateAccountStopWithholdsTheReplyAndStillRecordsActualUsage() throws Exception {
        openBook(null);
        stopAfterSend = true;
        try (var channel = StudioReadingChannel.preview(room)) {
            var failure = assertThrows(IOException.class, () -> channel.send(FIRST));
            assertFalse(failure.getMessage().contains("Raw answer"));
            assertThrows(IOException.class, () -> channel.send(SECOND));
        }
        assertEquals(1, posts.size());
        var rows = BudgetLog.load(room.profile).receipts();
        assertEquals(1, rows.size());
        assertEquals(new Usage(Outcome.COMPLETED, 9, 4), rows.getFirst().usage());
    }
}
