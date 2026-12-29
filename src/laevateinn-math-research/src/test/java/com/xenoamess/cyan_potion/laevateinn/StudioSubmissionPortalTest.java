package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.StudioSubmissionThread.Plan;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import com.xenoamess.cyan_potion.laevateinn.submission.LoopbackPortal;
import com.xenoamess.cyan_potion.laevateinn.submission.PortalBrowser;
import com.xenoamess.cyan_potion.laevateinn.submission.PortalForm;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Only the model is scripted. Use real notebook PDFs, persisted history, Chromium and a local HTTP form. */
class StudioSubmissionPortalTest {
    private static final String TITLE = "Leaves of a star";
    @TempDir Path home;
    private HttpServer journal;
    private final AtomicInteger submissions = new AtomicInteger();
    private final CompletableFuture<byte[]> received = new CompletableFuture<>();
    private final List<String> replies = new ArrayList<>();

    private URI journal() throws IOException {
        journal = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        journal.createContext("/new", exchange -> {
            try (exchange) {
                byte[] html = """
                        <!doctype html><title>New manuscript</title>
                        <form method="post" action="/submit" enctype="multipart/form-data">
                          <input type="hidden" name="state" value="omitted-hidden">
                          <label>Article title<input name="title" required></label>
                          <label>Article PDF<input type="file" name="paper" required></label>
                          <button type="submit">Submit manuscript</button>
                        </form>
                        """.getBytes(UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
                exchange.sendResponseHeaders(200, html.length);
                exchange.getResponseBody().write(html);
            }
        });
        journal.createContext("/submit", exchange -> {
            try (exchange) {
                if (!"POST".equals(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(405, -1);
                    return;
                }
                submissions.incrementAndGet();
                received.complete(exchange.getRequestBody().readAllBytes());
                exchange.sendResponseHeaders(204, -1);
            }
        });
        journal.start();
        return URI.create("http://127.0.0.1:" + journal.getAddress().getPort() + "/new?sid=omitted-query");
    }

    @AfterEach void stop() {
        if (journal != null) journal.stop(0);
    }

    private static StudioSubmissionThread open(ResearchSession room, String id) throws IOException {
        for (String button : List.of("library", "book_0", "research_record")) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", button)).path("ok").asBoolean());
        }
        assertEquals(id, room.paper.id());
        assertEquals(2, room.edition);
        return new StudioSubmissionThread(room);
    }

    private void answer(StudioSubmissionThread thread, StudioSubmissionThread.Prompt message, String result)
            throws Exception {
        var before = thread.history();
        StudioSubmissionThread.Model model = (instructions, body, progress) -> {
            assertTrue(StudioSubmissionModel.safe(instructions));
            assertTrue(StudioSubmissionModel.safe(body));
            assertEquals(message.body(), body);
            assertTrue(body.contains("Test Journal"));
            assertFalse(body.contains("omitted-") || body.contains(home.toString()));
            replies.add(result);
            progress.accept(result);
            return result;
        };
        var stream = new StringBuilder();
        assertThrows(IOException.class, () -> thread.answer(message, message.body() + " ", model, stream::append));
        assertEquals(before, thread.history());
        assertTrue(stream.isEmpty());
        thread.answer(message, message.body(), model, stream::append);
        assertEquals(result, stream.toString());
        assertEquals(replies, thread.history().entries().stream().filter(e -> e.kind().equals("CODEX"))
                .map(SubmissionHistory.Entry::text).toList());
    }

    private Plan ask(StudioSubmissionThread thread, PortalBrowser browser, String question, String kind, String value)
            throws Exception {
        var page = PortalForm.inspect(browser);
        var field = page.fields().stream().filter(f -> f.kind().equals(kind)).findFirst().orElseThrow();
        var prompt = thread.preview(question, page);
        assertTrue(prompt.files().contains("main.pdf"));
        assertTrue(prompt.body().contains(browser.origin().getAuthority()));
        assertFalse(prompt.body().contains(page.stamp()));
        String result = JSON.writeValueAsString(Map.of("reply", "建议操作 " + field.label(),
                "action", Map.of("field", field.id(), "value", value)));
        answer(thread, prompt, result);
        var plan = thread.plan();
        assertNotNull(plan);
        assertEquals(field, plan.field());
        assertEquals(value, plan.value());
        assertTrue(thread.confirm(plan).contains(field.label()));
        assertThrows(IOException.class, () -> thread.perform(plan, thread.confirm(plan) + "同意", browser));
        assertEquals("PROPOSED", thread.history().entries().getLast().kind());
        assertEquals(0, submissions.get());
        return plan;
    }

    private static void approve(StudioSubmissionThread thread, PortalBrowser browser, Plan plan) throws IOException {
        String approved = thread.confirm(plan) + "同意执行";
        thread.perform(plan, approved, browser);
        assertNull(thread.plan());
        assertThrows(IOException.class, () -> thread.perform(plan, approved, browser));
        assertEquals("ACTION_APPROVED", thread.history().entries().reversed().get(1).kind());
    }

    @Test void eachActionNeedsApprovalAndAColdStartNeverResubmitsOrInfersAReceipt() throws Exception {
        URI site = journal();
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var card = book.topics().add(TITLE, "Which leaves share a neighbour?");
        String id = book.start(card.id(), "stable").id();
        book.saveDraft(id, TITLE, "Old draft.");
        book.saveDraft(id, TITLE, "Any two leaves of a star share its centre.");
        byte[] expected = book.store().readPdf(id, 2);
        String registration = StudioSubmissions.template(profile, id).replace("\n事件=", "\n事件=计划")
                .replace("\n期刊=", "\n期刊=Test Journal").replace("\n版本=", "\n版本=2");
        assertTrue(StudioSubmissions.record(profile, id, registration).startsWith("已在本机登记"));

        SubmissionHistory.Log saved;
        try (var room = new ResearchSession(home, profile, false);
             var browser = LoopbackPortal.open(home, site)) {
            var thread = open(room, id);
            browser.evaluate("document.readyState === 'complete' || new Promise(r => "
                    + "addEventListener('load', () => r(true), {once:true}))");
            var title = ask(thread, browser, "请填文章标题。", "text", TITLE);
            assertEquals("", browser.evaluate("document.querySelector('[name=title]').value").textValue());
            approve(thread, browser, title);
            assertEquals(TITLE, browser.evaluate("document.querySelector('[name=title]').value").textValue());
            assertFalse(thread.uncertain());

            var file = ask(thread, browser, "请挂上本版主稿。", "upload", "main.pdf");
            assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(expected)), file.sha());
            assertTrue(thread.confirm(file).contains(file.sha()));
            assertEquals(0, browser.evaluate("document.querySelector('[type=file]').files.length").asInt(-1));
            approve(thread, browser, file);
            assertEquals("main.pdf", browser.evaluate("document.querySelector('[type=file]').files[0].name").textValue());
            assertFalse(thread.uncertain());

            assertEquals(expected.length, browser.evaluate("document.querySelector('[type=file]').files[0].size")
                    .asLong(-1), "Chromium must be able to open the selected PDF.");
            var submit = ask(thread, browser, "已核对，请点击提交。", "click", "");
            assertTrue(thread.confirm(submit).contains("正式递交"));
            approve(thread, browser, submit);
            String form = new String(received.get(5, TimeUnit.SECONDS), ISO_8859_1);
            assertTrue(form.contains("name=\"title\"\r\n\r\n" + TITLE + "\r\n"));
            assertTrue(form.contains("filename=\"main.pdf\""));
            assertTrue(form.contains("\r\n\r\n" + new String(expected, ISO_8859_1) + "\r\n"));
            assertEquals(1, submissions.get());
            assertTrue(thread.uncertain());
            saved = thread.history();
            assertEquals(List.of("ACTION_DONE", "ACTION_DONE", "CLICKED"), saved.entries().stream()
                    .map(SubmissionHistory.Entry::kind).filter(k -> k.equals("ACTION_DONE") || k.equals("CLICKED"))
                    .toList());
            assertTrue(saved.entries().stream().allMatch(e -> e.edition() == 2 && !e.text().contains("omitted-")));
        }

        try (var room = new ResearchSession(home, profile, false)) {
            var resumed = open(room, id);
            assertEquals(saved, resumed.history());
            assertNull(resumed.plan());
            assertTrue(resumed.uncertain());
            var followUp = resumed.preview("没有看到稿号，应该怎么办？", null);
            assertTrue(followUp.body().contains("CLICKED") && followUp.body().contains("待作者核对上次操作  是"));
            assertTrue(followUp.body().contains("请挂上本版主稿。"));
            assertTrue(followUp.body().contains("已核对，请点击提交。"));
            answer(resumed, followUp, "{\"reply\":\"先在期刊系统核实稿件状态，请勿重复提交。\"}");
            assertNull(resumed.plan());
            assertTrue(resumed.uncertain());
            assertEquals(resumed.history(), SubmissionHistory.read(home, room.notebook.collection(), id));
            assertEquals(SubmissionLedger.Type.PLANNED, new SubmissionLedger(profile).timelines().getFirst().status());
            assertEquals(1, submissions.get());
        }
    }
}
