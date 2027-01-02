package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.reading.ItchLibrary;
import com.xenoamess.cyan_potion.laevateinn.reading.BookshelfServer;
import com.xenoamess.cyan_potion.laevateinn.reading.ReadingShelf.Book;
import com.xenoamess.cyan_potion.laevateinn.reading.ReadingShelf.Edition;
import com.xenoamess.cyan_potion.laevateinn.reading.ReadingShelf.Snapshot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.StudioBookshelf.Tab;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
final class StudioBookshelfTest {
    private static final String APPS = "laevateinn.reading.apps";
    @TempDir Path root;
    private String oldApps;

    @BeforeEach void isolate() throws Exception {
        oldApps = System.setProperty(APPS, Files.createDirectory(root.resolve("apps")).toString());
    }

    @AfterEach void restore() {
        if (oldApps == null) System.clearProperty(APPS);
        else System.setProperty(APPS, oldApps);
    }

    @Test void readingNeverOpensAPaperAndBothEditionsResumeIndependently() throws Exception {
        var english = Files.writeString(root.resolve("Synthetic-private-en.txt"), "A short sentence.\n".repeat(120));
        var chinese = Files.writeString(root.resolve("Synthetic-private-zh-CN.txt"), "一段文字。\n".repeat(60));
        try (var room = open()) {
            room.language.texts().setLanguage("zh-CN");
            room.fileChooser = (kind, answer) -> answer.complete(List.of(english, chinese), "");
            click(room, "bookshelf_import");
            idle(room);
            assertEquals("LOCAL", state(room).path("tab").asText());
            assertEquals(1, state(room).path("count").asInt());
            assertEquals(2, state(room).path("editions").asInt());
            assertEquals("zh-CN", room.bookshelf.version().language());
            press(room, "bookshelf_edition_next");
            press(room, "bookshelf_favorite");
            idle(room);
            assertEquals("en", room.bookshelf.version().language());
            press(room, "bookshelf_favorites", "bookshelf_open_0");
            idle(room);
            assertEquals(3, state(room).path("pages").asInt());
            assertTrue(room.readerZoomAvailable());
            assertEquals(ResearchSession.Screen.LIBRARY, room.screen);
            assertNull(room.paper);
            assertNull(room.pdf);
            assertEquals(0, room.pages);
            assertEquals(0, room.papers.size());
            assertFalse(room.state().toString().contains("Synthetic-private"));
            for (String id : List.of("chat", "reader_find", "desk_cite", "reader_mark", "reading_open", "import")) {
                assertNull(control(room, id), id);
            }
            key(room, "RIGHT");
            idle(room);
            assertEquals(2, state(room).path("page").asInt());
            key(room, "DOWN");
            assertEquals(40, state(room).path("offset").asInt());
            key(room, "ZOOM_IN");
            assertEquals(90, state(room).path("zoom").asInt());
            press(room, "bookshelf_whole");
            assertEquals(0, state(room).path("offset").asInt());
            assertNull(control(room, "bookshelf_down"));
            press(room, "bookshelf_fit", "bookshelf_edition_next");
            idle(room);
            assertEquals("en", room.bookshelf.version().language());
            assertEquals(1, state(room).path("page").asInt());
            key(room, "END");
            idle(room);
            assertEquals(5, state(room).path("page").asInt());
            press(room, "bookshelf_edition_prev");
            idle(room);
            assertEquals(2, state(room).path("page").asInt());
            press(room, "bookshelf_edition_next");
            idle(room);
            assertEquals(5, state(room).path("page").asInt());
            key(room, "ESCAPE");
            assertFalse(room.readerZoomAvailable());
            assertTrue(state(room).path("favorite").asBoolean());
        }
        try (var restored = open()) {
            press(restored, "bookshelf_recent", "bookshelf_read");
            idle(restored);
            assertEquals("en", restored.bookshelf.version().language());
            assertEquals(5, state(restored).path("page").asInt());
            press(restored, "bookshelf_edition_prev");
            idle(restored);
            assertEquals("zh-CN", restored.bookshelf.version().language());
            assertEquals(2, state(restored).path("page").asInt());
            press(restored, "bookshelf_close", "bookshelf_favorites", "bookshelf_favorite");
            idle(restored);
            assertEquals(0, state(restored).path("count").asInt());
            key(restored, "ESCAPE");
            assertFalse(state(restored).path("active").asBoolean());
            assertNotNull(control(restored, "import"));
        }
    }

