package com.xenoamess.cyan_potion.laevateinn.submission;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.submission.PortalForm.inspect;
import static com.xenoamess.cyan_potion.laevateinn.submission.PortalForm.perform;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class PortalBrowserJourneyTest {
    private static final String STEP = """
            <!doctype html><title>Article</title>
            <form method="post" action="/save">
              <input type="hidden" name="stage" value="%s">
              <button>Continue</button>
            </form>
            """;
    @TempDir Path home;
    private HttpServer journal, signIn;
    private final CountDownLatch leaveSignIn = new CountDownLatch(1);
    private final List<String> posts = new CopyOnWriteArrayList<>();

    @AfterEach void stop() {
        leaveSignIn.countDown();
        if (journal != null) journal.stop(0);
        if (signIn != null) signIn.stop(0);
    }

    private static HttpServer site() throws IOException {
        return HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    }

    private static URI url(HttpServer site, String path) {
        return URI.create("http://127.0.0.1:" + site.getAddress().getPort() + path);
    }

    private static void html(HttpExchange exchange, String html) throws IOException {
        try (exchange) {
            byte[] response = html.getBytes(UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
        }
    }

    private static void ready(PortalBrowser browser, String path) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            try {
                if (browser.evaluate("location.pathname === '" + path + "' && document.readyState === 'complete'")
                        .asBoolean()) return;
            } catch (IOException navigating) {
                if (!browser.alive()) throw navigating;
            }
            Thread.sleep(25);
        } while (System.nanoTime() < deadline);
        fail("没有返回预期的投稿页面 " + path);
    }

    @Test void redirectSignInAndColdOpenRequireFreshApprovalEvenForIdenticalButtons() throws Exception {
        journal = site();
        signIn = site();
        var atSignIn = new CountDownLatch(1);
        var completed = new CompletableFuture<String>();
        journal.createContext("/start", e -> html(e, STEP.formatted("draft")));
        journal.createContext("/review", e -> html(e, STEP.formatted("review")));
        journal.createContext("/save", exchange -> {
            try (exchange) {
                String body = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
                posts.add(body);
                if (body.equals("stage=draft")) {
                    exchange.getResponseHeaders().add("Location", "/review");
                    exchange.sendResponseHeaders(303, -1);
                } else {
                    exchange.sendResponseHeaders(204, -1);
                    completed.complete(body);
                }
            }
        });
        // The second origin returns on its own. No browser action is needed to complete this fake sign-in.
        signIn.createContext("/login", e -> html(e, STEP.formatted("login") + """
                <script>fetch('/resume').then(() => location.replace('%s'));</script>
                """.formatted(url(journal, "/review"))));
        signIn.createContext("/resume", exchange -> {
            try (exchange) {
                atSignIn.countDown();
                try {
                    leaveSignIn.await(15, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                exchange.sendResponseHeaders(204, -1);
            }
        });
        journal.start();
        signIn.start();
        PortalForm.Page pending;
        try (var browser = LoopbackPortal.open(home, url(journal, "/start"))) {
            ready(browser, "/start");
            var first = inspect(browser);
            perform(browser, first, "f1", "", null);
            ready(browser, "/review");
            var second = inspect(browser);
            assertEquals(first.fields(), second.fields());
            assertNotEquals(first.stamp(), second.stamp());
            assertThrows(IOException.class, () -> perform(browser, first, "f1", "", null));
            assertEquals(List.of("stage=draft"), posts);

            browser.evaluate("setTimeout(() => location.assign('" + url(signIn, "/login") + "'), 0)");
            assertTrue(atSignIn.await(5, TimeUnit.SECONDS));
            assertThrows(IOException.class, () -> inspect(browser));
            assertThrows(IOException.class, () -> perform(browser, second, "f1", "", null));
            leaveSignIn.countDown();
            ready(browser, "/review");
            var last = inspect(browser);
            assertNotEquals(second.stamp(), last.stamp());
            assertThrows(IOException.class, () -> perform(browser, second, "f1", "", null));
            assertEquals(List.of("stage=draft"), posts);
            perform(browser, last, "f1", "", null);
            assertEquals("stage=review", completed.get(5, TimeUnit.SECONDS));
            assertThrows(IOException.class, () -> perform(browser, last, "f1", "", null));
            pending = inspect(browser);
        }
        try (var reopened = LoopbackPortal.open(home, url(journal, "/review"))) {
            ready(reopened, "/review");
            assertNotEquals(pending.stamp(), inspect(reopened).stamp());
            assertThrows(IOException.class, () -> perform(reopened, pending, "f1", "", null));
        }
        assertEquals(List.of("stage=draft", "stage=review"), posts);
    }

    @Test void silentLateChangesInvalidateReviewWithoutExposingHiddenData() throws Exception {
        journal = site();
        journal.createContext("/edit", e -> html(e, """
                <!doctype html><title>Review</title>
                <form action="/save" method="post" enctype="multipart/form-data">
                  <input type="hidden" name="article" value="private-first">
                  <label>Manuscript<input type="file" name="pdf"></label>
                  <input type="file" name="supplement" hidden>
                  <label>Article title<input name="heading" value="private-paper"></label>
                  <select name="kind" aria-label="Type"><option>Note</option><option>Article</option></select>
                  <label><input type="checkbox" name="consent">Authors agree</label>
                  <button>Submit</button>
                </form>
                <script>
                  function attach(text) {
                    const data = new DataTransfer();
                    data.items.add(new File([text], 'private-supplement.txt', {lastModified:1}));
                    document.forms[0].supplement.files = data.files;
                  }
                  attach('first');
                  addEventListener('update', event => setTimeout(() => {
                    const form = document.forms[0];
                    switch (event.detail) {
                      case 'article': form.article.value = 'private-second'; break;
                      case 'heading': form.heading.value = 'private-correction'; break;
                      case 'pdf': form.pdf.value = ''; break;
                      case 'supplement': attach('other'); break;
                      case 'kind': form.kind.selectedIndex = 1; break;
                      case 'consent': form.consent.checked = true; break;
                    }
                    dispatchEvent(new Event('updated'));
                  }, 25));
                </script>
                """));
        journal.createContext("/save", exchange -> {
            try (exchange) {
                posts.add(new String(exchange.getRequestBody().readAllBytes(), UTF_8));
                exchange.sendResponseHeaders(204, -1);
            }
        });
        journal.start();
        try (var browser = LoopbackPortal.open(home, url(journal, "/edit"))) {
            ready(browser, "/edit");
            var file = Files.writeString(home.resolve("private-attachment.txt"), "sample");
            perform(browser, inspect(browser), "f1", "", file);
            for (String change : List.of("article", "kind", "consent", "supplement", "pdf", "heading")) {
                var approved = inspect(browser);
                var button = approved.fields().getLast();
                assertEquals("Submit", button.label());
                browser.evaluate("""
                        new Promise(done => {
                          addEventListener('updated', () => done(true), {once:true});
                          dispatchEvent(new CustomEvent('update', {detail:'%s'}));
                        })
                        """.formatted(change));
                assertThrows(IOException.class, () -> perform(browser, approved, button.id(), "", null), change);
                var changed = inspect(browser);
                assertEquals(approved.fields(), changed.fields());
                assertNotEquals(approved.stamp(), changed.stamp());
                assertFalse(changed.toString().contains("private-"));
                assertEquals(changed, inspect(browser));
            }
        }
        assertEquals(List.of(), posts);
    }
}
