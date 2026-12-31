package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_A;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

/** Offscreen desktop input over synthetic papers. Never grant permission to send a passage. */
@Timeout(90)
final class StudioReadingJourneyTest {
    private static final String FIRST = "Private opening paragraph.";
    private static final String LAST = "Private concluding paragraph.";
    private static final String REVISION = "修订段落，保留下文。\n".repeat(820) + "本机修订的结尾段。";
    @TempDir Path home;

    @Test void localLoadingIsPrivateAndCannotReopenAfterCancellationOrLeavingTheReader() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.nativeEditor();
            room.notebook.importPdf(Files.write(home.resolve("private.pdf"), manuscript()));
            click(room, "library", "book_0", "reader");
            // Do not tick until after the local action. Even a completed extraction is still queued.
            clickNow(room, "reading_open");
            room.nativeCapture(() -> fail("The loading page is private"));
            assertPrivate(room, room.screenshot());
            desktopOnly(room, "library");
            click(room, "cancel");
            room.tick();
            assertNotNull(control(room, "reading_open"));
            clickNow(room, "reading_open");
            click(room, "library", "book_0", "reader");
            room.tick();
            assertNotNull(control(room, "reading_open"));
            click(room, "reading_open", "library");
            assertNull(room.reading);
            assertEquals("LIBRARY", room.state().path("screen").asText());
        }
    }

    // Includes multiple asynchronous document loads in two independent sessions.
    @Test @Timeout(300)
    void offlineCorrectionsStayWithThePhysicalPageAndEditionAcrossRestarts() throws Exception {
        byte[] pdf = manuscript();
        Path profile = home.resolve("profile");
        try (var room = new ResearchSession(home, profile, false)) {
            room.nativeEditor();
            assertFalse(room.advisor.signedIn());
            var store = room.notebook.store();
            store.create("trees", "Trees");
            // Even identical PDF bytes in a new edition cannot inherit the old correction.
            store.saveDraft("trees", "first source", pdf);
            store.saveDraft("trees", "second source", pdf);
            click(room, "library", "book_0", "older", "reader");
            assertEquals(1, room.edition);
            assertEquals(3, room.pages);
            desktopOnly(room, "reading_open");
            click(room, "reading_open");
            room.nativeCapture(() -> fail("Private reading must not reach the framebuffer capture"));
            byte[] mask = room.screenshot();
            assertTrue(mask.length > 0);
            assertPrivate(room, mask);
            for (String key : List.of("RIGHT", "ESCAPE", "ENTER")) {
                assertThrows(IllegalArgumentException.class,
                        () -> room.execute("ui_key", JSON.createObjectNode().put("key", key)));
            }
            desktopOnly(room, "reading_next");
            desktopOnly(room, "reading_edit");
            click(room, "reading_jump");
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            room.chatText("2");
            click(room, "form_confirm");
            assertNull(control(room, "reading_prev"), "An image-only page must not change the selected passage");
            click(room, "reading_next");
            key(room, "LEFT");
            key(room, "RIGHT");
            click(room, "reading_edit");
            assertTrue(room.formOpen());
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            room.chatText(REVISION);
            desktopOnly(room, "form_confirm");
            assertPrivate(room, mask);
            click(room, "form_confirm");
            assertFalse(room.formOpen());
            for (String mode : List.of("chinese", "notes", "source", "parallel")) {
                click(room, "reading_" + mode);
                var archive = archive(room, pdf);
                assertEquals(1, archive.index());
                assertEquals(mode, archive.mode());
                assertEquals(REVISION, archive.get(3, 1, LAST).revision());
                assertNull(archive.get(1, 1, FIRST));
            }
            assertPrivate(room, mask);
            click(room, "reading_pdf");
            assertEquals(3, room.state().path("page").asInt());
            assertEquals("first source", store.readVersion("trees", 1));
            assertArrayEquals(pdf, store.readPdf("trees", 1, 32 << 20));
            assertTrue(BudgetLog.load(profile).receipts().isEmpty());
        }
        try (var room = new ResearchSession(home, profile, false)) {
            room.nativeEditor();
            click(room, "library", "book_0", "reader", "next", "next", "reading_open");
            assertEquals(2, room.edition);
            assertNull(archive(room, pdf).get(3, 1, LAST));
            click(room, "reading_edit");
            assertTrue(room.formOpen());
            assertNull(control(room, "form_confirm"), "A new edition should open with a blank correction");
            click(room, "form_cancel", "reading_pdf", "older", "reader", "next", "next", "reading_open");
            assertEquals(1, room.edition);
            assertEquals("parallel", archive(room, pdf).mode());
            assertEquals(REVISION, archive(room, pdf).get(3, 1, LAST).revision());
            click(room, "reading_edit");
            assertNotNull(control(room, "form_confirm"), "The previous correction should be editable offline");
            click(room, "form_cancel", "reading_prev", "reading_pdf");
            assertEquals(1, room.state().path("page").asInt());
            assertEquals(2, room.paper.versions().size());
        }
    }

    @Test void jumpInsideCompanionReadingKeepsCorrectionsOnFourDigitPages() throws Exception {
        byte[] pdf = manuscript(1001);
        Path profile = home.resolve("profile");
        try (var room = new ResearchSession(home, profile, false)) {
            room.nativeEditor();
            room.notebook.importPdf(Files.write(home.resolve("long-book.pdf"), pdf));
            click(room, "library", "book_0", "reader", "reading_open", "reading_jump");
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            room.chatText("2147483648");
            click(room, "form_confirm");
            assertNull(control(room, "reading_prev"));
            click(room, "reading_jump");
            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            room.chatText("１００１");
            click(room, "form_confirm");
            assertNull(control(room, "reading_next"));
            click(room, "reading_edit");
            room.chatText("末页的本地修订");
            click(room, "form_confirm", "reading_pdf");
            assertEquals(1001, room.state().path("page").asInt());
            var saved = archive(room, pdf);
            assertEquals("末页的本地修订", saved.get(1001, 1, LAST).revision());
            assertNull(saved.get(1, 1, FIRST));
            click(room, "reading_open", "reading_edit");
            assertNotNull(control(room, "form_confirm"));
            click(room, "form_cancel");
            assertTrue(BudgetLog.load(profile).receipts().isEmpty());
        }
    }

    @Test void reopeningTheSamePdfPageRestoresItsSecondPassage() throws Exception {
        byte[] pdf = PaperPdf.draft("Paths", "Given a finite graph, count the edges along a single path.\n".repeat(30));
        Path profile = home.resolve("profile");
        try (var room = new ResearchSession(home, profile, false)) {
            room.nativeEditor();
            room.notebook.importPdf(Files.write(home.resolve("paths.pdf"), pdf));
            click(room, "library", "book_0", "reader", "reading_open");
            assertEquals(1, room.pages);
            assertNull(control(room, "reading_prev"));
            assertNotNull(control(room, "reading_down"));
            key(room, "DOWN");
            assertNotNull(control(room, "reading_up"));
            room.chatWheel(1);
            assertNull(control(room, "reading_up"));
            click(room, "reading_next", "reading_notes");
            key(room, "ESCAPE");
            assertNotNull(control(room, "reading_open"));
            assertEquals(1, archive(room, pdf).index());
        }
        try (var room = new ResearchSession(home, profile, false)) {
            room.nativeEditor();
            click(room, "library", "book_0", "reader", "reading_open");
            assertEquals("notes", archive(room, pdf).mode());
            click(room, "reading_prev");
            assertEquals(0, archive(room, pdf).index());
            assertNull(control(room, "reading_prev"));
        }
    }

    @Test void cancellingTheUsageNoticeKeepsBothTranslationScopesUnsentAndUnacknowledged() throws Exception {
        Path profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.nativeEditor();
            room.accounts.refresh.close();
            room.execution.save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
            room.notebook.importPdf(Files.write(home.resolve("trees.pdf"), manuscript()));
            click(room, "library", "book_0", "reader", "reading_open");
            for (String id : List.of("reading_translate", "reading_all")) {
                desktopOnly(room, id);
                click(room, id);
                assertFalse(room.approval.showing());
                assertFalse(room.state().path("busy").asBoolean());
            }
            advisor.login(advisor.addAccount("Private lab"));
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(),
                    List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
            byte[] mask = room.screenshot();
            for (String id : List.of("reading_translate", "reading_all")) {
                click(room, id);
                assertTrue(room.approval.showing(), () -> room.message);
                assertPrivate(room, mask);
                assertNull(control(room, "approval_next"));
                assertNull(control(room, "approval_back"));
                desktopOnly(room, "approval_confirm");
                click(room, "approval_cancel");
                assertFalse(room.approval.showing());
                assertFalse(StudioUsageNotice.known(profile));
                assertTrue(BudgetLog.load(profile).receipts().isEmpty());
                assertFalse(room.researchInProgress());
            }
        }
    }

    private static StudioReadingArchive archive(ResearchSession room, byte[] pdf) throws IOException {
        return StudioReadingArchive.open(room.profile, room.collection, room.paper.id(), room.edition,
                StudioReadTools.hash(pdf));
    }

    private static void assertPrivate(ResearchSession room, byte[] mask) throws IOException {
        var state = room.state();
        assertEquals("READER", state.path("screen").asText());
        assertEquals(3, state.path("pages").asInt());
        assertTrue(state.has("bookmarkCount") && state.has("bookmarked") && state.has("matchingPages"));
        assertTrue(state.path("shortcuts").isEmpty());
        assertTrue(state.path("controls").valueStream().allMatch(c -> c.path("nativeOnly").asBoolean()));
        for (String value : List.of(FIRST, LAST, REVISION, "Private lab", "gpt-6-astra")) {
            assertFalse(state.toString().contains(value), value);
        }
        assertArrayEquals(mask, room.screenshot());
    }

    private static JsonNode control(ResearchSession room, String id) {
        return room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElse(null);
    }

    private static ObjectNode point(ResearchSession room, String id) {
        var button = control(room, id);
        assertNotNull(button, () -> id + " on " + room.screen + " " + room.message);
        return JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
    }

    private static void desktopOnly(ResearchSession room, String id) {
        var at = point(room, id);
        assertTrue(control(room, id).path("nativeOnly").asBoolean(), id);
        assertThrows(IllegalArgumentException.class, () -> room.execute("press", JSON.createObjectNode().put("id", id)));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
    }

    private static void key(ResearchSession room, String key) {
        assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", key)).path("ok").asBoolean(), key);
    }

    private static void clickNow(ResearchSession room, String id) {
        var at = point(room, id);
        assertTrue(room.input("ui_click", at).path("ok").asBoolean(), () -> id + " " + room.message);
        room.nativeRelease(at.get("x").intValue(), at.get("y").intValue());
    }

    private static void click(ResearchSession room, String... ids) throws InterruptedException {
        for (String id : ids) {
            clickNow(room, id);
            while (!room.progress.isEmpty()) {
                room.tick();
                Thread.sleep(5);
            }
        }
    }

    private static byte[] manuscript() throws IOException {
        return manuscript(3);
    }

    private static byte[] manuscript(int pages) throws IOException {
        try (var doc = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int i = 0; i < pages; i++) {
                var page = new PDPage();
                doc.addPage(page);
                if (i > 1 && i < pages - 1) continue;
                try (var out = new PDPageContentStream(doc, page)) {
                    if (i == 1) {
                        var scan = new BufferedImage(12, 12, BufferedImage.TYPE_INT_RGB);
                        out.drawImage(LosslessFactory.createFromImage(doc, scan), 10, 10);
                    } else {
                        out.beginText();
                        out.setFont(font, 12);
                        out.newLineAtOffset(40, 700);
                        out.showText(i == 0 ? FIRST : LAST);
                        out.endText();
                    }
                }
            }
            var bytes = new ByteArrayOutputStream();
            doc.save(bytes);
            return bytes.toByteArray();
        }
    }
}