    @Test void discoveryAndLocalFileAccessStayBehindTheirOwnControls() throws Exception {
        var command = StudioCommands.catalog().stream().filter(c -> c.name().equals("press")).findFirst().orElseThrow();
        assertTrue(command.description().contains("bookshelf_read"));
        assertTrue(command.inputSchema().at("/properties/id/description").asText().contains("bookshelf_open"));
        try (var room = open()) {
            for (var id : List.of("bookshelf_import", "bookshelf_folder", "bookshelf_refresh", "bookshelf_store",
                    "bookshelf_search", "bookshelf_connect", "bookshelf_remember", "bookshelf_disconnect",
                    "bookshelf_sync", "bookshelf_download")) {
                var button = control(room, id);
                if (button != null) assertTrue(button.path("nativeOnly").asBoolean(), id);
                assertThrows(IllegalArgumentException.class, () -> press(room, id), id);
            }
            for (String id : List.of("notes", "itch", "local", "favorites", "recent")) {
                press(room, "bookshelf_" + id);
                assertEquals(id.toUpperCase(java.util.Locale.ROOT), state(room).path("tab").asText());
                assertEquals(0, state(room).path("count").asInt());
            }
            key(room, "TAB");
            assertEquals("NOTES", state(room).path("tab").asText());
            press(room, "room", "library");
            assertFalse(state(room).path("active").asBoolean());
        }
    }

    @Test void directorySearchPagingAndFailedReadsDoNotCreateFalseProgress() throws Exception {
        var files = Files.createDirectory(root.resolve("fiction"));
        for (int i = 0; i < 8; i++) Files.writeString(files.resolve("Chapter-" + i + ".md"), "A sentence.");
        try (var room = open()) {
            room.language.texts().setLanguage("en");
            room.directoryChooser = answer -> answer.complete(files, "");
            click(room, "bookshelf_folder");
            idle(room);
            assertEquals(8, state(room).path("count").asInt());
            press(room, "bookshelf_next", "bookshelf_row_1");
            assertEquals(2, state(room).path("listPage").asInt());
            assertNull(control(room, "bookshelf_row_2"));
            room.editor = (title, initial, callback) -> callback.accept("CHAPTER-6");
            click(room, "bookshelf_search");
            assertEquals(1, state(room).path("count").asInt());
            Files.delete(files.resolve("Chapter-6.md"));
            press(room, "bookshelf_read");
            idle(room);
            assertEquals(0, state(room).path("page").asInt());
            press(room, "bookshelf_close", "bookshelf_clear", "bookshelf_recent");
            assertEquals(0, state(room).path("count").asInt());
            click(room, "bookshelf_refresh");
            idle(room);
            press(room, "bookshelf_local");
            assertEquals(7, state(room).path("count").asInt());
        }
    }

    @Test void downloadedUploadBecomesIndividualIssuesAndOtherUploadsRemainAvailable() {
        var a = new Edition(Path.of("issue-en.pdf"), "en", "pdf", 0, 0, 0);
        var b = new Edition(Path.of("issue-zh-CN.pdf"), "zh-CN", "pdf", 0, 0, 0);
        var first = new Book("one", "Notes from the Study 00", "", 5876764, 22440658, "", "",
                List.of(a, b), false, 0);
        var second = new Book("two", "Notes from the Study 01", "", 5876764, 22440658, "", "",
                List.of(a, b), true, 2);
        var catalog = new Snapshot(List.of(second, first), List.of(), 0);
        var cloud = List.of(upload(5876764, 22440658), upload(5876764, 22440769), upload(99, 501));
        var notes = StudioBookshelf.catalog(Tab.NOTES, catalog, cloud, "");
        assertEquals(3, notes.size());
        assertTrue(notes.getLast().sample());
        assertNull(notes.getLast().local());
        assertEquals(2, notes.getFirst().versions().size());
        assertEquals(4, StudioBookshelf.catalog(Tab.ITCH, catalog, cloud, "").size());
        assertEquals(2, StudioBookshelf.catalog(Tab.LOCAL, catalog, cloud, "").size());
        assertEquals(1, StudioBookshelf.catalog(Tab.RECENT, catalog, cloud, "").size());
        assertEquals(1, StudioBookshelf.catalog(Tab.FAVORITES, catalog, cloud, "").size());
        assertEquals(3, StudioBookshelf.catalog(Tab.NOTES, catalog, cloud, "研究室手记").size());
    }

