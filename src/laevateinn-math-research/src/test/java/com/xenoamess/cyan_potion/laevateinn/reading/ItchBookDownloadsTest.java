package com.xenoamess.cyan_potion.laevateinn.reading;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.reading.ItchBookDownloads.Failure;
import com.xenoamess.cyan_potion.laevateinn.reading.ItchBookDownloads.Reason;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class ItchBookDownloadsTest {
    @TempDir Path home;
    private HttpServer server;
    private ItchBookDownloads downloads;
    private URI signed;
    private final AtomicInteger hits = new AtomicInteger();
    private final AtomicBoolean leaked = new AtomicBoolean();
    private final CountDownLatch rejected = new CountDownLatch(1);
    private volatile byte[] data = "Reading test".getBytes(UTF_8);

    @BeforeEach void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        signed = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/start?sig=private");
        downloads = new ItchBookDownloads(home, server.getAddress().getPort());
        server.createContext("/", exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                if (headers.containsKey("Authorization") || headers.containsKey("Cookie")
                        || headers.containsKey("Referer")) leaked.set(true);
                switch (exchange.getRequestURI().getPath()) {
                    case "/start" -> {
                        exchange.getResponseHeaders().add("Set-Cookie", "session=private");
                        exchange.getResponseHeaders().add("Location", "/book");
                        exchange.sendResponseHeaders(302, -1);
                    }
                    case "/book" -> {
                        hits.incrementAndGet();
                        if (exchange.getRequestURI().getQuery() != null) leaked.set(true);
                        exchange.sendResponseHeaders(200, data.length);
                        exchange.getResponseBody().write(data);
                    }
                    case "/redirect" -> {
                        exchange.getResponseHeaders().add("Location", "https://invalid.test/?token=private");
                        exchange.sendResponseHeaders(307, -1);
                    }
                    case "/short" -> {
                        exchange.sendResponseHeaders(200, data.length + 9);
                        exchange.getResponseBody().write(data);
                    }
                    case "/oversized" -> {
                        exchange.sendResponseHeaders(200, ItchBookArchive.MAX_UPLOAD + 1);
                        exchange.getResponseBody().flush();
                        try {
                            rejected.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException stopped) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    case "/html" -> {
                        exchange.getResponseHeaders().add("Content-Type", "text/html; charset=UTF-8");
                        exchange.sendResponseHeaders(200, data.length);
                        exchange.getResponseBody().write(data);
                    }
                    default -> exchange.sendResponseHeaders(403, -1);
                }
            }
        });
        server.start();
    }

    @Test void simultaneousWindowsShareOneCompleteDownload() throws Exception {
        var firstStarted = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        var book = book("test.txt", 0, "");
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = workers.submit(() -> downloads.download(39, book, () -> {
                firstStarted.countDown();
                assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
                return signed;
            }));
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            var otherWindow = new ItchBookDownloads(home, server.getAddress().getPort());
            var second = workers.submit(() -> {
                secondStarted.countDown();
                return otherWindow.download(39, book, () -> fail("Duplicate request"));
            });
            assertEquals(first.get(), second.get());
            assertEquals(1, hits.get());
        }
    }

    @AfterEach void stop() {
        server.stop(0);
    }

    private static ItchLibrary.Book book(String name, long size, String md5) {
        return new ItchLibrary.Book(94, 52, "Book", name, name, size, "v1", md5, "", "", List.of(125L));
    }

    @Test void checksumCacheVersionAndAccountIsolation() throws Exception {
        String md5 = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(data));
        var book = book("手记-en.txt", data.length, md5);
        var progress = new AtomicLong();
        Path first = downloads.download(39, book, () -> signed, progress::set);
        assertArrayEquals(data, Files.readAllBytes(first.resolve(book.fileName())));
        assertEquals(data.length, progress.get());
        assertEquals(first, downloads.download(39, book, () -> fail("Unexpected URL request")));
        assertNotEquals(first, downloads.download(51, book, () -> signed));
        assertFalse(leaked.get());
        assertEquals(2, hits.get());

        Files.writeString(first.resolve(book.fileName()), "modified");
        var repaired = downloads.download(39, book, () -> signed);
        assertArrayEquals(data, Files.readAllBytes(repaired.resolve(book.fileName())));
        var updated = book(book.fileName(), 0, "");
        assertNotEquals(repaired, downloads.download(39, updated, () -> signed));
        assertEquals(4, hits.get());
        try (var files = Files.walk(home)) {
            for (Path path : files.toList()) {
                assertFalse(path.toString().contains("private"));
                if (Files.isRegularFile(path)) assertFalse(Files.readString(path).contains("private"));
            }
        }
    }

    @Test void zipKeepsMultipleEditionsAndCanBeRegisteredOffline() throws Exception {
        var pdf = new ByteArrayOutputStream();
        try (var document = new PDDocument()) {
            document.addPage(new PDPage());
            document.save(pdf);
        }
        var image = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", image);
        byte[] cbz = zip(Map.of("1.png", image.toByteArray()));
        byte[] epub = zip(Map.of(
                "META-INF/container.xml", "<container><rootfile full-path='b.opf'/></container>".getBytes(UTF_8),
                "b.opf", ("<package><manifest><item id='s' media-type='application/xhtml+xml' href='s.xhtml'/>"
                        + "</manifest><spine><itemref idref='s'/></spine></package>").getBytes(UTF_8),
                "s.xhtml", "<html><body><p>One.</p></body></html>".getBytes(UTF_8)));
        data = zip(Map.of("en/Sample-00-en.pdf", pdf.toByteArray(), "zh/Sample-00-zh-CN.pdf", pdf.toByteArray(),
                "插画.cbz", cbz, "1/First.epub", epub, "2/First.epub", epub,
                "unused.exe", data, "unreadable.pdf", data, "__MACOSX/._Private.md", data));
        var book = book("bundle.ZIP", 0, "");
        Path directory = downloads.download(39, book, () -> signed);
        try (var files = Files.list(directory)) {
            assertEquals(5, files.count());
        }
        assertArrayEquals(cbz, Files.readAllBytes(directory.resolve("插画.cbz")));
        assertArrayEquals(epub, Files.readAllBytes(directory.resolve("First.epub")));
        assertArrayEquals(epub, Files.readAllBytes(directory.resolve("2-First.epub")));
        assertArrayEquals(pdf.toByteArray(), Files.readAllBytes(directory.resolve("Sample-00-zh-CN.pdf")));
        var isolated = new InstalledBooks.Locations(home.resolve("empty"), null, false);
        try (var shelf = new ReadingShelf(home, isolated)) {
            var state = shelf.downloaded(directory, book.gameId(), book.uploadId(), book.title()).get();
            assertEquals(4, state.books().size());
            assertTrue(state.books().stream().anyMatch(item -> item.editions().size() == 2));
        }
        try (var shelf = new ReadingShelf(home, isolated)) {
            assertTrue(shelf.refresh().get().books().stream().anyMatch(item -> item.uploadId() == book.uploadId()));
        }
    }

    @Test void rejectsUnsafeNamesLinksOversizedDirectoriesAndInconsistentZipMetadata() throws Exception {
        var book = book("bundle.zip", 0, "");
        for (String name : List.of("../outside.txt", "/tmp/book.txt", "C:/escape.txt", "a\\b.txt",
                "book:stream.txt", "a//bad.txt", "a/../bad.txt")) {
            data = zip(Map.of(name, "private".getBytes(UTF_8)));
            reject(Reason.INVALID, book, () -> signed);
        }
        byte[] archive = zip(Map.of("book.txt", "private".getBytes(UTF_8)));
        int end = archive.length - ZipEntry.ENDHDR;
        int central = littleEndian(archive).getInt(end + ZipEntry.ENDOFF);
        data = archive.clone();
        littleEndian(data).putInt(central + ZipEntry.CENATX, 0120777 << 16);
        reject(Reason.INVALID, book, () -> signed);
        data = archive.clone();
        littleEndian(data).putInt(central + ZipEntry.CENLEN, -1);
        reject(Reason.TOO_LARGE, book, () -> signed);
        data = archive.clone();
        littleEndian(data).putInt(central + ZipEntry.CENLEN, 1);
        reject(Reason.INVALID, book, () -> signed);
        data = archive.clone();
        data[central + ZipEntry.CENCRC] ^= 1;
        reject(Reason.INVALID, book, () -> signed);
        data = archive.clone();
        littleEndian(data).putChar(end + ZipEntry.ENDTOT, (char) (ItchBookArchive.MAX_ENTRIES + 1));
        reject(Reason.TOO_LARGE, book, () -> signed);
        data = Arrays.copyOf(archive, end);
        reject(Reason.INVALID, book, () -> signed);
        data = zip(Map.of("installer.exe", "private".getBytes(UTF_8)));
        reject(Reason.UNREADABLE, book, () -> signed);
        assertNothingPublished();
    }

    @Test void rejectsUnknownTargetsAndMalformedOrPartialFilesWithoutLeakingTheUrl() throws Exception {
        var text = book("notes.md", 0, "");
        for (String url : List.of("http://a.itch.io/test", "file:///book", "https://user@a.itch.zone/",
                "https://cdn.itch.zone.evil.test/", "https://notitch.io", "https://itch.io:999/",
                "https://127.0.0.1/")) assertFalse(ItchBookTransfer.allowed(URI.create(url)));
        for (String url : List.of("https://itch.io/view", "https://cdn.itch.zone/signed",
                "https://files.r2.cloudflarestorage.com/")) assertTrue(ItchBookTransfer.allowed(URI.create(url)));
        reject(Reason.INVALID, text, () -> signed.resolve("/redirect"));
        reject(Reason.NETWORK, text, () -> signed.resolve("/denied?url=private"));
        reject(Reason.NETWORK, text, () -> { throw new IOException(signed.toString()); });
        reject(Reason.NETWORK, text, () -> signed.resolve("/short"));
        try {
            reject(Reason.TOO_LARGE, text, () -> signed.resolve("/oversized"));
        } finally {
            rejected.countDown();
        }
        reject(Reason.INVALID, text, () -> signed.resolve("/html"));
        reject(Reason.INVALID, book("../book.md", 0, ""), () -> fail());
        reject(Reason.TOO_LARGE, book("book.md", Long.MAX_VALUE, ""), () -> fail());
        reject(Reason.TOO_LARGE, book("notes.txt", 17 << 20, ""), () -> fail());
        reject(Reason.INVALID, book("book.md", 3, ""), () -> signed);
        reject(Reason.INVALID, book("book.md", 0, "00".repeat(16)), () -> signed);
        reject(Reason.UNREADABLE, book("not-a-book.pdf", 0, ""), () -> signed);
        reject(Reason.UNREADABLE, book("script.exe", 0, ""), () -> fail());
        assertNothingPublished();
    }

    @Test void interruptDuringBodyReadDiscardsThePartialAndReleasesTheNextAttempt() throws Exception {
        var received = new CountDownLatch(1);
        var unblock = new CountDownLatch(1);
        var failure = new AtomicReference<Exception>();
        server.createContext("/slow", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write(42);
                exchange.getResponseBody().flush();
                unblock.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        var book = book("test.md", 0, "");
        var worker = Thread.startVirtualThread(() -> {
            try {
                downloads.download(39, book, () -> signed.resolve("/slow"), count -> received.countDown());
            } catch (Exception error) {
                failure.set(error);
            }
        });
        try {
            assertTrue(received.await(5, TimeUnit.SECONDS));
            worker.interrupt();
            worker.join(5000);
            assertInstanceOf(InterruptedException.class, failure.get());
            assertNothingPublished();
        } finally {
            unblock.countDown();
            worker.interrupt();
        }
        assertTrue(Files.isRegularFile(downloads.download(39, book, () -> signed).resolve("test.md")));
    }

    @Test void hardLinkedCacheFilesAreNeverReusedOrOverwritten() throws Exception {
        var book = book("notes.txt", 0, "");
        Path file = downloads.download(39, book, () -> signed).resolve("notes.txt");
        Path copy = Files.createLink(home.resolve("outside"), file);
        reject(Reason.STORAGE, book, () -> fail());
        assertArrayEquals(data, Files.readAllBytes(copy));
    }

    private void assertNothingPublished() throws IOException {
        try (var files = Files.walk(home)) {
            assertTrue(files.noneMatch(path -> Files.isRegularFile(path)
                    || path.getFileName().toString().startsWith(".partial-")));
        }
    }

    private void reject(Reason reason, ItchLibrary.Book book, ItchBookDownloads.DownloadUrl url) {
        var error = assertThrows(Failure.class, () -> downloads.download(39, book, url));
        assertEquals(reason, error.reason());
        assertFalse(error.toString().contains("private"));
        assertNull(error.getCause());
        assertEquals(0, error.getSuppressed().length);
    }

    private static ByteBuffer littleEndian(byte[] data) {
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static byte[] zip(Map<String, byte[]> entries) throws IOException {
        var result = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(result)) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return result.toByteArray();
    }
}
