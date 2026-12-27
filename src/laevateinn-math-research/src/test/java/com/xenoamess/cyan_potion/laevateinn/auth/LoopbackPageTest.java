package com.xenoamess.cyan_potion.laevateinn.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Simulate the browser locally. Never open the supplied authorization URL. */
@Timeout(20)
class LoopbackPageTest {
    private static final String CLIENT = "fixture-client";
    private static final String HOST = "urn:uuid:12345678-0000-4000-8000-000000000001";

    private static String field(URI url, String key) {
        for (String pair : url.getRawQuery().split("&")) {
            if (pair.startsWith(key + "=")) return URLDecoder.decode(pair.substring(key.length() + 1), UTF_8);
        }
        throw new AssertionError("Missing authorization field");
    }

    private static HttpResponse<String> get(HttpClient client, String url) throws IOException, InterruptedException {
        var uri = URI.create(url);
        assertEquals("127.0.0.1", uri.getHost());
        return client.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(4)).build(),
                HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private static String hash(String text) throws Exception {
        return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)));
    }

    private static String inline(String html, String tag) {
        String start = "<" + tag + ">";
        assertEquals(2, html.split(start, -1).length);
        return html.substring(html.indexOf(start) + start.length(), html.indexOf("</" + tag + ">"));
    }

    @Test void bothCodeAndDenialReturnTheSamePrivatePageWithSynchronousHistoryCleanup() throws Exception {
        try (var client = HttpClient.newBuilder().proxy(ProxySelector.of(null)).build()) {
            var response = new AtomicReference<HttpResponse<String>>();
            var grant = new LoopbackLogin().authorize(url -> {
                String state = field(url, "state");
                var page = get(client, field(url, "redirect_uri") + "?state=" + state
                        + "&code=fixture%2Bcode&client_id=" + CLIENT + "&extra=%3Cscript%3Eprivate-data");
                assertFalse(page.body().contains(state));
                response.set(page);
            }, HOST, null, false);
            assertEquals("fixture+code", grant.get("code"));
            var page = response.get();
            assertEquals(200, page.statusCode());
            String html = page.body();
            assertTrue(html.contains("请返回游戏查看登录结果") && html.contains("<noscript>") && html.contains("勿复制或转发"));
            for (String forbidden : List.of("登录成功", "已登录", "已授权", CLIENT, "fixture", "private-data",
                    "https:", "http:", "src=", "href=", "fetch(", "url(")) {
                assertFalse(html.contains(forbidden));
            }
            var headers = page.headers();
            assertEquals("text/html; charset=UTF-8", headers.firstValue("Content-Type").orElseThrow());
            assertEquals("no-store", headers.firstValue("Cache-Control").orElseThrow());
            assertEquals("no-referrer", headers.firstValue("Referrer-Policy").orElseThrow());
            assertEquals("DENY", headers.firstValue("X-Frame-Options").orElseThrow());
            assertEquals("nosniff", headers.firstValue("X-Content-Type-Options").orElseThrow());
            String script = inline(html, "script");
            assertEquals("history.replaceState(null, '', location.pathname);", script);
            assertTrue(html.indexOf("<script>") < html.indexOf("<body>"));
            String policy = headers.firstValue("Content-Security-Policy").orElseThrow();
            assertEquals("default-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'; "
                    + "script-src 'sha256-" + hash(script) + "'; style-src 'sha256-" + hash(inline(html, "style")) + "'",
                    policy);
            assertThrows(ChatGptAuth.LoginFailure.class, () -> new LoopbackLogin().authorize(url -> {
                var denial = get(client, field(url, "redirect_uri") + "?state=" + field(url, "state")
                        + "&error=access_denied&error_description=other-private-data");
                assertEquals(200, denial.statusCode());
                assertEquals(html, denial.body());
                assertEquals(policy, denial.headers().firstValue("Content-Security-Policy").orElseThrow());
            }, HOST, CLIENT, false));
        }
    }

    @Test void invalidRequestsGetOnlyPlainTextAndCannotConsumeTheNextValidCallback() throws Exception {
        try (var client = HttpClient.newBuilder().proxy(ProxySelector.of(null)).build()) {
            var grant = new LoopbackLogin().authorize(url -> {
                var redirect = field(url, "redirect_uri");
                String state = "?state=" + field(url, "state");
                for (String query : List.of("", "?state=unrelated", state + "&missing-equals", state + "&iss=other",
                        state + "&st%61te=duplicate", state + "&code=one&code=two")) {
                    var rejected = get(client, redirect + query);
                    assertEquals(400, rejected.statusCode());
                    assertEquals("text/plain; charset=UTF-8", rejected.headers().firstValue("Content-Type").orElseThrow());
                    assertEquals("Invalid callback.", rejected.body());
                    assertEquals("no-store", rejected.headers().firstValue("Cache-Control").orElseThrow());
                }
                assertEquals(200, get(client, redirect + state + "&code=fresh").statusCode());
            }, HOST, CLIENT, false);
            assertEquals("fresh", grant.get("code"));
        }
    }
}
