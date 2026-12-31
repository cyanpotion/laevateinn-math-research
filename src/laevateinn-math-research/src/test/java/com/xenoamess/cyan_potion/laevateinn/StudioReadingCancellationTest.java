package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Local desktop events and a synthetic Responses endpoint. No actual registration or remote request. */
@Timeout(90)
final class StudioReadingCancellationTest {
    private static final List<String> TEXT = List.of("First example.", "Second example.", "Last example.");
    private static final String GOOD = "{\"translation\":\"例子\",\"note\":\"核对\"}";
    private final List<String> sent = new CopyOnWriteArrayList<>();
    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    private volatile List<String> replies = List.of();
    private final CountDownLatch waiting = new CountDownLatch(1), release = new CountDownLatch(1);
    private volatile int hold;
    @TempDir Path home;
    private HttpServer server;
    private ResearchSession room;
    private String hash;

    @BeforeEach void open() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                var request = JSON.readTree(exchange.getRequestBody());
                requests.add(request);
                var input = request.at("/input/0/content").asText();
                sent.add(JSON.readTree(input).path("original").textValue());
                if (sent.size() == hold) {
                    waiting.countDown();
                    if (!release.await(30, TimeUnit.SECONDS)) return;
                }
                String reply = sent.size() > replies.size() ? GOOD : replies.get(sent.size() - 1);
                byte[] body = """
                        data: {"type":"response.completed","response":{"status":"completed","usage":{"input_tokens":9,"output_tokens":4},"output":[
                        data: {"type":"message","role":"assistant","status":"completed","content":[
                        data: {"type":"output_text","text":%s}]}]}}

                        """.formatted(JSON.writeValueAsString(reply)).getBytes(UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        Path profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.nativeEditor();
        room.accounts.refresh.close();
        advisor.login(advisor.addAccount("合成账号"));
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("chosen", "Test", List.of("high", "low"))));
        advisor.select("chosen", "high");
        room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        Path pdf = home.resolve("examples.pdf");
        try (var doc = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (String line : TEXT) {
                var page = new PDPage();
                doc.addPage(page);
                try (var out = new PDPageContentStream(doc, page)) {
                    out.beginText();
                    out.setFont(font, 12);
                    out.newLineAtOffset(40, 700);
                    out.showText(line);
                    out.endText();
                }
            }
            doc.save(pdf.toFile());
        }
        hash = StudioReadTools.hash(Files.readAllBytes(pdf));
        room.notebook.importPdf(pdf);
        for (String id : List.of("library", "book_0", "reader", "reading_open")) click(id);
        settle();
        assertNotNull(room.reading, () -> room.message);
    }

    @AfterEach void close() {
        release.countDown();
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private void click(String id) {
        var control = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow(() -> new AssertionError(id));
        int x = control.path("x").asInt(), y = control.path("y").asInt();
        assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y)).path("ok").asBoolean(), id);
        room.nativeRelease(x, y);
    }

    private void settle() throws InterruptedException {
        while (!room.progress.isEmpty()) {
            room.tick();
            Thread.sleep(5);
        }
    }

    private void preview() throws InterruptedException {
        click("reading_all");
        assertFalse(room.progress.isEmpty());
        settle();
        assertTrue(room.approval.showing(), () -> room.message);
    }

    private void waitForRequest() throws InterruptedException {
        while (!waiting.await(100, TimeUnit.MILLISECONDS)) {
            room.tick();
            assertFalse(room.progress.isEmpty(), () -> room.message);
        }
    }

    private StudioReadingArchive archive() throws IOException {
        return StudioReadingArchive.open(room.profile, room.collection, room.paper.id(), 1, hash);
    }

    @Test void completedInvalidRepliesAreRepairedAfterOtherPassagesWithIsolatedMeteredPrompts() throws Exception {
        replies = List.of("{\"translation\":\"PRIVATE\"}", GOOD, GOOD.replace("核对", "PRIVATE@example.org"));
        hold = 4;
        preview();
        click("approval_confirm");
        waitForRequest();
        var partial = archive();
        assertNull(partial.get(1, 1, TEXT.getFirst()));
        assertEquals("例子", partial.get(2, 1, TEXT.get(1)).translation());
        assertNull(partial.get(3, 1, TEXT.getLast()));
        release.countDown();
        settle();
        assertEquals(List.of(TEXT.getFirst(), TEXT.get(1), TEXT.getLast(), TEXT.getFirst(), TEXT.getLast()), sent);
        assertEquals(requests.getFirst().path("input"), requests.get(3).path("input"));
        assertEquals(requests.get(2).path("input"), requests.get(4).path("input"));
        assertTrue(requests.get(3).path("instructions").asText().contains("两个字段"));
        assertTrue(requests.get(4).path("instructions").asText().contains("隐私"));
        for (var request : requests) {
            assertFalse(request.toString().contains("PRIVATE"));
            assertTrue(request.path("tools").isEmpty());
            assertEquals(1, request.path("input").size());
        }
        var receipts = BudgetLog.load(room.profile).receipts();
        assertEquals(5, receipts.size());
        assertEquals(5, receipts.stream().map(row -> row.request().requestId()).distinct().count());
        for (var row : receipts) assertEquals(new Usage(Outcome.COMPLETED, 9, 4), row.usage());
        var complete = archive();
        for (int i = 0; i < TEXT.size(); i++) assertEquals("核对", complete.get(i + 1, 1, TEXT.get(i)).note());
        assertTrue(room.message.contains("已保存 3 / 3 段。其中补译 2 段"), () -> room.message);
    }

    @Test void retryAfterUsageConfirmationSkipsCachedTranslationsWithoutAnotherNotice() throws Exception {
        replies = List.of("PRIVATE", GOOD, GOOD, "PRIVATE");
        preview();
        click("approval_confirm");
        settle();
        assertEquals(List.of(TEXT.getFirst(), TEXT.get(1), TEXT.getLast(), TEXT.getFirst()), sent);
        assertNull(archive().get(1, 1, TEXT.getFirst()));
        assertTrue(room.message.contains("已保存 2 / 3 段。仍有 1 段"), () -> room.message);
        assertTrue(room.message.contains("第 1 页第 1 段"), () -> room.message);
        assertFalse(room.message.contains("PRIVATE"));
        assertTrue(StudioUsageNotice.known(room.profile));
        click("reading_all");
        settle();
        assertFalse(room.approval.showing());
        assertEquals(5, sent.size());
        assertEquals(TEXT.getFirst(), sent.getLast());
        assertEquals("例子", archive().get(1, 1, TEXT.getFirst()).translation());
    }

    @Test void newIssuesAccumulateOnlySafeHintsAndKeepThePlayersRevisionLocal() throws Exception {
        click("reading_edit");
        room.chatText("我的私有译文");
        click("form_confirm");
        settle();
        replies = List.of("PRIVATE", "{\"note\":\"PRIVATE\"}");
        click("reading_translate");
        settle();
        click("approval_confirm");
        settle();
        assertEquals(List.of(TEXT.getFirst(), TEXT.getFirst(), TEXT.getFirst()), sent);
        var instructions = requests.getLast().path("instructions").asText();
        assertTrue(instructions.contains("去掉代码围栏"));
        assertTrue(instructions.contains("两个字段"));
        for (var request : requests) {
            assertFalse(request.toString().contains("我的私有译文"));
            assertFalse(request.toString().contains("PRIVATE"));
            assertEquals(requests.getFirst().path("input"), request.path("input"));
        }
        var entry = archive().get(1, 1, TEXT.getFirst());
        assertEquals("我的私有译文", entry.revision());
        assertEquals("例子", entry.translation());
    }

    @Test void repairRequiresAnotherBudgetSlotAndNeverDisplacesAnUnsentPassage() throws Exception {
        replies = List.of("invalid");
        var id = room.paper.id();
        room.budget.save(id, room.budget.template(id).replace("本篇累计请求=不限", "本篇累计请求=3"));
        preview();
        click("approval_confirm");
        settle();
        assertEquals(TEXT, sent);
        assertEquals(3, BudgetLog.load(room.profile).receipts().size());
        assertNull(archive().get(1, 1, TEXT.getFirst()));
        assertEquals("例子", archive().get(3, 1, TEXT.getLast()).translation());
        assertTrue(room.message.contains("本篇累计请求"), () -> room.message);
    }

    @Test void cancellingARepairStopsOtherRepairsAndKeepsPreviouslySavedTranslations() throws Exception {
        replies = List.of("invalid", "invalid");
        hold = 4;
        preview();
        click("approval_confirm");
        waitForRequest();
        click("cancel");
        release.countDown();
        settle();
        assertEquals(List.of(TEXT.getFirst(), TEXT.get(1), TEXT.getLast(), TEXT.getFirst()), sent);
        assertEquals(4, BudgetLog.load(room.profile).receipts().size());
        var saved = archive();
        assertNull(saved.get(1, 1, TEXT.getFirst()));
        assertNull(saved.get(2, 1, TEXT.get(1)));
        assertEquals("例子", saved.get(3, 1, TEXT.getLast()).translation());
    }

    @Test void cancellingDuringASendKeepsOnlySavedPassagesAndResumesWithoutAnotherNotice() throws Exception {
        hold = 2;
        preview();
        assertTrue(sent.isEmpty());
        click("approval_confirm");
        waitForRequest();
        click("cancel");
        release.countDown();
        settle();
        assertEquals(TEXT.subList(0, 2), sent);
        assertEquals(2, BudgetLog.load(room.profile).receipts().size());
        var before = archive();
        assertEquals("例子", before.get(1, 1, TEXT.getFirst()).translation());
        assertNull(before.get(2, 1, TEXT.get(1)));
        assertNull(before.get(3, 1, TEXT.getLast()));
        click("reading_all");
        settle();
        assertFalse(room.approval.showing());
        assertEquals(List.of(TEXT.getFirst(), TEXT.get(1), TEXT.get(1), TEXT.getLast()), sent);
        assertEquals("核对", archive().get(3, 1, TEXT.getLast()).note());
        assertEquals(4, BudgetLog.load(room.profile).receipts().size());
    }

    @Test void changingModelBeforeConfirmationPreventsAnyDispatch() throws Exception {
        preview();
        room.advisor.select("chosen", "low");
        click("approval_confirm");
        settle();
        assertTrue(sent.isEmpty());
        assertTrue(BudgetLog.load(room.profile).receipts().isEmpty());
    }

    @Test void replacingContentBeforeConfirmationPreventsAnyDispatch() throws Exception {
        preview();
        Path file = room.paper.versions().getFirst().pdf().orElseThrow();
        byte[] bytes = Files.readAllBytes(file);
        var modified = Files.getLastModifiedTime(file);
        bytes[bytes.length / 2] ^= 1;
        Files.write(file, bytes);
        Files.setLastModifiedTime(file, modified);
        click("approval_confirm");
        settle();
        assertTrue(sent.isEmpty());
        assertTrue(BudgetLog.load(room.profile).receipts().isEmpty());
    }

    @Test void aChangedPdfWhileWaitingRejectsTheReplyAndStopsTheNextRequest() throws Exception {
        hold = 1;
        preview();
        click("approval_confirm");
        waitForRequest();
        Files.writeString(room.paper.versions().getFirst().pdf().orElseThrow(), "changed");
        release.countDown();
        settle();
        assertEquals(List.of(TEXT.getFirst()), sent);
        assertEquals(1, BudgetLog.load(room.profile).receipts().size());
        assertNull(archive().get(1, 1, TEXT.getFirst()));
        assertTrue(room.message.contains("原稿"), () -> room.message);
    }

    @Test void leavingTheReaderDropsLateApprovalsAndResponsesWithoutChangingTheLibrary() throws Exception {
        click("reading_all");
        click("library");
        String library = room.message;
        settle();
        assertFalse(room.approval.showing());
        assertEquals(library, room.message);
        assertTrue(sent.isEmpty());
        for (String id : List.of("book_0", "reader", "reading_open")) click(id);
        settle();
        hold = 1;
        preview();
        click("approval_confirm");
        waitForRequest();
        click("library");
        release.countDown();
        settle();
        assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
        assertNull(room.reading);
        assertEquals(library, room.message);
        assertEquals(List.of(TEXT.getFirst()), sent);
        assertNull(archive().get(1, 1, TEXT.getFirst()));
    }
}
