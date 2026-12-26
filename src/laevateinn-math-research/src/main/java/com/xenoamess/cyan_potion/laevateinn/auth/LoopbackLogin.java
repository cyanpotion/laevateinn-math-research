package com.xenoamess.cyan_potion.laevateinn.auth;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.awt.Desktop;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;

/** A single browser round trip. The listener is gone before any token exchange. */
final class LoopbackLogin {
    private static final String DYNAMIC = "dynamic_agent_client";
    private static final String PATH = "/auth/callback";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();

    interface Browser {
        void open(URI uri) throws IOException, InterruptedException;
    }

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
        try {
            return BASE64.encodeToString(MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8)));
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

    Map<String, String> authorize(Browser browser, String host, String client, boolean consent)
            throws IOException, InterruptedException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String redirect = "http://127.0.0.1:" + server.getAddress().getPort() + PATH;
        try {
            server.createContext(PATH, this::receive);
            server.start();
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
            browser.open(URI.create(OpenAiOidc.ISSUER + "/api/accounts/authorize?" + encode(params)));
            Map<String, String> result = callback.get(10, TimeUnit.MINUTES);
            if (result.containsKey("error")) {
                throw new IOException("access_denied".equals(result.get("error"))
                        ? "已取消 ChatGPT 授权。" : "未能完成 ChatGPT 授权。");
            }
            String issued = result.getOrDefault("client_id", client);
            String code = result.getOrDefault("code", "");
            if (issued == null || issued.isBlank() || DYNAMIC.equals(issued) || code.isBlank()
                    || (client != null && !client.equals(issued))) {
                throw new IOException("ChatGPT 返回的注册信息不匹配。");
            }
            return Map.of("grant_type", "authorization_code", "code", code, "client_id", issued,
                    "code_verifier", verifier, "redirect_uri", redirect, "resource", OpenAiOidc.RESOURCE);
        } catch (TimeoutException | ExecutionException e) {
            throw new IOException("ChatGPT 登录未完成，请重试。");
        } finally {
            server.stop(0);
        }
    }

    private void receive(HttpExchange exchange) throws IOException {
        URI uri = exchange.getRequestURI();
        Map<String, String> params = new HashMap<>();
        boolean valid = "GET".equals(exchange.getRequestMethod()) && PATH.equals(uri.getRawPath())
                && !uri.isAbsolute() && uri.getRawQuery() != null && !callback.isDone()
                && ("127.0.0.1:" + exchange.getLocalAddress().getPort()).equals(exchange.getRequestHeaders().getFirst("Host"));
        if (valid) {
            for (String pair : uri.getRawQuery().split("&")) {
                String[] fields = pair.split("=", 2);
                if (fields.length != 2 || params.put(URLDecoder.decode(fields[0], UTF_8),
                        URLDecoder.decode(fields[1], UTF_8)) != null) {
                    valid = false;
                    break;
                }
            }
            valid &= state.equals(params.get("state"))
                    && OpenAiOidc.ISSUER.equals(params.getOrDefault("iss", OpenAiOidc.ISSUER));
        }
        try (exchange) {
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
            byte[] message = (valid ? "请返回游戏查看登录结果。 You can close this tab." : "Invalid callback.").getBytes(UTF_8);
            exchange.sendResponseHeaders(valid ? 200 : 400, message.length);
            exchange.getResponseBody().write(message);
        } finally {
            if (valid) {
                callback.complete(params);
            }
        }
    }
}
