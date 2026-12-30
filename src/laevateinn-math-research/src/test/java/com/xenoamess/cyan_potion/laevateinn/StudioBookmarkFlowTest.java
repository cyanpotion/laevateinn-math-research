package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.window.DesktopPaths;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Headless actions use the same book, edition and page commands as the room controls. */
final class StudioBookmarkFlowTest {
    private static final String TITLE = "Counting paths";
    @TempDir Path root;

    @Test void anArticleWithoutABuildReceiptCannotUseTheLongNotePreview() throws IOException {
        Path profile = root.resolve("profile");
        var notebook = new Notebook(root, profile);
        String id = notebook.start(notebook.topics().add(TITLE, "How many?").id(), "stable").id();
        try (var doc = new PDDocument()) {
            for (int page = 0; page <= PaperPdf.MAX_PAGES; page++) doc.addPage(new PDPage());
            var output = new ByteArrayOutputStream();
            doc.save(output);
            notebook.store().saveDraft(id, ArticleSource.write(TITLE, "A count."), output.toByteArray());
        }
        try (var room = new ResearchSession(root, profile, false)) {
            press(room, "library");
            assertEquals(id, room.papers.getFirst().id());
            assertThrows(IllegalArgumentException.class,
                    () -> room.execute("press", JSON.createObjectNode().put("id", "book_0")));
            assertNull(room.pdf);
        }
    }

    @Test void aLongEditedNoteRetainsItsLastPageAcrossRestart() throws IOException {
        Path profile = root.resolve("profile");
        String body = "a\n".repeat(18_500) + "End of the note.";
        String id;
        byte[] original;
        try (var room = new ResearchSession(root, profile, false)) {
            id = start(room, "Which page ends this note?");
            save(room, body);
            assertEquals(501, room.pages);
            press(room, "reader");
            room.showPage(500);
            assertNotNull(room.pdf);
            var snapshot = room.notebook.readingPdf(id, 1);
            assertFalse(snapshot.compiled());
            original = snapshot.bytes();
            assertThrows(PaperPdf.PageLimitExceeded.class, () -> PaperPdf.validate(original));
        }
        try (var room = new ResearchSession(root, profile, false)) {
            press(room, "library");
            press(room, "last_page");
            assertEquals(ResearchSession.Screen.READER, room.screen);
            assertEquals(id, room.paper.id());
            assertEquals(501, room.state().path("page").asInt());
            assertNotNull(room.pdf);
            assertEquals(body, room.notebook.draft(id, 1).orElseThrow().body());
            assertArrayEquals(original, room.notebook.readingPdf(id, 1).bytes());
        }
    }

    @Test void restartReopensTheOldPageAndNeverSubstitutesASameTitleOnAnotherShelf() throws IOException {
        Path home = Files.createDirectory(root.resolve("game"));
        Path profile = Files.createDirectory(root.resolve("profile"));
        Path original = Files.createDirectory(home.resolve("researches"));
        Path other = Files.createDirectory(root.resolve("second collection"));
        String otherId;
        // Seed an unrelated same-title paper independently of the player's topic pool.
        Path secondProfile = Files.createDirectory(root.resolve("other profile"));
        try (var room = reopen(home, secondProfile, other)) {
            otherId = start(room, "Count paths on cycles.");
            save(room, longBody("Cycle"));
            assertTrue(room.pages > 1);
        }
        String id;
        BufferedImage second;
        int pages;
        try (var room = reopen(home, profile, original)) {
            id = start(room, "Count paths on trees.");
            assertNotEquals(otherId, id);
            save(room, longBody("Tree"));
            pages = room.pages;
            assertTrue(pages > 1);
            save(room, "Only the revised statement remains.");
            assertEquals(2, room.edition);
            assertEquals(1, room.pages);
            press(room, "reader");
            press(room, "older");
            BufferedImage first = room.pdf;
            press(room, "next");
            assertEquals(2, room.state().path("page").asInt());
            second = room.pdf;
            assertFalse(java.util.Arrays.equals(pixels(first), pixels(second)));
            assertEquals(new StudioLibraryMark.Mark(id, 1, 1), StudioLibraryMark.load(profile).orElseThrow());
        }
        try (var room = new ResearchSession(home, profile, false)) {
            assertEquals(original, room.collection);
            resume(room, id, pages, second);
        }
        try (var room = reopen(home, profile, other)) {
            press(room, "library");
            assertEquals(otherId, room.papers.getFirst().id());
            assertEquals(TITLE, room.papers.getFirst().title());
            press(room, "last_page");
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
            assertNull(room.paper);
            assertNull(room.pdf);
            assertEquals(0, room.state().path("page").asInt());
            assertTrue(room.message.contains("找不到"));
            assertEquals(new StudioLibraryMark.Mark(id, 1, 1), StudioLibraryMark.load(profile).orElseThrow());
        }
        try (var room = reopen(home, profile, original)) {
            resume(room, id, pages, second);
            press(room, "newer");
            assertEquals(2, room.edition);
            assertEquals(1, room.state().path("page").asInt());
        }
    }

    private static void resume(ResearchSession room, String id, int pages, BufferedImage expected) {
        press(room, "library");
        press(room, "last_page");
        assertEquals(ResearchSession.Screen.READER, room.screen);
        assertEquals(id, room.paper.id());
        var state = room.state();
        assertEquals(2, state.path("versions").asInt());
        assertEquals(1, state.path("edition").asInt());
        assertEquals(2, state.path("page").asInt());
        assertEquals(pages, state.path("pages").asInt());
        assertEquals(expected.getWidth(), room.pdf.getWidth());
        assertEquals(expected.getHeight(), room.pdf.getHeight());
        assertArrayEquals(pixels(expected), pixels(room.pdf));
    }

    private static int[] pixels(BufferedImage page) {
        return page.getRGB(0, 0, page.getWidth(), page.getHeight(), null, 0, page.getWidth());
    }

    private static String longBody(String kind) {
        return IntStream.rangeClosed(1, 115).mapToObj(n -> kind + " case " + n + ".")
                .collect(Collectors.joining("\n"));
    }

    private static String start(ResearchSession room, String question) {
        press(room, "pool");
        assertTrue(room.execute("add_topic", JSON.createObjectNode().put("title", TITLE)
                .put("question", question)).path("ok").asBoolean());
        press(room, "start");
        return room.paper.id();
    }

    private static void save(ResearchSession room, String body) {
        assertTrue(room.execute("save_draft", JSON.createObjectNode().put("title", TITLE)
                .put("body", body)).path("ok").asBoolean());
    }

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private static ResearchSession reopen(Path home, Path profile, Path collection) throws IOException {
        // The directory picker is native-only. Boot with the same validated persisted setting.
        DesktopPaths.checkCollection(home, profile, collection);
        Files.writeString(profile.resolve("collection.txt"), collection.toString());
        return new ResearchSession(home, profile, false);
    }
}
