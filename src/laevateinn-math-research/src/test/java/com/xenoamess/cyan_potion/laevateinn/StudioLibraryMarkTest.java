package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioLibraryMark.Mark;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;

import static com.xenoamess.cyan_potion.laevateinn.StudioLibraryMark.load;
import static com.xenoamess.cyan_potion.laevateinn.StudioLibraryMark.save;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioLibraryMarkTest {
    @TempDir Path root;

    private Path recordFile() throws IOException {
        try (var entries = Files.list(root)) {
            var saved = entries.toList();
            assertEquals(1, saved.size());
            return saved.getFirst();
        }
    }

    @Test void missingReadIsPassiveAndEachProfileRecoversItsOwnLatestEditionAndZeroBasedPage() throws IOException {
        Path other = root.resolve("档案 Lævateinn");
        assertTrue(load(other).isEmpty());
        assertFalse(Files.exists(other));
        save(root, "CON", 3, 2);
        save(root, "Draft-A_1", 2, 0);
        assertFalse(Files.readString(recordFile()).contains("CON"));
        assertFalse(Files.readString(recordFile()).contains(root.toString()));
        save(other, "x".repeat(96), Integer.MAX_VALUE, Integer.MAX_VALUE);
        assertEquals(new Mark("Draft-A_1", 2, 0), load(root).orElseThrow());
        assertEquals(new Mark("x".repeat(96), Integer.MAX_VALUE, Integer.MAX_VALUE), load(other).orElseThrow());
    }

    @Test void switchingShelvesWithTheSamePaperIdNeverReusesUnrelatedCoordinates() throws IOException {
        Path first = Files.createDirectory(root.resolve("first-private-shelf"));
        Path second = Files.createDirectory(root.resolve("second-private-shelf"));
        Path player = root.resolve("player");
        assertTrue(load(player, first).isEmpty());
        assertFalse(Files.exists(player));
        var mark = new Mark("A".repeat(96), Integer.MAX_VALUE, Integer.MAX_VALUE);
        save(player, first, mark.paperId(), mark.edition(), mark.page());
        Path file = player.resolve("last-reading.tsv");
        String protectedData = Files.readString(file);
        assertFalse(protectedData.contains("first-private-shelf"));
        assertThrows(IOException.class, () -> load(player, second));
        assertEquals(protectedData, Files.readString(file));
        assertEquals(mark, load(player, first.resolve(".")).orElseThrow());
        // Identical coordinates still require rebinding after choosing a paper on another shelf.
        save(player, second, mark.paperId(), mark.edition(), mark.page());
        assertNotEquals(protectedData, Files.readString(file));
        assertThrows(IOException.class, () -> load(player, first));
        assertEquals(mark, load(player, second).orElseThrow());
    }

    @Test void oldUnscopedPositionIsKeptUntilTheReaderExplicitlyOpensAPaper() throws IOException {
        Path player = root.resolve("player");
        Path collection = Files.createDirectory(root.resolve("collection"));
        save(player, "old", 3, 2);
        var legacy = new Mark("old", 3, 2);
        assertThrows(IOException.class, () -> load(player, collection));
        assertEquals(legacy, load(player).orElseThrow());
        save(player, collection, "old", 3, 2);
        assertEquals(legacy, load(player, collection).orElseThrow());
        Path file = player.resolve("last-reading.tsv");
        String broken = Files.readString(file).stripTrailing() + "X\n";
        Files.writeString(file, broken);
        assertThrows(IOException.class, () -> save(player, collection, "other", 1, 0));
        assertEquals(broken, Files.readString(file));
    }

    @Test void restoredShelfWithFewerPagesOrMissingEditionReturnsToTheLibraryWithoutMovingTheMark()
            throws IOException {
        Path player = root.resolve("player");
        Path collection = root.resolve("researches");
        var store = new PaperStore(collection);
        store.create("book", "Paths");
        store.saveDraft("book", "Shorter revision", PaperPdf.draft("Paths", "One page."));
        store.saveDraft("book", "No remaining PDF", null);
        try (var room = new ResearchSession(root, player, false)) {
            for (Mark unavailable : List.of(new Mark("book", 1, 1), new Mark("book", 2, 0), new Mark("book", 3, 0))) {
                save(player, collection, unavailable.paperId(), unavailable.edition(), unavailable.page());
                assertTrue(room.execute("press", JSON.createObjectNode().put("id", "last_page")).path("ok").asBoolean());
                assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
                assertNull(room.paper);
                assertNull(room.pdf);
                assertEquals(unavailable, load(player, collection).orElseThrow());
            }
            save(player, collection, "book", 1, 0);
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", "last_page")).path("ok").asBoolean());
            assertEquals(ResearchSession.Screen.DESK, room.screen);
            assertEquals(1, room.edition);
            assertEquals(1, room.pages);
        }
    }

    @Test void invalidCoordinatesAndIdsLeavePreviousMarkAlone() throws IOException {
        save(root, "Book", 1, 0);
        for (String id : List.of("", "a/b", "file.pdf", "../anything", "a\nb", "a".repeat(97))) {
            assertThrows(IOException.class, () -> save(root, id, 1, 1));
        }
        assertThrows(IOException.class, () -> save(root, null, 1, 1));
        assertThrows(IOException.class, () -> save(root, "valid", 0, 0));
        assertThrows(IOException.class, () -> save(root, "valid", 1, -1));
        assertEquals(new Mark("Book", 1, 0), load(root).orElseThrow());
    }

    @Test void damagedRecordsAreNotSilentlyReplacedAndHardLinksRemainUntouched() throws IOException {
        save(root, "A", 1, 0);
        Path file = recordFile();
        String original = Files.readString(file);
        for (String bad : List.of("", original.stripTrailing(), original.repeat(2), "x".repeat(129),
                "v1\tB\t1\t2147483648\n", "v1\tB\t1\t-1\n", "v2\tB\t1\t1\n")) {
            Files.writeString(file, bad);
            assertThrows(IOException.class, () -> load(root));
            assertThrows(IOException.class, () -> save(root, "B", 2, 1));
            assertEquals(bad, Files.readString(file));
        }
        Files.writeString(file, original);
        Path alias = Files.createLink(root.resolve("other"), file);
        assertThrows(IOException.class, () -> load(root));
        assertThrows(IOException.class, () -> save(root, "B", 2, 1));
        assertEquals(original, Files.readString(alias));
    }

    @Test void simultaneousTurnsOnlyPersistAWholePosition() throws Exception {
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = workers.submit(() -> { save(root, "A", 1, 5); return null; });
            var b = workers.submit(() -> { save(root, "B", 3, 0); return null; });
            a.get();
            b.get();
        }
        assertTrue(List.of(new Mark("A", 1, 5), new Mark("B", 3, 0)).contains(load(root).orElseThrow()));
        recordFile();
    }
}
