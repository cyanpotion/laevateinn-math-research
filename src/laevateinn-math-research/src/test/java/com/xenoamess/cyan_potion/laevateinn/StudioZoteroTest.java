package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.bibdesk.ZoteroBridge;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Headless desktop flow with an in-memory Zotero lookup. Never contact the desktop client. */
@Timeout(90)
final class StudioZoteroTest {
    private static final String QUERY = "库=个人\n分类键=ABCD2345\n检索=Trees\n页码=1";
    private static final String FIRST = "@article{zotero-a,\n  title = {Synthetic first title}\n}";
    private static final String LAST = "@book{zotero-b,\n  title = {Another private title}\n}";
    private static final String PREVIEW = "% Zotero\n\n% 第 1 条\n" + FIRST + "\n% 第 2 条\n" + LAST + "\n";
    private record Form(String text, Consumer<String> accept) {}

    @TempDir Path home;
    private ResearchSession room;
    private Path profile;
    private final ArrayDeque<Form> forms = new ArrayDeque<>();
    private final AtomicInteger reads = new AtomicInteger();

    private void openReport() throws Exception {
        profile = home.resolve("profile");
        if (room == null) room = new ResearchSession(home, profile, false);
        room.editor = (title, initial, accept) -> forms.add(new Form(initial, accept));
        press("pool");
        room.execute("add_topic", JSON.createObjectNode().put("title", "Trees").put("question", "Count edges"));
        press("start");
        room.execute("save_draft", JSON.createObjectNode().put("title", "Trees").put("body", "Consider a tree."));
        press("research_record");
        press("assistants");
        for (int i = 1; i < StudioAssistants.PAGES; i++) press("help_next");
        press("helper_bibdesk");
        finish();
        assertTrue(room.zoteroControls(), room.message);
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void press(String id) {
        room.execute("press", JSON.createObjectNode().put("id", id));
    }

    private void finish() throws InterruptedException {
        while (!room.progress.isEmpty()) {
            room.tick();
            if (!room.progress.isEmpty()) Thread.sleep(5);
        }
    }

    private void search() {
        StudioZotero.open(room, home, profile, query -> {
            assertEquals(QUERY, query);
            reads.incrementAndGet();
            return PREVIEW;
        });
        assertEquals(1, forms.size());
        var prompt = forms.remove();
        assertEquals(ZoteroBridge.template(), prompt.text());
        prompt.accept().accept(QUERY);
    }

    private Form preview() throws InterruptedException {
        search();
        finish();
        assertEquals(1, forms.size(), room.message);
        var reply = forms.remove();
        assertEquals(PREVIEW, reply.text());
        return reply;
    }

    private Path library() {
        return profile.resolve("bibdesk/library.bib");
    }

    @Test void automationCannotSearchAndNeitherDialogImportsWithoutConfirmation() throws Exception {
        openReport();
        assertThrows(IllegalArgumentException.class, () -> press("zotero_search"));
        for (var item : room.state().path("controls")) {
            if (!"zotero_search".equals(item.path("id").asText())) continue;
            assertTrue(item.path("nativeOnly").asBoolean());
            var at = JSON.createObjectNode().put("x", item.path("x").asInt()).put("y", item.path("y").asInt());
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
            assertTrue(forms.isEmpty());
            assertTrue(room.input("ui_click", at).path("ok").asBoolean());
        }
        // Closing the native editor simply discards its callback.
        assertEquals(ZoteroBridge.template(), forms.remove().text());
        assertTrue(room.progress.isEmpty());
        preview();
        assertEquals(1, reads.get());
        assertFalse(Files.exists(library()));
        assertFalse(room.report.contains("Synthetic first title"));
        assertFalse(room.state().toString().contains("private title"));
    }

    @Test void onlyConfirmedEntriesReachTheLibraryAndTheOriginalReportIsRefreshed() throws Exception {
        openReport();
        var paper = room.paper;
        var result = preview();
        assertFalse(Files.exists(library()));
        result.accept().accept(result.text().replace(FIRST, "").replace("\n", "\r\n"));
        finish();
        assertEquals(1, reads.get());
        String text = Files.readString(library());
        assertTrue(text.contains("Another private title"));
        assertFalse(text.contains("Synthetic first title"));
        assertFalse(text.contains("ABCD2345"));
        assertTrue(room.zoteroControls());
        assertTrue(room.report.contains("共 1 条"), room.report);
        assertFalse(room.report.contains("private title"));
        assertEquals(paper, room.notebook.store().open(paper.id()));
        press("report_close");
        assertEquals(ResearchSession.Screen.ASSISTANTS, room.screen);
    }

    @Test void editingAKeyAddingACommandOrRemovingEverythingDoesNotWrite() throws Exception {
        openReport();
        for (String changed : new String[]{PREVIEW.replace("zotero-b", "edited"), "查看=zotero-a",
                PREVIEW + LAST, "% 已删去所有条目"}) {
            preview().accept().accept(changed);
            finish();
            assertFalse(Files.exists(library()));
        }
    }

    @Test void aNewEditionInAnotherWindowInvalidatesTheConfirmation() throws Exception {
        openReport();
        var selection = preview();
        var other = new Notebook(home, profile);
        other.saveDraft(room.paper.id(), 1, "Trees", "A newer version.");
        selection.accept().accept(selection.text());
        finish();
        assertFalse(Files.exists(library()));
        assertTrue(room.message.contains("已变化"), room.message);
    }

    @Test void leavingTheReportDropsThePendingPreviewAndTransportErrorsStayPrivate() throws Exception {
        openReport();
        StudioZotero.open(room, home, profile, query -> { throw new IOException("Private query and path"); });
        forms.remove().accept().accept(QUERY);
        finish();
        assertTrue(forms.isEmpty());
        assertFalse(room.message.contains("Private query"));
        search();
        press("report_close");
        finish();
        assertEquals(ResearchSession.Screen.ASSISTANTS, room.screen);
        assertTrue(forms.isEmpty());
        assertFalse(Files.exists(library()));
    }

    @Test void changingLocalRegistrationWhileReviewingCancelsImport() throws Exception {
        HttpServer models = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        models.createContext("/v1/models", exchange -> {
            try (exchange) {
                byte[] body = """
                        {"models":[{"slug":"gpt-6-astra","display_name":"Test","visibility":"list",
                        "supported_reasoning_levels":["xhigh"]}]}
                        """.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        models.start();
        try {
            var advisor = SyntheticAdvisor.open(home, home.resolve("profile"), models.getAddress().getPort());
            room = new ResearchSession(home, home.resolve("profile"), false, advisor);
            openReport();
            var selection = preview();
            var id = advisor.addAccount("合成账号");
            advisor.login(id);
            advisor.selectAccount(id);
            selection.accept().accept(selection.text());
            finish();
            assertFalse(Files.exists(library()));
        } finally {
            models.stop(0);
        }
    }
}
