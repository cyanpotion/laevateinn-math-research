package com.xenoamess.cyan_potion.laevateinn.network;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/** Anonymous connectivity check. Only two fixed public resources are requested, never a URL from a response. */
public final class NetworkCheck {
    private static final String ISSUER = "https://auth.openai.com";
    private static final URI CONFIGURATION = URI.create(ISSUER + "/.well-known/openid-configuration");
    private static final URI KEYS = URI.create(ISSUER + "/.well-known/jwks.json");
    private static final Duration TIMEOUT = Duration.ofSeconds(8);
    private static final int LIMIT = 256 << 10;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private NetworkCheck() {}

    /** A null selector means a direct connection, as for the login client. No login or model request is made. */
    public static String run(ProxySelector selector) throws InterruptedException {
        checkCancelled();
        HttpClient client;
        try {
            // No client certificates, cookies, account session, authenticator or redirect handling.
            var tls = SSLContext.getInstance("TLS");
            tls.init(new KeyManager[0], null, null);
            client = HttpClient.newBuilder().sslContext(tls).connectTimeout(Duration.ofSeconds(5))
                    .proxy(selector == null ? HttpClient.Builder.NO_PROXY : selector)
                    .followRedirects(HttpClient.Redirect.NEVER).build();
        } catch (GeneralSecurityException unavailable) {
            return "TLS 安全连接初始化失败。尚未验证账号。";
        } catch (RuntimeException unavailable) {
            return "无法建立网络连接。尚未验证账号。";
        }
        try {
            return check(client::sendAsync, TIMEOUT);
        } finally {
            client.shutdownNow();
        }
    }

    @FunctionalInterface
    interface Sender {
        CompletableFuture<HttpResponse<byte[]>> send(HttpRequest request, HttpResponse.BodyHandler<byte[]> handler);
    }

    private record Probe(boolean ok, String result) {}

    static String check(Sender sender, Duration timeout) throws InterruptedException {
        var config = probe(sender, CONFIGURATION, timeout);
        var keys = probe(sender, KEYS, timeout);
        checkCancelled();
        return "授权配置 " + config.result() + "，公钥列表 " + keys.result() + "。"
                + (config.ok() && keys.ok() ? "授权服务和公钥可达，尚未验证账号。" : "网络检查未通过，尚未验证账号。");
    }

    private static Probe probe(Sender sender, URI uri, Duration timeout) throws InterruptedException {
        checkCancelled();
        var request = HttpRequest.newBuilder(uri).timeout(timeout).header("Accept", "application/json").GET().build();
        var status = new AtomicInteger();
        var limited = HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), LIMIT);
        HttpResponse<byte[]> response;
        try {
            var pending = sender.send(request, info -> {
                status.set(info.statusCode());
                return limited.apply(info);
            });
            try {
                // Bound the complete body as well as connection establishment and headers.
                response = pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } finally {
                if (!pending.isDone()) pending.cancel(true);
            }
        } catch (TimeoutException | ExecutionException | RuntimeException failure) {
            checkCancelled();
            String prefix = status.get() == 0 ? "" : "HTTP " + status.get() + "，";
            return new Probe(false, prefix + failureMessage(failure, status.get() != 0));
        }
        String code = "HTTP " + response.statusCode();
        if (response.statusCode() != 200) {
            boolean redirect = response.statusCode() >= 300 && response.statusCode() < 400;
            return new Probe(false, code + (redirect ? "，未跟随重定向" : ""));
        }
        try {
            JsonNode data = JSON.readTree(response.body());
            if (uri.equals(CONFIGURATION) ? configuration(data) : keyList(data)) return new Probe(true, code);
        } catch (IOException | RuntimeException invalid) {
            // Parser messages and server error bodies may contain private data.
        }
        return new Probe(false, code + "，公开信息不符");
    }

    private static boolean configuration(JsonNode data) {
        return ISSUER.equals(data.path("issuer").textValue())
                && (ISSUER + "/api/accounts/oauth/token").equals(data.path("token_endpoint").textValue())
                && KEYS.toString().equals(data.path("jwks_uri").textValue());
    }

    private static boolean keyList(JsonNode data) {
        var keys = data.path("keys");
        if (!keys.isArray()) return false;
        for (var key : keys) {
            // Match the metadata expected by OpenAiOidc. Only login validates the key itself.
            String id = key.path("kid").textValue();
            if (id != null && !id.isBlank() && "RSA".equals(key.path("kty").textValue())
                    && (!key.has("use") || "sig".equals(key.get("use").textValue()))
                    && (!key.has("alg") || "RS256".equals(key.get("alg").textValue()))) return true;
        }
        return false;
    }

    private static String failureMessage(Throwable error, boolean headersReceived) {
        for (int i = 0; error != null && i < 10; i++, error = error.getCause()) {
            if (error instanceof TimeoutException || error instanceof HttpTimeoutException
                    || error instanceof SocketTimeoutException) return "请求超时";
            if (error instanceof SSLException) return "TLS 安全连接失败";
        }
        return headersReceived ? "响应过大或读取失败" : "无法连接";
    }

    private static void checkCancelled() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("已取消网络检查。");
    }
}
