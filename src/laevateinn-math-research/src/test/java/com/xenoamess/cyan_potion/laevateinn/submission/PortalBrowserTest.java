package com.xenoamess.cyan_potion.laevateinn.submission;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.abort;

class PortalBrowserTest {
    @TempDir Path home;

    @Test void onlyHttpsAndLoopbackHaveAnOrigin() throws IOException {
        assertEquals(URI.create("https://portal.example"),
                PortalBrowser.originOf(URI.create("HTTPS://PORTAL.example:443/page?id=7#upload")));
        assertEquals(URI.create("https://portal.example:9443"),
                PortalBrowser.originOf(URI.create("https://portal.example:9443")));
        assertEquals(URI.create("http://[::1]"), PortalBrowser.originOf(URI.create("http://[::1]:80/page")));
        for (String url : List.of("http://portal.example", "http://127.0.0.1.example", "http://localhost.evil",
                "https://user:pass@portal.example", "https://portal.example:0", "http://127.0.0.1:65536",
                "javascript:alert(1)", "file:///private.html", "//portal.example")) {
            assertThrows(IOException.class, () -> PortalBrowser.originOf(URI.create(url)));
        }
        assertThrows(IOException.class, () -> PortalBrowser.open(home, URI.create("https://portal.example"),
                home.resolve("never"), true));
        try (var paths = Files.list(home)) {
            assertEquals(0, paths.count());
        }
    }

    @Test void navigationExplainsTheFailureWithoutSavingBrowserText() throws IOException {
        var result = JsonNodeFactory.instance.objectNode();
        assertTrue(PortalBrowser.openingFailure(assertThrows(IOException.class,
                () -> PortalBrowser.navigationFrame(result))).contains("页面标识"));
        result.put("frameId", "frame-1");
        assertEquals("frame-1", PortalBrowser.navigationFrame(result));
        result.put("errorText", "net::ERR_ABORTED");
        assertTrue(PortalBrowser.openingFailure(assertThrows(IOException.class,
                () -> PortalBrowser.navigationFrame(result))).contains("中止"));
        result.put("isDownload", true);
        assertTrue(PortalBrowser.openingFailure(assertThrows(IOException.class,
                () -> PortalBrowser.navigationFrame(result))).contains("文件下载"));
        String privateUrl = "https://journal.example/new?sid=synthetic";
        result.put("isDownload", false).put("errorText", "net::ERR_ABORTED " + privateUrl);
        var failure = assertThrows(IOException.class, () -> PortalBrowser.navigationFrame(result));
        assertFalse(failure.toString().contains("synthetic"));
        assertTrue(PortalBrowser.openingFailure(failure).contains("页面加载失败"));
        assertFalse(PortalBrowser.openingFailure(new IOException(privateUrl)).contains("synthetic"));
    }

    @Test void endpointAlwaysBelongsToLoopback() throws IOException {
        Path file = home.resolve("DevToolsActivePort");
        assertNull(PortalCdp.endpoint(home));
        Files.writeString(file, "12345\n");
        assertNull(PortalCdp.endpoint(home));
        Files.writeString(file, "12345\n/devtools/browser/1afa-1234");
        assertEquals(URI.create("ws://127.0.0.1:12345/devtools/browser/1afa-1234"), PortalCdp.endpoint(home));
        for (String invalid : List.of("0\n/devtools/browser/1234", "65536\n/devtools/browser/1234",
                "443@host\n/devtools/browser/1234", "443\n@host/devtools/browser/1234",
                "443\n/devtools/page/1234", "443\n/devtools/browser/1234?param=value")) {
            Files.writeString(file, invalid);
            assertThrows(IOException.class, () -> PortalCdp.endpoint(home));
        }
    }

    @Test void failedStartRemovesOnlyItsOwnDirectory() throws IOException {
        Path preserve = Files.createFile(home.resolve("preserve"));
        assertThrows(IOException.class, () -> PortalBrowser.open(home, URI.create("http://127.0.0.1"),
                home.resolve("missing-browser.exe"), true));
        try (var paths = Files.list(home)) {
            assertEquals(List.of(preserve), paths.toList());
        }
    }

    private static Path browser() {
        String override = System.getProperty("laevateinn.test.browser");
        try {
            return override == null ? PortalBrowser.executable() : Path.of(override);
        } catch (IOException unavailable) {
            return abort("Local Chromium not available");
        }
    }

