package com.xenoamess.cyan_potion.laevateinn.reading;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class ItchLibraryTest {
    private static final String TOKEN = "loopback-account";
    private static final String PAGE = "/profile/owned-keys?page=";
    private static final String EMPTY = "{\"owned_keys\":[]}";
    private static final String FILE_URL = "https://files.itch.zone/example.zip?signature=temporary";
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> badHeaders = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private ItchLibrary library;
    private volatile Function<String, Reply> handle;

    private record Reply(int status, String body, String location, String retry) {
        Reply(int status, String body) {
            this(status, body, "", "");
        }

        static Reply json(String body) {
            return new Reply(200, body);
        }
    }

    @BeforeEach void open() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                String uri = exchange.getRequestURI().toString();
                requests.add(uri);
                if (!exchange.getRequestMethod().equals("GET") || uri.contains(TOKEN)
                        || !List.of("Bearer " + TOKEN).equals(exchange.getRequestHeaders().get("Authorization"))) {
                    badHeaders.add(uri);
                }
                Reply response = handle.apply(uri);
                if (!response.location.isEmpty()) exchange.getResponseHeaders().set("Location", response.location);
                if (!response.retry.isEmpty()) exchange.getResponseHeaders().set("Retry-After", response.retry);
                byte[] body = response.body.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(response.status, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        library = new ItchLibrary(server.getAddress().getPort());
    }

    @AfterEach void close() {
        server.stop(0);
        assertEquals(List.of(), badHeaders);
    }

    @Test void shortPagesGiftsAndDuplicateKeysAreMergedOnlyForFilesTheyActuallyGrant() throws Exception {
        handle = uri -> switch (uri) {
            case PAGE + "1&per_page=500" -> Reply.json("""
                    {"page":1,"owned_keys":[{"id":91,"purchase_id":10,"game_id":5876764,
                      "game":{"id":5876764,"classification":"game","title":"Game"}}]}
                    """);
            case PAGE + "2&per_page=500" -> Reply.json("""
                    {"page":2,"owned_keys":[{"id":91,"game_id":5876764},{"id":92,"game_id":5876764,
                      "game":{"title":"Game","user":{"display_name":"作者"},"cover_url":"https://img.itch.zone/c.png"}}]}
                    """);
            case PAGE + "3&per_page=500" -> Reply.json(EMPTY);
            case "/games/5876764/uploads?download_key_id=91" -> Reply.json("""
                    {"uploads":[{"id":100,"type":"default","filename":"game.zip"},
                      {"id":22440769,"type":"book","filename":"sample.zip"},
                      {"id":22440658,"type":"book","filename":"paid.zip","locked":true}]}
                    """);
            case "/games/5876764/uploads?download_key_id=92" -> Reply.json("""
                    {"uploads":[{"id":22440769,"type":"book","filename":"sample.zip"},
                      {"id":22440658,"type":"book","storage":"build","display_name":"Notes",
                       "filename":"notes","updated_at":"2026-12-01","build_id":3048938,"size":12000}]}
                    """);
            case "/uploads/22440658/download?download_key_id=92" -> new Reply(302, "", FILE_URL, "");
            case "/uploads/22440769/download?download_key_id=91" -> new Reply(403, "revoked");
            case "/uploads/22440769/download?download_key_id=92" -> Reply.json("{\"url\":\"" + FILE_URL + "\"}");
            default -> new Reply(500, "");
        };

        var snapshots = new ArrayList<ItchLibrary.Progress>();
        var books = library.sync(TOKEN, snapshots::add);
        assertEquals(5, requests.size());
        assertEquals(2, snapshots.getLast().pages());
        assertEquals(2, snapshots.getLast().checked());
        assertEquals(2, snapshots.getLast().found());
        assertEquals(books, snapshots.getLast().books());
        var firstKey = snapshots.get(2).books();
        assertEquals(1, firstKey.size());
        assertTrue(firstKey.getFirst().sample());
        assertEquals(List.of(91L), firstKey.getFirst().keyIds());
        assertThrows(UnsupportedOperationException.class, firstKey::clear);
        assertEquals(List.of(91L, 92L), books.getFirst().keyIds());
        var notes = books.getLast();
        assertTrue(notes.bulletin());
        assertFalse(notes.sample());
        assertEquals("notes.zip", notes.fileName());
        assertEquals("Notes", notes.displayName());
        assertEquals("作者", notes.author());
        assertEquals("https://img.itch.zone/c.png", notes.coverUrl());
        assertEquals("2026-12-01#3048938", notes.updatedAt());
        assertEquals(12000L, notes.size());
        assertEquals(List.of(92L), notes.keyIds());
        assertFalse(new JsonMapper().writeValueAsString(notes).contains("keyIds"));
        assertFalse(notes.toString().contains("92"));
        assertEquals(FILE_URL, library.downloadUrl(TOKEN, notes).toString());
        assertEquals(FILE_URL, library.downloadUrl(TOKEN, books.getFirst()).toString());
        assertEquals(8, requests.size());
    }

    @Test void booksComicsAndGameAttachmentsAreScannedEvenAfterUnavailableProjects() throws Exception {
        handle = uri -> switch (uri) {
            case PAGE + "1&per_page=500" -> Reply.json("""
                    {"owned_keys":[{"id":1,"game_id":20},{"id":2,"game_id":21},
                     {"id":3,"game_id":22,"game":{"classification":"book","title":"Book"}},
                     {"id":4,"game_id":23,"game":{"classification":"comic"}}]}
                    """);
            case PAGE + "2&per_page=500" -> Reply.json(EMPTY);
            case "/games/22/uploads?download_key_id=3" -> Reply.json("""
                    {"uploads":[{"id":40,"filename":"novel.ZIP"},{"id":41,"filename":"en.EPUB"},
                    {"id":42,"filename":"zh.PDF","md5_hash":"hex"},
                    {"id":43,"filename":"band.zip","type":"soundtrack"},{"id":44,"filename":"app.exe"},
                    {"id":45,"filename":"external.pdf","storage":"external"},
                    {"id":46,"filename":"not-released.zip","preorder":true}]}
                    """);
            case "/games/23/uploads?download_key_id=4" -> Reply.json("""
                    {"uploads":[{"id":47,"filename":"panels.cbz"},{"id":48,"filename":"all.zip"}]}
                    """);
            case "/games/20/uploads?download_key_id=1" -> new Reply(404, "unpublished");
            case "/games/21/uploads?download_key_id=2" -> Reply.json("""
                    {"uploads":[{"id":51,"type":"book","filename":"bonus.zip"},
                    {"id":52,"type":"documentation","filename":"guide.md"},
                    {"id":53,"filename":"novella.txt"},{"id":54,"filename":"game.zip"}]}
                    """);
            default -> new Reply(500, "");
        };
        var progress = new ArrayList<ItchLibrary.Progress>();
        var books = library.sync(TOKEN, progress::add);
        assertEquals(List.of(40L, 41L, 42L, 47L, 48L, 51L, 52L, 53L),
                books.stream().map(ItchLibrary.Book::uploadId).toList());
        assertEquals("hex", books.get(2).md5());
        assertEquals(1, progress.getLast().unavailable());
        assertEquals(4, progress.getLast().checked());
    }

    @Test void aDonationDoesNotCreateAnEntitlementToTheSeparatelyPricedCollection() throws Exception {
        handle = uri -> switch (uri) {
            case PAGE + "1&per_page=500" -> Reply.json("""
                    {"owned_keys":[{"id":800,"purchase_id":7,"game_id":5876764,
                        "game":{"classification":"game","min_price":0}}]}
                    """);
            case PAGE + "2&per_page=500" -> Reply.json(EMPTY);
            case "/games/5876764/uploads?download_key_id=800" -> Reply.json("""
                    {"uploads":[{"id":10,"filename":"game.zip"},
                        {"id":22440769,"storage":"build","channel_name":"notes-sample"},
                        {"id":11,"type":"documentation","filename":"controls.pdf"}]}
                    """);
            default -> new Reply(500, "");
        };
        var books = library.sync(TOKEN, ignored -> {});
        assertEquals(2, books.size());
        assertTrue(books.getFirst().sample());
        assertEquals("notes-sample.zip", books.getFirst().fileName());
        assertFalse(books.getLast().bulletin());
        assertTrue(books.stream().noneMatch(book -> book.uploadId() == 22440658));
        assertEquals(3, requests.size());
    }

    @Test void invalidIdentifiersAndCrossProjectResponsesCannotGrantAccess() {
        for (String data : List.of("1.5", "false", "0", "9223372036854775808")) {
            handle = uri -> Reply.json("{\"owned_keys\":[{\"game_id\":12,\"id\":" + data + "}]}");
            assertThrows(IOException.class, () -> library.sync(TOKEN, ignored -> fail()));
        }
        handle = uri -> switch (uri) {
            case PAGE + "1&per_page=500" -> Reply.json("{\"owned_keys\":[{\"id\":7,\"game_id\":12}]}");
            case PAGE + "2&per_page=500" -> Reply.json(EMPTY);
            case "/games/12/uploads?download_key_id=7" -> Reply.json("""
                    {"uploads":[{"id":22440658,"game_id":5876764,"type":"book","filename":"notes.zip"}]}
                    """);
            default -> new Reply(500, "");
        };
        assertThrows(IOException.class, () -> library.sync(TOKEN, progress -> assertTrue(progress.books().isEmpty())));
    }

    @Test void errorsNeverRevealResponseBodiesOrForwardAuthenticatedRedirects() {
        for (String payload : List.of("{\"errors\":[\"private\"]}", "private", "{\"owned_keys\":null}",
                "{\"owned_keys\":[],\"owned_keys\":[]}", "{\"page\":7,\"owned_keys\":[{\"id\":5}]}")) {
            handle = uri -> Reply.json(payload);
            IOException error = assertThrows(IOException.class, () -> library.sync(TOKEN, ignored -> {}));
            assertFalse(error.toString().contains("private"));
            assertNull(error.getCause());
        }
        int beforeRedirect = requests.size();
        handle = uri -> new Reply(302, "", "/elsewhere", "");
        assertThrows(IOException.class, () -> library.sync(TOKEN, ignored -> {}));
        assertEquals(beforeRedirect + 1, requests.size());
        assertThrows(ItchLibrary.AuthorizationRequired.class, () -> library.sync("private\n", ignored -> {}));
        assertEquals(beforeRedirect + 1, requests.size());
        handle = uri -> new Reply(401, "private");
        assertThrows(ItchLibrary.AuthorizationRequired.class, () -> library.sync(TOKEN, ignored -> {}));
    }

    @Test void invalidFileRedirectsAndRevokedAccessDoNotLeakSecrets() {
        var book = new ItchLibrary.Book(1, 2, "Title", "file.pdf", "", 0, "", "", "", "", List.of(3L));
        for (String location : List.of("http://files.itch.zone/private", "https://private@files.itch.zone/",
                "https://files.itch.zone/private bad", "//files.itch.zone/private")) {
            handle = uri -> new Reply(302, "", location, "");
            IOException error = assertThrows(IOException.class, () -> library.downloadUrl(TOKEN, book));
            assertFalse(error.toString().contains("private"));
            assertNull(error.getCause());
        }
        handle = uri -> new Reply(403, "private");
        assertThrows(IOException.class, () -> library.downloadUrl(TOKEN, book));
        assertTrue(requests.stream().allMatch("/uploads/2/download?download_key_id=3"::equals));
    }

    @Test void rateLimitHonorsRetryAfterWithoutLoopingOnPersistentErrors() throws Exception {
        AtomicInteger count = new AtomicInteger();
        handle = uri -> count.incrementAndGet() == 1 ? new Reply(429, "", "", "0") : Reply.json(EMPTY);
        assertEquals(List.of(), library.sync(TOKEN, ignored -> {}));
        assertEquals(2, count.get());
        handle = uri -> new Reply(429, "", "", "0");
        assertThrows(IOException.class, () -> library.sync(TOKEN, ignored -> {}));
        assertEquals(4, requests.size());
        handle = uri -> new Reply(429, "", "", "invalid");
        assertThrows(IOException.class, () -> library.sync(TOKEN, ignored -> {}));
    }

    @Test void interruptCancelsAnInFlightRequestBeforeTheServerReplies() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var result = new AtomicReference<Throwable>();
        handle = uri -> {
            started.countDown();
            try {
                release.await(15, TimeUnit.SECONDS);
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            }
            return Reply.json(EMPTY);
        };
        var worker = Thread.startVirtualThread(() -> {
            try {
                library.sync(TOKEN, ignored -> fail("unexpected progress"));
            } catch (Throwable failure) {
                result.set(failure);
            }
        });
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS));
            worker.interrupt();
            assertTrue(worker.join(Duration.ofSeconds(5)));
            assertInstanceOf(InterruptedException.class, result.get());
        } finally {
            release.countDown();
            worker.interrupt();
        }
    }
}
