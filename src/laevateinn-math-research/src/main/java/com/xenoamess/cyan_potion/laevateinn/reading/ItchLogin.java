package com.xenoamess.cyan_potion.laevateinn.reading;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.reading.ItchAccountService.Failure;
import com.xenoamess.cyan_potion.laevateinn.reading.ItchAccountService.Reason;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;

/** One authorization-code grant. The browser never sees the verifier or access token. */
final class ItchLogin {
    static final String SCOPE = "profile:me profile:owned game:view:uploads";
    private static final String PATH = "/callback";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder URL64 = Base64.getUrlEncoder().withoutPadding();
    private static final String CLEAN = "history.replaceState(null,'',location.pathname)";
    private static final String POLICY = "default-src 'none'; base-uri 'none'; frame-ancestors 'none'; "
            + "form-action 'none'; script-src 'sha256-" + Base64.getEncoder().encodeToString(hash(CLEAN)) + "'";
    private static final byte[] PAGE = """
            <!doctype html><html lang="en"><meta charset="utf-8"><script>%s</script>
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>itch.io · Mathematical Days with Dr. Lævateinn</title>
            <main><h1>itch.io · Bookshelf / 书架</h1>
            <p>Return to the game to check your sign-in. You can close this tab. Please keep this URL private.</p>
            <p lang="zh-CN">请返回游戏查看登录结果。可以关闭此标签页，请勿分享本页网址。</p></main></html>
            """.formatted(CLEAN).getBytes(UTF_8);

    @FunctionalInterface
    interface Browser {
        void open(URI authorization) throws IOException, InterruptedException;
    }

    private final String state = random();
    private final String verifier = random();
    private final CompletableFuture<Map<String, String>> callback = new CompletableFuture<>();

    private static String random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return URL64.encodeToString(bytes);
    }

    private static byte[] hash(String input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input.getBytes(UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static String form(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(field -> field.getKey() + "=" + URLEncoder.encode(field.getValue(), UTF_8))
                .collect(Collectors.joining("&"));
    }

    String authorize(String client, Browser browser, Duration timeout) throws Failure, InterruptedException {
        HttpServer listener;
        try {
            listener = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException | RuntimeException unavailable) {
            throw new Failure(Reason.CALLBACK);
        }
        try {
            listener.createContext(PATH, this::receive);
            listener.start();
            String redirect = "http://127.0.0.1:" + listener.getAddress().getPort() + PATH;
            URI link = URI.create("https://itch.io/user/oauth?" + form(Map.of(
                    "client_id", client, "redirect_uri", redirect, "response_type", "code", "scope", SCOPE,
                    "state", state, "code_challenge_method", "S256", "code_challenge", URL64.encodeToString(hash(verifier)))));
            var result = await(link, browser, timeout);
            if (result.containsKey("error")) {
                throw new Failure("access_denied".equals(result.get("error")) ? Reason.DENIED : Reason.AUTHORIZATION);
            }
            return form(Map.of("client_id", client, "grant_type", "authorization_code", "code", result.get("code"),
                    "code_verifier", verifier, "redirect_uri", redirect));
        } finally {
            listener.stop(0);
        }
    }

    private Map<String, String> await(URI link, Browser browser, Duration timeout) throws Failure, InterruptedException {
        // Desktop.browse can block inside native code. Its lifetime must not hold the loopback listener.
        var launch = new FutureTask<>(() -> {
            browser.open(link);
            return callback.get();
        });
        Thread.startVirtualThread(launch);
        try {
            return launch.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException unavailable) {
            if (unavailable.getCause() instanceof VirtualMachineError fatal) throw fatal;
            throw new Failure(Reason.BROWSER);
        } catch (TimeoutException expired) {
            throw new Failure(Reason.TIMEOUT);
        } finally {
            // Some native launchers consume the interrupt before returning to callback.get().
            callback.cancel(false);
            launch.cancel(true);
        }
    }

    private void receive(HttpExchange exchange) throws IOException {
        var fields = parse(exchange);
        boolean valid = fields != null && !callback.isDone();
        try (exchange) {
            var headers = exchange.getResponseHeaders();
            headers.set("Cache-Control", "no-store");
            headers.set("Referrer-Policy", "no-referrer");
            headers.set("Content-Security-Policy", POLICY);
            headers.set("Cross-Origin-Opener-Policy", "same-origin");
            headers.set("X-Content-Type-Options", "nosniff");
            if (!valid) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            headers.set("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, PAGE.length);
            exchange.getResponseBody().write(PAGE);
        } finally {
            if (valid) callback.complete(fields);
        }
    }

    private Map<String, String> parse(HttpExchange request) {
        var uri = request.getRequestURI();
        String host = "127.0.0.1:" + request.getLocalAddress().getPort();
        if (!"GET".equals(request.getRequestMethod()) || !host.equals(request.getRequestHeaders().getFirst("Host"))
                || !PATH.equals(uri.getRawPath()) || uri.isAbsolute() || uri.getRawAuthority() != null
                || uri.getRawFragment() != null || uri.getRawQuery() == null) return null;
        var fields = new HashMap<String, String>();
        try {
            for (String pair : uri.getRawQuery().split("&", -1)) {
                int equals = pair.indexOf('=');
                if (equals <= 0) return null;
                String name = URLDecoder.decode(pair.substring(0, equals), UTF_8);
                String value = URLDecoder.decode(pair.substring(equals + 1), UTF_8);
                if (fields.put(name, value) != null || value.indexOf('\ufffd') >= 0
                        || value.chars().anyMatch(Character::isISOControl)) return null;
            }
        } catch (IllegalArgumentException malformed) {
            return null;
        }
        if (!state.equals(fields.get("state")) || fields.containsKey("code") == fields.containsKey("error")
                || fields.getOrDefault("code", fields.get("error")).isBlank()) return null;
        return fields;
    }
}
