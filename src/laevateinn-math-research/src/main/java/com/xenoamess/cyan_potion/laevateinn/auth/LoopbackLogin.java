package com.xenoamess.cyan_potion.laevateinn.auth;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Browser;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.LoginFailure;

import java.awt.Desktop;
import java.io.IOException;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A single browser round trip. The listener is gone before any token exchange. */
final class LoopbackLogin {
    private static final String DYNAMIC = "dynamic_agent_client";
    private static final String PATH = "/auth/callback";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();
    private static final String CLEAR_QUERY = "history.replaceState(null, '', location.pathname);";
    private static final String STYLE = """
            body{margin:0;background:#faf6e9;color:#143e37;font:1.1rem/1.7 system-ui,sans-serif}
            main{max-width:32rem;margin:12vh auto;padding:1.5rem}
            h1{font-size:1.6rem}p{margin:.7rem 0}small{color:#52645a}
            """;
    // Neither the page nor its policy depends on any callback parameter or authorization outcome.
    private static final byte[] PAGE = """
            <!doctype html>
            <html lang="zh-CN"><head><meta charset="utf-8">
            <script>%s</script>
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>请返回研究室</title><style>%s</style></head>
            <body><main>
            <h1>请返回游戏查看登录结果</h1>
            <p>研究室已收到浏览器的回复。现在可以关闭这个标签页。</p>
            <noscript><p>当前未启用脚本，地址栏可能仍含临时授权信息。</p></noscript>
            <p><small>为保护账号安全，请勿复制或转发本页网址。</small></p>
            </main></body></html>
            """.formatted(CLEAR_QUERY, STYLE).getBytes(UTF_8);
    private static final String POLICY = "default-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'";
    private static final String PAGE_POLICY = POLICY + "; script-src 'sha256-" + cspHash(CLEAR_QUERY)
            + "'; style-src 'sha256-" + cspHash(STYLE) + "'";

    static void browse(URI uri) throws IOException {
        try {
            Desktop.getDesktop().browse(uri);
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            throw new IOException("无法打开系统浏览器。");
        }
    }

