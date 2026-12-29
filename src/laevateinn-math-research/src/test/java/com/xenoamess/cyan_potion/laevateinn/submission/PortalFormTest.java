package com.xenoamess.cyan_potion.laevateinn.submission;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.submission.PortalForm.Field;
import com.xenoamess.cyan_potion.laevateinn.submission.PortalForm.Page;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.submission.PortalForm.inspect;
import static com.xenoamess.cyan_potion.laevateinn.submission.PortalForm.perform;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.abort;

class PortalFormTest {
    @TempDir Path root;
    private HttpServer server;
    private PortalBrowser browser;
    private final CompletableFuture<String> submitted = new CompletableFuture<>();

    private void open(String html) throws Exception {
        Path executable;
        String override = System.getProperty("laevateinn.test.browser");
        try {
            executable = override == null ? PortalBrowser.executable() : Path.of(override);
        } catch (IOException missing) {
            abort("回环投稿测试需要 Chrome 或 Edge。");
            return;
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                if (exchange.getRequestMethod().equals("POST")) {
                    submitted.complete(new String(exchange.getRequestBody().readAllBytes(), UTF_8));
                    exchange.sendResponseHeaders(204, -1);
                } else {
                    byte[] data = html.getBytes(UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
                    exchange.sendResponseHeaders(200, data.length);
                    exchange.getResponseBody().write(data);
                }
            }
        });
        server.start();
        URI url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/form?key=private-url");
        browser = PortalBrowser.open(root, url, executable, true);
        browser.evaluate("""
                document.readyState === 'complete' || new Promise(resolve =>
                    addEventListener('load', () => resolve(true), {once:true}))
                """);
    }

    @AfterEach void stop() {
        if (browser != null) browser.close();
        if (server != null) server.stop(0);
    }

    @Test void realBrowserPostsOnlyAfterReviewOfEachAction() throws Exception {
        open("""
                <title>New manuscript</title>
                <form action="/review" method="post" enctype="multipart/form-data">
                  <label for="title">Title</label><input name="paper" id="title">
                  <label><span>Abstract</span><textarea name="abstract"></textarea></label>
                  <select name="type" aria-label="Article type">
                    <option disabled>Choose</option><option value="A">Article</option>
                    <option value="L">Short letter</option>
                  </select>
                  <label><input type="checkbox" name="agree" required>I agree</label>
                  <label><input type="file" name="paperfile" required>Manuscript PDF</label>
                  <button>Submit <strong>article</strong></button>
                </form>
                <script>
                  document.addEventListener('input', e => e.target.dataset.input = 'seen');
                  document.addEventListener('change', e => e.target.dataset.change = 'seen');
                </script>
                """);
        Page page = inspect(browser);
        assertEquals(page, inspect(browser));
        assertEquals("New manuscript", page.title());
        assertEquals(List.of(
                new Field("f1", "text", "Title", List.of()),
                new Field("f2", "text", "Abstract", List.of()),
                new Field("f3", "select", "Article type", List.of("Article", "Short letter")),
                new Field("f4", "check", "I agree", List.of()),
                new Field("f5", "upload", "Manuscript PDF", List.of()),
                new Field("f6", "click", "Submit article", List.of())), page.fields());
        String title = "中文 \"'); document.title = 'bad'; // 2 </script> \\";
        perform(browser, page, "f1", title, null);
        assertEquals("New manuscript", inspect(browser).title());
        assertThrows(IOException.class, () -> perform(browser, page, "f1", "Replay", null));
        perform(browser, inspect(browser), "f2", "line one\nline two", null);
        perform(browser, inspect(browser), "f3", "Short letter", null);
        perform(browser, inspect(browser), "f4", "true", null);
        perform(browser, inspect(browser), "f4", "false", null);
        perform(browser, inspect(browser), "f4", "true", null);
        Path manuscript = Files.writeString(root.resolve("test.pdf"), "fixture document");
        perform(browser, inspect(browser), "f5", "", manuscript);
        assertEquals(5, browser.evaluate("document.querySelectorAll('[data-input][data-change]').length").asInt());
        assertFalse(submitted.isDone());
        Page finalPage = inspect(browser);
        assertEquals(page.fields(), finalPage.fields());
        perform(browser, finalPage, "f6", "", null);
        String body = submitted.get(5, TimeUnit.SECONDS);
        assertTrue(body.contains(title));
        assertTrue(body.contains("line one\r\nline two"));
        assertTrue(body.contains("name=\"type\"\r\n\r\nL"));
        assertTrue(body.contains("name=\"agree\"\r\n\r\non"));
        assertTrue(body.contains("filename=\"test.pdf\""));
        assertTrue(body.contains("fixture document"));
        assertThrows(IOException.class, () -> perform(browser, finalPage, "f6", "", null));
    }

    @Test void noAccountBodyFieldValueHiddenParameterOrOptionCodeEscapes() throws Exception {
        open("""
                <title>Welcome private-account@example.test</title>
                <p>private-body</p><script>document.cookie = "secret=private-cookie";</script>
                <form>
                  <input name="login" aria-label="private-id" value="private-username">
                  <input type="email" aria-label="private-identifier">
                  <input type="password" aria-label="private-password">
                  <input autocomplete="one-time-code" aria-label="private-verification">
                  <input aria-label="验证码"><input autocomplete="cc-number" aria-label="private-number">
                  <button>Continue</button>
                </form>
                <form action="/post?q=private-address">
                  <input type="hidden" name="private-hidden" value="private-value">
                  <label>Title<span style="display:none">private-extra</span><input value="private-title"></label>
                  <label>Summary<textarea>private-text</textarea></label>
                  <label>Section<select><option value="private-code">Math</option>
                    <option hidden>private-option</option><option disabled>private-disabled</option>
                    <option>private@example.test</option></select></label>
                  <fieldset disabled><input placeholder="private-fieldset"></fieldset>
                  <input readonly aria-label="private-readonly"><input hidden aria-label="private-input">
                  <input style="opacity:0" placeholder="private-transparent">
                  <input name="private-key" aria-label="/profile?name=private-query">
                  <button formaction="http://127.0.0.1:1/other">private-action</button>
                  <input type="submit" value="Next">
                </form>
                <a href="javascript:void(0)">Next private-link</a>
                <a href="/next?name=private-query">Next step</a>
                """);
        Page page = inspect(browser);
        assertEquals("", page.title());
        assertEquals(browser.origin().toString(), page.origin());
        assertEquals(List.of(new Field("f1", "text", "Title", List.of()),
                new Field("f2", "text", "Summary", List.of()),
                new Field("f3", "select", "Section", List.of("Math")),
                new Field("f4", "click", "Next", List.of()),
                new Field("f5", "click", "Next step", List.of())), page.fields());
        assertFalse(page.toString().contains("private"));
    }

    @Test void approvalIsBoundToDocumentAndActualControlIncludingFileInput() throws Exception {
        open("""
                <form action="/post" method="post">
                  <input aria-label="Title" id="paper"><input type="file" aria-label="Draft" id="file">
                  <select aria-label="Type"><option value="A">Article</option></select>
                  <button>Submit</button>
                </form>
                """);
        Path file = Files.writeString(root.resolve("paper.txt"), "sample");
        Page title = inspect(browser);
        browser.evaluate("document.querySelector('#paper').replaceWith(document.querySelector('#paper').cloneNode())");
        assertThrows(IOException.class, () -> perform(browser, title, "f1", "title", null));
        Page upload = inspect(browser);
        browser.evaluate("document.querySelector('#file').replaceWith(document.querySelector('#file').cloneNode())");
        assertThrows(IOException.class, () -> perform(browser, upload, "f2", "", file));
        assertEquals(0, browser.evaluate("document.querySelector('#file').files.length").asInt());
        Page type = inspect(browser);
        browser.evaluate("document.querySelector('option').value = 'B'");
        assertThrows(IOException.class, () -> perform(browser, type, "f3", "Article", null));
        Page submit = inspect(browser);
        browser.evaluate("document.forms[0].action = '/another'");
        assertThrows(IOException.class, () -> perform(browser, submit, "f4", "", null));
        Page route = inspect(browser);
        browser.evaluate("history.pushState({}, '', '?next')");
        assertThrows(IOException.class, () -> perform(browser, route, "f4", "", null));
        Page review = inspect(browser);
        browser.evaluate("document.querySelector('button').textContent = 'Withdraw'");
        assertThrows(IOException.class, () -> perform(browser, review, "f4", "", null));
        assertFalse(submitted.isDone());
    }

    @Test void malformedArgumentsAndAmbiguousChoicesRemainInert() throws Exception {
        open("""
                <select aria-label="Ambiguous"><option value="x">Same</option><option value="y">Same</option></select>
                <select aria-label="Issue"><option value="x">First</option></select>
                <label><input type="checkbox">Consent</label>
                <input type="file" aria-label="Manuscript"><button>Submit</button>
                """);
        Page page = inspect(browser);
        Path file = Files.writeString(root.resolve("paper.txt"), "sample");
        assertEquals(4, page.fields().size());
        assertThrows(IOException.class, () -> perform(browser, page, "f1", "x", null));
        assertThrows(IOException.class, () -> perform(browser, page, "f2", "on", null));
        assertThrows(IOException.class, () -> perform(browser, page, "f3", file.toString(), file));
        assertThrows(IOException.class, () -> perform(browser, page, "f3", "", null));
        assertThrows(IOException.class, () -> perform(browser, page, "f4", "", file));
        assertThrows(IOException.class, () -> perform(browser, page, "f4", "yes", null));
        assertThrows(IOException.class, () -> perform(browser, page, "button", "", null));
        Page altered = new Page(page.origin(), page.title(), page.stamp(),
                List.of(new Field("f4", "text", "Abstract", List.of())));
        assertThrows(IOException.class, () -> perform(browser, altered, "f4", "text", null));
        assertEquals(page, inspect(browser));
    }

    @Test void userEditsAndReloadingTheSameUrlInvalidateApproval() throws Exception {
        open("""
                <form method="post">
                  <span id="name">Article title</span><input aria-labelledby="name">
                  <button>Submit</button>
                </form>
                """);
        Page reviewed = inspect(browser);
        assertEquals("Article title", reviewed.fields().getFirst().label());
        browser.evaluate("""
                (() => {
                  const field = document.querySelector('input');
                  field.value = 'user edit';
                  return field.dispatchEvent(new Event('input', {bubbles:true}));
                })()
                """);
        assertThrows(IOException.class, () -> perform(browser, reviewed, "f2", "", null));
        Page edited = inspect(browser);
        assertEquals(reviewed.fields(), edited.fields());
        assertNotEquals(reviewed.stamp(), edited.stamp());
        browser.evaluate("""
                (() => {
                  document.documentElement.dataset.old = 'yes';
                  setTimeout(() => location.reload(), 0);
                  return true;
                })()
                """);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (true) {
            try {
                if (browser.evaluate("document.readyState === 'complete' && !document.documentElement.dataset.old")
                        .asBoolean()) break;
            } catch (IOException navigating) {
                if (!browser.alive()) throw navigating;
            }
            if (System.nanoTime() >= deadline) fail("未完成同址重载。");
            Thread.sleep(20);
        }
        assertThrows(IOException.class, () -> perform(browser, edited, "f2", "", null));
        Page reloaded = inspect(browser);
        assertEquals(edited.fields(), reloaded.fields());
        assertNotEquals(edited.stamp(), reloaded.stamp());
        assertFalse(submitted.isDone());
    }
}
