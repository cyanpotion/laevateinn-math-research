package com.xenoamess.cyan_potion.laevateinn.reading;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.reading.InstalledBooks.Locations;
import com.xenoamess.cyan_potion.laevateinn.reading.ReadingShelf.Book;
import com.xenoamess.cyan_potion.laevateinn.reading.ReadingShelf.Edition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ReadingShelfTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path temp;

    private Path profile() {
        return temp.resolve("player");
    }

    private ReadingShelf empty() {
        return shelf(temp.resolve("missing"));
    }

    private ReadingShelf shelf(Path root) {
        return new ReadingShelf(profile(), new Locations(root, null, false));
    }

    private static void receipt(Path root, long gameId, long uploadId, String type, String channel,
                                List<String> files) throws IOException {
        Files.createDirectories(root.resolve(".itch"));
        var data = Map.of("game", Map.of("id", gameId, "title", "Example", "classification", "game",
                        "url", "https://example.itch.io/books?key=private", "user", Map.of("username", "Writer")),
                "upload", Map.of("id", uploadId, "type", type, "channelName", channel, "displayName", "Guide"),
                "files", files);
        try (var gzip = new GZIPOutputStream(Files.newOutputStream(ItchReceipt.file(root)))) {
            JSON.writeValue(gzip, data);
        }
    }

    private static Path write(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        return Files.writeString(file, "Private reading material");
    }

    private static void issues(Path root) throws IOException {
        var files = List.of("Notes-from-the-Study-00-en.pdf", "Notes-from-the-Study-01-en.pdf",
                "Notes-from-the-Study-00-zh-CN.pdf", "Notes-from-the-Study-01-zh-CN.pdf");
        for (var name : files) write(root.resolve(name));
        receipt(root, 5876764, 22440658, "book", "notes-00-01", files);
    }

    @Test void findsSiblingReceiptsEvenWhenInstallNamesChangeAndSeparatesTheSample() throws Exception {
        Path apps = temp.resolve("location/a");
        Path install = apps.resolve("renamed game");
        write(install.resolve("runtime/doc/codec.pdf"));
        write(install.resolve("README.txt"));
        receipt(install, 5876764, 81, "default", "windows", List.of("runtime/doc/codec.pdf", "README.txt"));
        issues(apps.resolve("not the same slug 99"));
        Path preview = apps.resolve("sample");
        write(preview.resolve("Sample-00-en.pdf"));
        receipt(preview, 5876764, 22440769, "book", "notes-sample", List.of("Sample-00-en.pdf"));
        try (var shelf = new ReadingShelf(profile(), new Locations(install.resolve("app"), temp.resolve("itch"), false))) {
            assertTrue(shelf.snapshot().books().isEmpty());
            var snapshot = shelf.refresh().join();
            assertEquals(0, snapshot.skipped());
            assertEquals(List.of(apps), snapshot.roots());
            assertEquals(3, snapshot.books().size());
            assertTrue(snapshot.books().stream().allMatch(Book::studyNotes));
            assertEquals(1, snapshot.books().stream().filter(Book::sample).count());
            var paid = snapshot.books().stream().filter(b -> !b.sample()).toList();
            assertEquals(List.of("Notes from the Study 00", "Notes from the Study 01"),
                    paid.stream().map(Book::title).toList());
            for (Book book : paid) {
                assertEquals("Writer", book.author());
                assertEquals("https://example.itch.io/books", book.url());
                assertEquals(22440658, book.uploadId());
                assertEquals(List.of("en", "zh-CN"), book.editions().stream().map(Edition::language).toList());
            }
            assertFalse(Files.exists(profile()));
        }
    }

    @Test void usesPreferencesAndDefaultLocationWithoutEnumeratingPrivateFolders() throws Exception {
        Path client = Files.createDirectories(temp.resolve("client"));
        Path first = client.resolve("apps/comic");
        Path other = temp.resolve("custom");
        Path second = other.resolve("other");
        write(first.resolve("story.cbz"));
        write(first.resolve("not-listed.pdf"));
        write(second.resolve("docs/Rules.pdf"));
        write(second.resolve("data/story.txt"));
        write(client.resolve("apps/private/unrelated.pdf"));
        write(client.resolve("apps/private/deeper/another.pdf"));
        receipt(first, 1, 2, "book", "book", List.of("story.cbz"));
        receipt(second, 1, 3, "default", "windows", List.of("docs/Rules.pdf", "data/story.txt"));
        JSON.writeValue(client.resolve("preferences.json").toFile(), Map.of(
                "installLocations", Map.of("key", Map.of("path", other.toString())),
                "recentPushFolders", List.of(temp.toString())));
        try (var shelf = new ReadingShelf(profile(), new Locations(temp.resolve("install"), client, false))) {
            var found = shelf.refresh().join();
            assertEquals(2, found.books().size());
            assertEquals(List.of(client.resolve("apps"), other), found.roots());
            assertEquals(List.of("Rules.pdf", "story.cbz"), found.books().stream()
                    .flatMap(b -> b.editions().stream()).map(e -> e.file().getFileName().toString()).sorted().toList());
        }
    }

    @Test void combinesEquivalentInstallsAndKeepsPerLanguageProgressAfterRelocation() throws Exception {
        Path apps = temp.resolve("apps");
        issues(apps.resolve("A"));
        issues(apps.resolve("B"));
        String id;
        try (var shelf = shelf(apps)) {
            var snapshot = shelf.refresh().join();
            assertEquals(2, snapshot.books().size());
            var book = snapshot.books().getLast();
            id = book.id();
            assertEquals(2, book.editions().size());
            var en = book.editions().getFirst();
            var zh = book.editions().getLast();
            assertEquals(2, shelf.importFile(en.file()).join().books().size());
            var favorite = shelf.favorite(id, true);
            var first = shelf.progress(id, en.file(), 4, 21);
            var second = shelf.progress(id, zh.file(), 5, 20);
            var last = second.join().books().getFirst();
            assertTrue(favorite.isDone() && first.isDone());
            assertEquals(id, last.id());
            assertTrue(last.favorite() && last.lastRead() > 0);
            assertEquals("zh-CN", last.editions().getFirst().language());
            assertThrows(CompletionException.class, () -> shelf.progress(id, zh.file(), 20, 20).join());
            assertThrows(CompletionException.class, () -> shelf.progress(id, temp, 0, 1).join());
            assertThrows(CompletionException.class, () -> shelf.favorite("unknown", true).join());
        }
        Files.move(apps.resolve("A"), temp.resolve("old"));
        try (var shelf = shelf(apps)) {
            var book = shelf.refresh().join().books().getFirst();
            assertEquals(id, book.id());
            assertTrue(book.favorite());
            assertEquals(List.of(5, 4), book.editions().stream().map(Edition::page).toList());
            assertEquals(List.of(20, 21), book.editions().stream().map(Edition::pages).toList());
            assertTrue(book.editions().getFirst().file().startsWith(apps.resolve("B")));
            assertFalse(shelf.favorite(id, false).join().books().getFirst().favorite());
        }
    }

    @Test void explicitFolderAndFileImportsStayLocalAndDoNotDescendIntoAdjacentFolders() throws Exception {
        Path folder = temp.resolve("selected");
        Path pdf = write(folder.resolve("Journeys [en].PDF"));
        Path epub = write(folder.resolve("Journeys_zh_CN.epub"));
        Path unrelated = write(folder.resolve("private/Journeys [en].PDF"));
        write(temp.resolve("another.other"));
        try (var shelf = empty()) {
            var selected = shelf.addRoot(folder).join();
            assertEquals(1, selected.books().size());
            assertEquals(2, selected.books().getFirst().editions().size());
            assertEquals(0, selected.books().getFirst().gameId());
            var imported = shelf.importFiles(List.of(pdf, epub, unrelated, temp.resolve("another.other"))).join();
            assertEquals(2, imported.books().size());
            assertEquals(1, imported.skipped());
            assertThrows(CompletionException.class, () -> shelf.addRoot(profile()).join());
            assertThrows(CompletionException.class, () -> shelf.addRoot(temp.getRoot()).join());
            assertThrows(CompletionException.class, () -> shelf.importFile(temp.resolve("another.other")).join());
        }
        try (var shelf = empty()) {
            assertEquals(2, shelf.refresh().join().books().size());
            Files.delete(pdf);
            assertEquals(2, shelf.refresh().join().books().size());
            assertEquals(1, shelf.snapshot().skipped());
            assertFalse(Files.readString(profile().resolve("reading/shelf.json")).contains("Private reading material"));
            assertFalse(Files.exists(profile().resolve("bibdesk")));
        }
    }

    @Test void recognizesTranslationsInFoldersWithoutLosingUnrelatedSameNameVolumes() throws Exception {
        Path apps = temp.resolve("apps");
        Path bundle = apps.resolve("bundle");
        var files = List.of("en/Story.epub", "zh-CN/Story.epub", "One/Guide.pdf", "Two/Guide.pdf");
        for (var file : files) write(bundle.resolve(file));
        receipt(bundle, 1, 2, "book", "books", files);
        try (var shelf = shelf(apps)) {
            var books = shelf.refresh().join().books();
            assertEquals(3, books.size());
            assertEquals(4, books.stream().mapToInt(b -> b.editions().size()).sum());
            var story = books.stream().filter(b -> b.title().equals("Story")).findFirst().orElseThrow();
            assertEquals(List.of("en", "zh-CN"), story.editions().stream().map(Edition::language).toList());
        }
    }

    @Test void aManuallyExtractedIssueCanAppearUnderNotesWithoutAnItchEntitlement() throws Exception {
        Path folder = temp.resolve("extracted");
        write(folder.resolve("Notes-from-the-Study-01-en.pdf"));
        write(folder.resolve("Notes-from-the-Study-01-zh-CN.pdf"));
        try (var shelf = empty()) {
            var book = shelf.addRoot(folder).join().books().getFirst();
            assertEquals(0, book.gameId());
            assertEquals(0, book.uploadId());
            assertTrue(book.studyNotes());
            assertFalse(book.sample());
            assertEquals(2, book.editions().size());
        }
    }

    @Test void looseFilesInAnInstallRootRequireExplicitSelectionEvenAfterRestart() throws Exception {
        Path apps = temp.resolve("apps");
        write(apps.resolve("extra.pdf"));
        try (var shelf = shelf(apps)) {
            assertTrue(shelf.refresh().join().books().isEmpty());
            assertEquals(1, shelf.addRoot(apps).join().books().size());
        }
        try (var shelf = shelf(apps)) {
            assertEquals(1, shelf.refresh().join().books().size());
        }
    }

    @Test void offlineDownloadsShareIdentityWithInstalledBooksAndRemainAfterUninstall() throws Exception {
        Path cache = profile().resolve("reading/downloads/201/43/55/version");
        Path apps = temp.resolve("apps");
        Path folder = apps.resolve("novel");
        write(folder.resolve("Story-en.txt"));
        receipt(folder, 43, 55, "book", "books", List.of("Story-en.txt"));
        Path file = write(cache.resolve("Story-en.txt"));
        write(cache.resolve(".sha256"));
        String id;
        try (var shelf = shelf(apps)) {
            var installed = shelf.refresh().join().books().getFirst();
            id = installed.id();
            shelf.favorite(id, true).join();
            var found = shelf.downloaded(cache, 43, 55, "A Story", "A. Writer").join();
            assertEquals(1, found.books().size());
            assertEquals(1, found.books().getFirst().editions().size());
            assertEquals(file, found.books().getFirst().editions().getFirst().file());
            assertThrows(CompletionException.class, () -> shelf.downloaded(folder, 43, 55, "Invalid").join());
            assertThrows(CompletionException.class, () -> shelf.downloaded(cache, 44, 55, "Other game").join());
            assertThrows(CompletionException.class, () -> shelf.downloaded(cache, 43, 56, "Other upload").join());
        }
        try (var shelf = empty()) {
            var book = shelf.refresh().join().books().getFirst();
            assertEquals(id, book.id());
            assertTrue(book.favorite());
            assertEquals("A Story", book.title());
            assertEquals("A. Writer", book.author());
            assertEquals(file, book.editions().getFirst().file());
            try (var reader = BookReader.open(ReadingShelf.checkedFile(file))) {
                assertEquals(1, reader.pageCount());
                assertNotNull(reader.render(0, 200));
            }
        }
    }

    @Test void ignoresBadReceiptsAndPathsOutsideTheInstallWhileKeepingOtherBooks() throws Exception {
        Path apps = temp.resolve("apps");
        Path folder = apps.resolve("story");
        Path outside = write(apps.resolve("private.pdf"));
        write(ItchReceipt.file(apps.resolve("damaged")));
        write(folder.resolve("tale-en.md"));
        write(folder.resolve(".hidden.pdf"));
        receipt(folder, 10, 22, "book", "story", List.of("tale-en.md", "../private.pdf", "..\\private.pdf",
                outside.toString(), ".hidden.pdf", "absent.epub", "////server/share/data.pdf"));
        try (var shelf = shelf(apps)) {
            var found = shelf.refresh().join();
            assertTrue(found.skipped() >= 5);
            assertEquals(1, found.books().size());
            var editions = found.books().getFirst().editions();
            assertEquals(1, editions.size());
            assertEquals(folder.resolve("tale-en.md"), editions.getFirst().file());
        }
    }

    @Test void rejectsHardLinksAndRechecksAnEditionReplacedSinceScanning() throws Exception {
        Path outside = write(temp.resolve("original.txt"));
        Path folder = temp.resolve("books");
        Path selected = write(folder.resolve("read.txt"));
        try (var shelf = empty()) {
            var edition = shelf.addRoot(folder).join().books().getFirst().editions().getFirst();
            Files.delete(selected);
            Files.createLink(selected, outside);
            assertThrows(IOException.class, () -> ReadingShelf.checkedFile(edition.file()));
            assertTrue(shelf.refresh().join().books().isEmpty());
            assertThrows(CompletionException.class, () -> shelf.importFile(selected).join());
        }
    }

    @Test void corruptStateIsPreservedAndNeverSilentlyReplaced() throws Exception {
        Path file = write(temp.resolve("book.pdf"));
        Path state = profile().resolve("reading/shelf.json");
        Files.createDirectories(state.getParent());
        for (String content : List.of("{broken", "null", "{\"version\":2}", "{} {}")) {
            Files.writeString(state, content);
            try (var shelf = empty()) {
                assertThrows(CompletionException.class, () -> shelf.refresh().join());
                assertThrows(CompletionException.class, () -> shelf.importFile(file).join());
            }
            assertEquals(content, Files.readString(state));
        }
    }

    @Test void twoShelvesDoNotOverwriteEachOthersChangesAndClosedWorkersRejectNewWork() throws Exception {
        Path file = write(temp.resolve("reading.md"));
        var shelf = empty();
        try (shelf; var other = empty()) {
            var book = shelf.importFile(file).join().books().getFirst();
            other.refresh().join();
            shelf.favorite(book.id(), true).join();
            var result = other.progress(book.id(), file, 2, 4).join().books().getFirst();
            assertTrue(result.favorite());
            assertEquals(2, shelf.refresh().join().books().getFirst().editions().getFirst().page());
        }
        assertThrows(CompletionException.class, () -> shelf.refresh().join());
    }
}