    @Test void authorizationOnlyFetchesMetadataUntilDesktopDownloadAndOfflineResumeWorks() throws Exception {
        var profile = root.resolve("profile");
        try (var room = new ResearchSession(root, profile, false);
             var server = new BookshelfServer(profile)) {
            room.bookshelf.services = ignored -> new StudioBookshelfCloud.Services(
                    server.account(), server.library(), server::download);
            press(room, "library", "bookshelf_open", "bookshelf_itch");
            idle(room);
            assertTrue(server.requests.isEmpty());
            assertThrows(IllegalArgumentException.class, () -> press(room, "bookshelf_connect"));
            click(room, "bookshelf_connect");
            idle(room);
            assertEquals(1, state(room).path("count").asInt(), room.bookshelf.notice);
            assertEquals(0, state(room).path("editions").asInt());
            assertFalse(server.requests.contains("/fiction"));
            assertFalse(server.requests.contains("/uploads/15/download"));
            for (String privateText : List.of("fiction-player", "fiction-token", "fiction-en.txt"))
                assertFalse(room.state().toString().contains(privateText));
            assertThrows(IllegalArgumentException.class, () -> press(room, "bookshelf_open_0"));
            assertThrows(IllegalArgumentException.class, () -> press(room, "bookshelf_download"));
            key(room, "ENTER");
            assertFalse(server.requests.contains("/fiction"));
            click(room, "bookshelf_sync");
            idle(room);
            click(room, "bookshelf_open_0");
            idle(room);
            assertTrue(server.requests.contains("/uploads/15/download"));
            assertTrue(server.requests.contains("/fiction"));
            assertEquals(3, state(room).path("pages").asInt(), room.bookshelf.notice);
            key(room, "RIGHT");
            idle(room);
            press(room, "bookshelf_close");
            assertThrows(IllegalArgumentException.class, () -> press(room, "bookshelf_disconnect"));
            click(room, "bookshelf_disconnect");
            idle(room);
            assertTrue(server.requests.contains("/oauth/revoke"));
            assertFalse(room.bookshelf.cloud.connected());
            assertEquals(1, state(room).path("count").asInt());
            assertEquals(0, room.papers.size());
        }
        try (var room = open()) {
            press(room, "bookshelf_recent", "bookshelf_read");
            idle(room);
            assertEquals(2, state(room).path("page").asInt());
            assertEquals(0, room.papers.size());
        }
    }

    private static ItchLibrary.Book upload(long game, long id) {
        return new ItchLibrary.Book(game, id, "Project", "sample.zip", "Sample", 400, "", "", "", "", List.of(42L));
    }

    private ResearchSession open() throws Exception {
        var room = new ResearchSession(root, root.resolve("profile"), false);
        press(room, "library", "bookshelf_open");
        idle(room);
        return room;
    }

    private static void press(ResearchSession room, String... ids) {
        for (String id : ids) assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private static void key(ResearchSession room, String key) {
        assertTrue(room.execute("ui_key", JSON.createObjectNode().put("key", key)).path("ok").asBoolean());
    }

    private static JsonNode state(ResearchSession room) { return room.state().required("bookshelf"); }

    private static JsonNode control(ResearchSession room, String id) {
        for (var button : room.state().path("controls")) if (button.path("id").asText().equals(id)) return button;
        return null;
    }

    private static void click(ResearchSession room, String id) {
        var button = control(room, id);
        assertNotNull(button, id);
        assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", button.path("x").asInt())
                .put("y", button.path("y").asInt())).path("ok").asBoolean(), id);
    }

    private static void idle(ResearchSession room) throws Exception {
        long start = System.nanoTime();
        do {
            room.tick();
            if (!state(room).path("busy").asBoolean()) return;
            Thread.sleep(4);
        } while (System.nanoTime() - start < Duration.ofSeconds(20).toNanos());
        fail("Reading did not finish.");
    }
}