    private static String random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return BASE64.encodeToString(bytes);
    }

    static String digest(String value) {
        return BASE64.encodeToString(sha256(value));
    }

    private static String cspHash(String value) {
        return Base64.getEncoder().encodeToString(sha256(value));
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static String encode(Map<String, String> form) {
        return form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), UTF_8) + "=" + URLEncoder.encode(e.getValue(), UTF_8))
                .collect(Collectors.joining("&"));
    }

    private final String state = random();
    private final String verifier = random();
    final String nonce = random();
    private final CompletableFuture<Map<String, String>> callback = new CompletableFuture<>();

    private final Duration timeout;
    private volatile boolean cancelled;
    private volatile FutureTask<Map<String, String>> pending;
    private HttpServer listener;

    LoopbackLogin() {
        this(Duration.ofMinutes(10));
    }

    LoopbackLogin(Duration timeout) {
        this.timeout = timeout;
    }

    void checkActive() throws InterruptedException {
        if (cancelled || Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }

    void cancel() {
        cancelled = true;
        finish();
    }

    private void finish() {
        var task = pending;
        if (task != null) task.cancel(true);
        callback.cancel(false);
        stop();
    }

    private synchronized void stop() {
        if (listener != null) {
            listener.stop(0);
            listener = null;
        }
    }

    static HttpServer listen(int port) throws LoginFailure {
        try {
            return HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        } catch (BindException busy) {
            throw new LoginFailure("本机登录回调端口不可用。请结束其他登录操作后重试。");
        } catch (IOException | SecurityException failure) {
            throw new LoginFailure("无法启动本机登录回调。请检查本机网络权限后重试。");
        }
    }

    private synchronized String start() throws IOException, InterruptedException {
        checkActive();
        listener = listen(0);
        listener.createContext(PATH, this::receive);
        listener.start();
        return "http://127.0.0.1:" + listener.getAddress().getPort() + PATH;
    }

    Map<String, String> authorize(Browser browser, String host, String client, boolean consent)
            throws IOException, InterruptedException {
        try {
            String redirect = start();
            var params = new HashMap<String, String>();
            params.put("client_id", client == null ? DYNAMIC : client);
            if (client == null) {
                params.put("agent_name_hint", "Mathematical Days with Dr. Lævateinn");
            } else if (consent) {
                params.put("prompt", "consent");
            }
            params.put("ext_agent_host_id", host);
            params.put("response_type", "code");
            params.put("redirect_uri", redirect);
            params.put("scope", "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct");
            params.put("resource", OpenAiOidc.RESOURCE);
            params.put("state", state);
            params.put("nonce", nonce);
            params.put("code_challenge_method", "S256");
            params.put("code_challenge", digest(verifier));
            URI url = URI.create(OpenAiOidc.ISSUER + "/api/accounts/authorize?" + encode(params));
            // Native launchers can block and consume interrupts. Keep the deadline and cancellation
            // on the caller so even a stuck launch cannot hold the listener or prevent a retry.
            pending = new FutureTask<>(() -> {
                checkActive();
                browser.open(url);
                return callback.get();
            });
            checkActive();
            Thread.startVirtualThread(pending);
            Map<String, String> result = pending.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            checkActive();
            if (result.containsKey("error")) {
                throw LoginFailure.authorization(result.get("error"));
            }
            String issued = result.getOrDefault("client_id", client);
            String code = result.getOrDefault("code", "");
            if (issued == null || issued.isBlank() || DYNAMIC.equals(issued) || code.isBlank()
                    || (client != null && !client.equals(issued))) {
                throw new LoginFailure("ChatGPT 返回的注册信息不匹配，请核对所选账号后重新登录。");
            }
            return Map.of("grant_type", "authorization_code", "code", code, "client_id", issued,
                    "code_verifier", verifier, "redirect_uri", redirect, "resource", OpenAiOidc.RESOURCE);
        } catch (CancellationException cancelledLogin) {
            throw new InterruptedException();
        } catch (TimeoutException e) {
            checkActive();
            throw new LoginFailure("ChatGPT 登录已超时，请返回游戏重新登录。");
        } catch (ExecutionException e) {
            checkActive();
            if (e.getCause() instanceof InterruptedException || e.getCause() instanceof CancellationException) {
                throw new InterruptedException();
            }
            if (e.getCause() instanceof Error error) throw error;
            throw new LoginFailure("无法打开或复制登录链接，请重试或选择其他登录方式。");
        } finally {
            finish();
        }
    }

    private void receive(HttpExchange exchange) throws IOException {
        URI uri = exchange.getRequestURI();
        Map<String, String> params = new HashMap<>();
        boolean valid = "GET".equals(exchange.getRequestMethod()) && PATH.equals(uri.getRawPath())
                && !uri.isAbsolute() && uri.getRawQuery() != null && !callback.isDone()
                && ("127.0.0.1:" + exchange.getLocalAddress().getPort()).equals(exchange.getRequestHeaders().getFirst("Host"));
        if (valid) valid = parseCallback(uri.getRawQuery(), params);
        try (exchange) {
            var headers = exchange.getResponseHeaders();
            headers.set("Cache-Control", "no-store");
            headers.set("Referrer-Policy", "no-referrer");
            headers.set("Content-Security-Policy", valid ? PAGE_POLICY : POLICY);
            headers.set("X-Frame-Options", "DENY");
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("Cross-Origin-Opener-Policy", "same-origin");
            headers.set("Content-Type", valid ? "text/html; charset=UTF-8" : "text/plain; charset=UTF-8");
            byte[] message = valid ? PAGE : "Invalid callback.".getBytes(UTF_8);
            exchange.sendResponseHeaders(valid ? 200 : 400, message.length);
            exchange.getResponseBody().write(message);
        } finally {
            if (valid) {
                callback.complete(params);
            }
        }
    }

    private static String decodeField(String field) throws CharacterCodingException {
        // Preserve each form byte until strict UTF-8 decoding. URLDecoder alone replaces malformed sequences.
        byte[] bytes = URLDecoder.decode(field, ISO_8859_1).getBytes(ISO_8859_1);
        String decoded = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        if (decoded.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException();
        return decoded;
    }

    private boolean parseCallback(String query, Map<String, String> params) {
        try {
            for (String pair : query.split("&")) {
                String[] fields = pair.split("=", 2);
                if (fields.length != 2 || params.put(decodeField(fields[0]), decodeField(fields[1])) != null) {
                    return false;
                }
            }
            // An incomplete redirect must not consume the one callback. A denial takes priority over a code.
            String outcome = params.containsKey("error") ? params.get("error") : params.get("code");
            return outcome != null && !outcome.isBlank() && state.equals(params.get("state"))
                    && OpenAiOidc.ISSUER.equals(params.getOrDefault("iss", OpenAiOidc.ISSUER));
        } catch (IllegalArgumentException | CharacterCodingException malformed) {
            return false;
        }
    }
}
