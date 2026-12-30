package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(90)
final class StudioReadToolsTest {
    @TempDir Path home;
    private static final String QUERY = "PRIVATE-TERM";

    private ResearchSession session() throws IOException {
        return new ResearchSession(home, home.resolve("profile"), false);
    }

    private static byte[] pdf() throws IOException {
        try (var doc = new PDDocument(); var bytes = new ByteArrayOutputStream()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (String text : List.of("Introduction", "Private-term private-term", "Proof", "Private-term")) {
                var page = new PDPage();
                doc.addPage(page);
                try (var writer = new PDPageContentStream(doc, page)) {
                    writer.beginText();
                    writer.setFont(font, 10);
                    writer.newLineAtOffset(30, 680);
                    writer.showText(text);
                    writer.endText();
                }
            }
            doc.save(bytes);
            return bytes.toByteArray();
        }
    }

    private static void start(ResearchSession s, int versions) throws IOException {
        byte[] content = pdf();
        var store = s.notebook.store();
        store.create("sample", "Finite trees");
        for (int i = 1; i <= versions; i++) store.saveDraft("sample", "Revision " + i, content);
        for (var id : List.of("library", "book_0", "reader")) press(s, id);
        assertEquals(ResearchSession.Screen.READER, s.screen);
    }

    private static void press(ResearchSession s, String id) {
        assertTrue(s.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private static ObjectNode local(ResearchSession s, String id) {
        var control = s.state().path("controls").valueStream().filter(c -> c.path("id").asText().equals(id))
                .findFirst().orElseThrow(() -> new AssertionError("Missing control " + id));
        assertTrue(control.path("nativeOnly").asBoolean());
        return JSON.createObjectNode().put("x", control.path("x").intValue()).put("y", control.path("y").intValue());
    }

    private static void desktop(ResearchSession s, String id, String input) {
        s.editor = (title, initial, accept) -> accept.accept(input);
        assertTrue(s.input("ui_click", local(s, id)).path("ok").asBoolean(), id);
    }

    private static void finish(ResearchSession s) throws InterruptedException {
        while (!s.progress.isEmpty()) {
            s.tick();
            Thread.sleep(5);
        }
    }

    @Test void onlyTheDesktopCanEditOrWriteAndTheReaderKeepsOneBasedPageNumbers() throws Exception {
        try (var s = session()) {
            start(s, 1);
            press(s, "reader_zoom_in");
            for (String id : List.of("reader_jump", "reader_find", "reader_mark")) {
                ObjectNode at = local(s, id);
                assertThrows(IllegalArgumentException.class, () -> press(s, id));
                assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", at));
            }
            assertEquals(0, s.state().path("bookmarkCount").asInt(-1));
            for (String invalid : List.of("0", "-1", "5", "1.2", "1\n2", "9999999", "")) {
                desktop(s, "reader_jump", invalid);
                assertEquals(1, s.state().path("page").asInt());
            }
            desktop(s, "reader_jump", " ４ ");
            assertEquals(4, s.state().path("page").asInt());
            assertEquals(90, s.readZoom);
            assertEquals(3, StudioLibraryMark.load(s.profile, s.collection).orElseThrow().page());
            press(s, "scroll_down");
            assertEquals(40, s.readOffset);
            desktop(s, "reader_jump", "4");
            assertEquals(0, s.readOffset);
        }
    }

    @Test void localSearchReturnsOnlyPageCountsAndCyclesFromArbitraryPositions() throws Exception {
        try (var s = session()) {
            start(s, 1);
            desktop(s, "reader_find", QUERY);
            finish(s);
            assertEquals(2, s.state().path("matchingPages").asInt(), s.message);
            assertEquals(2, s.state().path("page").asInt());
            assertFalse(s.state().toString().contains(QUERY));
            assertFalse(s.message.contains(QUERY));
            press(s, "reader_hit_prev");
            assertEquals(4, s.state().path("page").asInt());
            press(s, "reader_hit_next");
            assertEquals(2, s.state().path("page").asInt());
            press(s, "next");
            assertEquals(3, s.state().path("page").asInt());
            press(s, "reader_hit_next");
            assertEquals(4, s.state().path("page").asInt());
            desktop(s, "reader_mark", "");
            assertControlsSeparate(s);
            press(s, "reader_fit");
            assertControlsSeparate(s);
            desktop(s, "reader_find", "nothing here");
            finish(s);
            assertEquals(0, s.state().path("matchingPages").asInt(-1));
            assertThrows(IllegalArgumentException.class, () -> press(s, "reader_hit_prev"));
            assertTrue(s.state().path("bookmarked").asBoolean());
            press(s, "reader_close");
            assertFalse(s.state().has("matchingPages"));
        }
    }

    private static void assertControlsSeparate(ResearchSession s) throws IOException {
        var canvas = new StudioCanvas();
        canvas.paint(s);
        for (var control : canvas.controls) {
            if (!control.id().startsWith("reader_")) continue;
            var box = new Rectangle(control.x(), control.y(), control.w(), control.h());
            assertFalse(box.intersects(180, 109, 1080, 620));
            assertTrue(canvas.controls.stream().noneMatch(other -> other != control
                    && box.intersects(other.x(), other.y(), other.w(), other.h())), control.id());
        }
    }

    @Test void bookmarksSurviveRestartAndIdenticalPdfBytesDoNotMixEditions() throws Exception {
        try (var s = session()) {
            start(s, 2);
            desktop(s, "reader_mark", "");
            desktop(s, "reader_jump", "3");
            desktop(s, "reader_mark", "");
            assertEquals(2, s.state().path("bookmarkCount").asInt());
            press(s, "reader_zoom_out");
            press(s, "reader_mark_next");
            assertEquals(1, s.state().path("page").asInt());
            assertEquals(70, s.readZoom);
            press(s, "reader_mark_next");
            assertEquals(3, s.state().path("page").asInt());
            press(s, "older");
            press(s, "reader");
            assertEquals(0, s.state().path("bookmarkCount").asInt(-1));
            assertFalse(s.state().path("bookmarked").asBoolean());
        }
        try (var reopened = session()) {
            for (var id : List.of("library", "book_0", "reader")) press(reopened, id);
            assertEquals(2, reopened.state().path("bookmarkCount").asInt());
            assertTrue(reopened.state().path("bookmarked").asBoolean());
            desktop(reopened, "reader_mark", "");
            assertFalse(reopened.state().path("bookmarked").asBoolean());
            press(reopened, "reader_mark_next");
            assertEquals(3, reopened.state().path("page").asInt());
        }
    }

    @Test void outOfRangeSavedPagesAreNotNavigatedOrOverwritten() throws Exception {
        try (var s = session()) {
            start(s, 1);
            String hash = StudioReadTools.hash(s.notebook.store().readPdf("sample", 1, 32 << 20));
            press(s, "reader_close");
            StudioPageMarks.toggle(s.profile, s.collection, "sample", 1, hash, 4);
            press(s, "reader");
            assertEquals(0, s.state().path("bookmarkCount").asInt(-1));
            assertThrows(IllegalArgumentException.class, () -> press(s, "reader_mark_next"));
            desktop(s, "reader_mark", "");
            assertEquals(List.of(4), StudioPageMarks.load(s.profile, s.collection, "sample", 1, hash));
            assertEquals(1, s.state().path("page").asInt());
        }
    }

    @Test void switchingEditionsDiscardsDelayedInputAndUnappliedResults() throws Exception {
        try (var s = session()) {
            start(s, 2);
            var delayed = new AtomicReference<Consumer<String>>();
            s.editor = (title, text, accept) -> delayed.set(accept);
            assertTrue(s.input("ui_click", local(s, "reader_jump")).path("ok").asBoolean());
            press(s, "older");
            press(s, "reader");
            delayed.get().accept("4");
            assertEquals(1, s.state().path("page").asInt());
            desktop(s, "reader_find", QUERY);
            press(s, "newer");
            press(s, "reader");
            finish(s);
            assertEquals(2, s.edition);
            assertEquals(1, s.state().path("page").asInt());
            assertEquals(0, s.state().path("matchingPages").asInt(-1));
        }
    }
}
