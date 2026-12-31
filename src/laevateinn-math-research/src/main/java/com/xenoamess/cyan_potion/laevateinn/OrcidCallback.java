package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A single browser handoff. Only the verified identifier may reach the game thread. */
final class OrcidCallback implements AutoCloseable {
    @FunctionalInterface
    interface Check {
        String verify(String idToken) throws IOException, InterruptedException;
    }

    private static final int PORT = 49328;
    private static final String PATH = "/orcid/complete";
    private static final int MAX_BYTES = 32 * 1024;
    private static final Pattern FORM = Pattern.compile(
            "(?i)application/x-www-form-urlencoded(?:\\h*;\\h*charset\\h*=\\h*(?:utf-8|\"utf-8\"))?");

    private final HttpServer server;
    private final String origin;
    private final String state;
    private final Check verify;
    private final CompletableFuture<String> result = new CompletableFuture<>();
    private final AtomicReference<Thread> checking = new AtomicReference<>();
    private boolean closed;

    static OrcidCallback listen(String origin, String state, Check verify) throws IOException {
        if (!validOrigin(origin) || state == null || state.isBlank() || verify == null) {
            throw new IOException("ORCID 验证设置无效。");
        }
        try {
            return new OrcidCallback(origin, state, verify);
        } catch (IOException | SecurityException unavailable) {
            throw new IOException("无法监听本机 ORCID 验证端口，请关闭其他验证窗口后重试。");
        }
    }

    private static boolean validOrigin(String origin) {
        if (origin == null) return false;
        try {
            var uri = URI.create(origin);
            return uri.getHost() != null && uri.getRawUserInfo() == null && !origin.endsWith(":")
                    && uri.getPort() != 0 && uri.getPort() <= 65535
                    && origin.equals("https://" + uri.getRawAuthority());
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private OrcidCallback(String origin, String state, Check verify) throws IOException {
        this.origin = origin;
        this.state = state;
        this.verify = verify;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", PORT), 0);
        server.createContext("/", this::receive);
        // An incomplete local request must not block the browser's callback.
        server.setExecutor(Thread::startVirtualThread);
        server.start();
    }

    String await() throws IOException, InterruptedException {
        try {
            return result.get(5, TimeUnit.MINUTES);
        } catch (TimeoutException timeout) {
            throw new IOException("ORCID 验证已超时，请重新验证。");
        } catch (ExecutionException failure) {
            throw new IOException("未能完成 ORCID 验证。");
        } finally {
            close();
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        result.complete("");
        var worker = checking.get();
        if (worker != null) worker.interrupt();
        server.stop(0);
    }

    private static String single(Headers headers, String name) {
        var values = headers.get(name);
        return values != null && values.size() == 1 ? values.getFirst() : "";
    }

    private static int preflight(Headers request, Headers response) {
        if (!"POST".equals(single(request, "Access-Control-Request-Method"))
                || request.containsKey("Access-Control-Request-Headers")
                && !"Content-Type".equalsIgnoreCase(single(request, "Access-Control-Request-Headers"))) return 403;
        if (request.containsKey("Access-Control-Request-Private-Network")) {
            if (!"true".equals(single(request, "Access-Control-Request-Private-Network"))) return 403;
            response.set("Access-Control-Allow-Private-Network", "true");
        }
        response.set("Access-Control-Allow-Methods", "POST");
        response.set("Access-Control-Allow-Headers", "Content-Type");
        return 204;
    }

    private void receive(HttpExchange exchange) throws IOException {
        String accepted = null;
        try (exchange) {
            var request = exchange.getRequestHeaders();
            var response = exchange.getResponseHeaders();
            response.set("Cache-Control", "no-store");
            response.set("Referrer-Policy", "no-referrer");
            response.set("Vary", "Origin");
            response.set("Connection", "close");
            if (!PATH.equals(exchange.getRequestURI().toString())
                    || !("127.0.0.1:" + PORT).equals(single(request, "Host"))
                    || !origin.equals(single(request, "Origin"))) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            response.set("Access-Control-Allow-Origin", origin);
            if ("OPTIONS".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(preflight(request, response), -1);
                return;
            }
            if (!"POST".equals(exchange.getRequestMethod()) || request.containsKey("Content-Encoding")
                    || !FORM.matcher(single(request, "Content-Type")).matches()) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            var form = parse(exchange.getRequestBody().readNBytes(MAX_BYTES + 1));
            if (!state.equals(form.get("state"))) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            if (!checking.compareAndSet(null, Thread.currentThread()) || result.isDone()) {
                exchange.sendResponseHeaders(409, -1);
                return;
            }
            accepted = check(form);
            exchange.sendResponseHeaders(accepted == null || result.isDone() ? 400 : 200, -1);
        } finally {
            // Flush the browser response before await() can stop the listener.
            if (accepted != null) result.complete(accepted);
            checking.compareAndSet(Thread.currentThread(), null);
        }
    }

    private String check(Map<String, String> form) {
        if ("access_denied".equals(form.get("error"))) return "";
        String token = form.get("id_token");
        if (token == null || token.isBlank()) return null;
        try {
            String id = verify.verify(token);
            return id == null || id.isBlank() ? null : id;
        } catch (IOException | RuntimeException invalid) {
            // Never echo or log a verifier diagnostic. A rejected token cannot consume the attempt.
            return null;
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private static Map<String, String> parse(byte[] bytes) {
        if (bytes.length > MAX_BYTES) return Map.of();
        String[] pairs = new String(bytes, ISO_8859_1).split("&", 3);
        if (pairs.length != 2) return Map.of();
        var fields = new HashMap<String, String>();
        try {
            for (String pair : pairs) {
                int split = pair.indexOf('=');
                if (split <= 0 || fields.put(decode(pair.substring(0, split)), decode(pair.substring(split + 1))) != null) {
                    return Map.of();
                }
            }
        } catch (IllegalArgumentException | IOException malformed) {
            return Map.of();
        }
        return fields;
    }

    private static String decode(String field) throws IOException {
        byte[] bytes = URLDecoder.decode(field, ISO_8859_1).getBytes(ISO_8859_1);
        String decoded = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        if (decoded.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException();
        return decoded;
    }
}