    @Test void interruptOnlyClosesTheAffectedBrowser() throws Exception {
        Path executable = browser();
        var server = site(new CountDownLatch(1));
        URI url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/login");
        try (var first = PortalBrowser.open(home, url, executable, true);
             var second = PortalBrowser.open(home, url, executable, true)) {
            first.evaluate("localStorage.setItem('sample', 'first')");
            assertTrue(second.evaluate("localStorage.getItem('sample')").isNull());
            Thread.currentThread().interrupt();
            try {
                assertThrows(InterruptedIOException.class, () -> first.evaluate("new Promise(() => {})"));
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
            assertFalse(first.alive());
            assertEquals("sample", second.evaluate("document.title").asText());
        } finally {
            server.stop(0);
        }
        try (var paths = Files.list(home)) {
            assertEquals(0, paths.count());
        }
    }

    @Test void privateTabEvaluatesAndUploadsOnlyAtItsOriginalOrigin() throws Exception {
        Path executable = browser();
        Path file = Files.writeString(home.resolve("测试稿.txt"), "sample");
        Path profiles = home.resolve("profiles");
        var arrived = new CountDownLatch(1);
        var first = site(new CountDownLatch(1));
        var second = site(arrived);
        try {
            URI origin = URI.create("http://127.0.0.1:" + first.getAddress().getPort());
            PortalBrowser window = PortalBrowser.open(profiles, origin.resolve("/login"), executable,
                    !Boolean.getBoolean("laevateinn.test.visible"));
            try (window) {
                assertTrue(window.alive());
                assertEquals(origin, window.origin());
                assertEquals("sample", window.evaluate("Promise.resolve(document.title)").asText());
                assertTrue(window.evaluate("globalThis.probe = document.querySelector('#paper') !== null").asBoolean());
                assertTrue(window.evaluate("globalThis.probe").asBoolean());
                assertTrue(window.evaluate("typeof globalThis.siteOnly === 'undefined'").asBoolean());
                assertEquals(100_000, window.evaluate("'a'.repeat(100000)").asText().length());
                var failure = assertThrows(IOException.class, () -> window.evaluate("Promise.reject('private')"));
                assertFalse(failure.getMessage().contains("private"));
                for (String rejected : List.of("#absent", "#text", "#disabled", "#directory", "input", "'")) {
                    assertThrows(IOException.class, () -> window.attach(rejected, file));
                }
                assertThrows(IOException.class, () -> window.attachChecked(
                        "document.querySelector('#spare').cloneNode(true)", file));
                assertEquals(0, window.evaluate("document.querySelector('#paper').files.length").asInt(-1));
                window.attach("#paper", file);
                assertEquals("测试稿.txt", window.evaluate("document.querySelector('#paper').files[0].name").asText());
                window.attachChecked("document.querySelector('#spare')", file);
                assertEquals("sample", window.evaluate("document.querySelector('#spare').files[0].text()").asText());

                var nested = Files.createDirectories(home.resolve("paper-".repeat(20)).resolve("v3-".repeat(40)));
                var attachment = Files.writeString(nested.resolve("main.tex"), "long path content");
                window.attachChecked("document.querySelector('#spare')", attachment);
                assertEquals("main.tex", window.evaluate("document.querySelector('#spare').files[0].name").asText());
                assertEquals("long path content", window.evaluate("document.querySelector('#spare').files[0].text()").asText());

                // Same host but a different port. Do not silently authorize the redirected page.
                window.evaluate("setTimeout(() => location.href = 'http://127.0.0.1:"
                        + second.getAddress().getPort() + "/login', 20)");
                assertTrue(arrived.await(5, TimeUnit.SECONDS));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (true) {
                    try {
                        window.evaluate("document.title");
                    } catch (IOException refused) {
                        break;
                    }
                    assertTrue(System.nanoTime() < deadline, "Cross-origin evaluation must stop");
                    Thread.sleep(50);
                }
                assertThrows(IOException.class, () -> window.attach("#paper", file));
                assertThrows(IOException.class, () -> window.evaluate("document.title"));
                assertTrue(window.alive());
            }
            assertFalse(window.alive());
            assertThrows(IOException.class, () -> window.evaluate("1"));
            window.close();
            try (var entries = Files.list(profiles)) {
                assertEquals(0, entries.count());
            }
            assertEquals("sample", Files.readString(file));
        } finally {
            first.stop(0);
            second.stop(0);
        }
    }

    private static HttpServer site(CountDownLatch arrived) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/login", exchange -> {
            try (exchange) {
                byte[] body = """
                        <!doctype html><title>sample</title><script>globalThis.siteOnly = true;</script>
                        <input type="file" id="paper"><input type="file" id="spare">
                        <input type="file" id="disabled" disabled><input type="text" id="text">
                        <input type="file" id="directory" webkitdirectory>
                        """.getBytes(UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/html;charset=UTF-8");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
            arrived.countDown();
        });
        server.start();
        return server;
    }
}
