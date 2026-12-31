package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise local clicks with an injected editor and file manager, without opening desktop windows. */
final class StudioFolderJourneyTest {
    @TempDir Path root;

    @Test void switchingCollectionsResolvesTheSamePaperIdAgainstTheActiveShelf() throws IOException, InterruptedException {
        var home = root.resolve("game");
        var first = new PaperStore(home.resolve("researches"));
        var secondShelf = root.resolve("第二书架 Læ");
        var second = new PaperStore(secondShelf);
        var oldPaper = first.create("paths", "Counting paths");
        var newPaper = second.create(oldPaper.id(), oldPaper.title());
        first.saveDraft(oldPaper.id(), "Original collection", null);
        second.saveDraft(newPaper.id(), "First edition", null);
        second.saveDraft(newPaper.id(), "Second edition", null);

        var opened = new ArrayList<Path>();
        try (var room = new ResearchSession(home, root.resolve("player"), false)) {
            room.fileManager = opened::add;
            click(room, "library", "book_0", "folder");
            assertEquals(List.of(oldPaper.directory()), opened);

            room.editor = (title, initial, accept) -> {
                assertEquals(home.resolve("researches"), Path.of(initial));
                accept.accept(secondShelf.toString());
            };
            click(room, "settings", "collection");
            awaitShelf(room);
            assertEquals(secondShelf, room.collection, () -> room.message);
            assertNull(room.paper);
            click(room, "library", "book_0", "folder");
            assertEquals(2, room.edition);
            assertEquals(List.of(oldPaper.directory(), newPaper.directory()), opened);

            click(room, "older", "paper_tools");
            assertEquals(1, room.edition);
            var folder = point(room, "folder");
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", folder));
            assertThrows(IllegalArgumentException.class,
                    () -> room.execute("press", JSON.createObjectNode().put("id", "folder")));
            click(room, "folder");
            assertEquals(List.of(oldPaper.directory(), newPaper.directory(), newPaper.directory()), opened);

            // A same-ID copy appeared after opening the tools. Require a unique match on every click.
            opened.clear();
            var duplicate = Files.move(oldPaper.directory(), secondShelf.resolve("other copy"));
            room.editor = (title, initial, accept) -> fail("An ambiguous path must not be offered for copying");
            assertFalse(room.input("ui_click", folder).path("ok").asBoolean());
            assertTrue(opened.isEmpty());
            Files.move(duplicate, oldPaper.directory());
            click(room, "folder");
            assertEquals(List.of(newPaper.directory()), opened);
        }
    }

    @Test void importedPaperOpensOnlyTheLocalCopyAndRejectsAReplacedDirectory() throws IOException, InterruptedException {
        Path source = Files.write(root.resolve("reading.pdf"), PaperPdf.draft("Reading", "An imported paper."));
        var opened = new ArrayList<Path>();
        try (var room = new ResearchSession(root.resolve("game"), root.resolve("player"), false)) {
            room.fileManager = opened::add;
            room.nativeEditor();
            room.pdfImportChooser = reply -> reply.complete(List.of(source), "");
            click(room, "library", "import");
            assertFalse(room.formOpen());
            assertNull(room.paper);
            awaitShelf(room);
            assertEquals(ResearchSession.Screen.DESK, room.screen, () -> room.message);
            assertEquals(Notebook.Kind.IMPORTED, room.kind);
            Path copy = room.paper.directory();
            assertTrue(copy.startsWith(room.collection.toRealPath()));
            assertArrayEquals(Files.readAllBytes(source), Files.readAllBytes(copy.resolve("editions/v001/main.pdf")));
            click(room, "library", "book_0", "paper_tools", "folder");
            assertEquals(List.of(copy), opened);

            var folder = point(room, "folder");
            Files.move(copy, root.resolve("relocated"));
            Files.writeString(copy, "Unrelated file");
            room.editor = (title, initial, accept) -> fail("A stale path must not be offered for copying");
            assertFalse(room.input("ui_click", folder).path("ok").asBoolean());
            assertEquals(List.of(copy), opened);
            assertEquals("Unrelated file", Files.readString(copy));
        }
    }

    private static void awaitShelf(ResearchSession room) throws InterruptedException {
        long start = System.nanoTime();
        room.tick();
        while (room.switchingCollection() || !room.progress.isEmpty()) {
            assertTrue(System.nanoTime() - start < Duration.ofSeconds(30).toNanos(), () -> room.progress);
            Thread.sleep(10);
            room.tick();
        }
    }

    private static ObjectNode point(ResearchSession room, String id) {
        var control = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst()
                .orElseThrow(() -> new AssertionError("Missing control " + id));
        if (id.equals("folder")) assertTrue(control.path("nativeOnly").asBoolean());
        return JSON.createObjectNode().put("x", control.path("x").asInt()).put("y", control.path("y").asInt());
    }

    private static void click(ResearchSession room, String... ids) {
        for (String id : ids) {
            assertTrue(room.input("ui_click", point(room, id)).path("ok").asBoolean(), id);
        }
    }
}
