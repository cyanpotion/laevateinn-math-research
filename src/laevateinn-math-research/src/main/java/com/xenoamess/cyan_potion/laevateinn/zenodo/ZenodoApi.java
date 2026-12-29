package com.xenoamess.cyan_potion.laevateinn.zenodo;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** All authenticated requests stay on one fixed HTTPS origin. Never expose response bodies in errors. */
final class ZenodoApi implements AutoCloseable {
    static final String DEPOSITS = "/api/deposit/depositions";
    static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private static final int JSON_LIMIT = 1024 * 1024;
    private static final ZenodoClient.Recheck NO_RESERVATION = () -> {};

    record Reply(int status, byte[] body) {
    }

    /** Only an actual access denial from the initial create endpoint can release its reservation. */
    static final class CreationRejected extends IOException {
        private static final long serialVersionUID = 1L;

        private CreationRejected(int status) {
            super("Zenodo HTTP " + status + "，本站已拒绝建稿。请核对令牌及写入权限。");
        }
    }

    @FunctionalInterface
    interface Transport extends AutoCloseable {
        Reply send(HttpRequest request, int limit) throws IOException, InterruptedException;

        @Override
        default void close() {
        }
    }

    private final String origin;
    private final ProxySelector network;
    private final Transport shared;
    private final Set<Transport> active = new HashSet<>();
    private final char[] token;
    private boolean closed;

    ZenodoApi(ZenodoClient.Site site, char[] token, ProxySelector network, Transport shared) {
        origin = site.origin;
        this.network = network;
        this.shared = shared;
        if (token == null || token.length == 0 || token.length > 4096) {
            throw new IllegalArgumentException("请填写 Zenodo 个人访问令牌。");
        }
        for (char c : token) {
            if (c < 33 || c > 126) {
                throw new IllegalArgumentException("Zenodo 令牌含无效字符。");
            }
        }
        this.token = token.clone();
    }

    // Pin a single decision before creating a non-repeatable reservation. A new connection per
    // request prevents an older tunnel from carrying traffic after the player changes settings.
    private Transport route(URI destination) throws ZenodoClient.RouteUnavailable {
        try {
            Proxy selected = network.select(destination).getFirst();
            ProxySelector fixed;
            if (selected == Proxy.NO_PROXY) {
                fixed = HttpClient.Builder.NO_PROXY;
            } else if (selected.type() == Proxy.Type.HTTP && selected.address() instanceof InetSocketAddress address) {
                fixed = ProxySelector.of(address);
            } else {
                throw new ZenodoClient.RouteUnavailable();
            }
            return shared == null ? https(fixed) : shared;
        } catch (RuntimeException invalid) {
            // An unavailable selector may include a private proxy host or account in its message.
            throw new ZenodoClient.RouteUnavailable();
        }
    }

    private static Transport https(ProxySelector fixed) {
        HttpClient client = HttpClient.newBuilder().proxy(fixed).connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        return new Transport() {
            @Override
            public Reply send(HttpRequest request, int limit) throws IOException, InterruptedException {
                var reply = client.send(request, HttpResponse.BodyHandlers.limiting(
                        HttpResponse.BodyHandlers.ofByteArray(), limit));
                return new Reply(reply.statusCode(), reply.body());
            }

            @Override
            public void close() {
                client.shutdownNow();
            }
        };
    }

    String bucketPath(JsonNode draft) throws IOException {
        String bucket = draft.path("links").path("bucket").asText("");
        if (!bucket.startsWith(origin) || !bucket.substring(origin.length()).matches("/api/files/[A-Za-z0-9-]+")) {
            throw new IOException("Zenodo 返回的文件地址不属于当前站点或格式不正确。");
        }
        return bucket.substring(origin.length());
    }

    JsonNode json(String method, String path, byte[] body, int expected) throws IOException {
        return json(method, path, body, expected, NO_RESERVATION);
    }

    JsonNode json(String method, String path, byte[] body, int expected, ZenodoClient.Recheck reserve) throws IOException {
        Reply reply = request(method, path, body, JSON_LIMIT, reserve);
        if ("POST".equals(method) && DEPOSITS.equals(path) && (reply.status == 401 || reply.status == 403)) {
            throw new CreationRejected(reply.status);
        }
        if (reply.status == 404 && path.startsWith("/api/records/")) {
            return JSON.missingNode();
        }
        check(reply, expected);
        try {
            JsonNode data = JSON.readTree(reply.body);
            if (data.isArray() || data.isObject()) {
                return data;
            }
        } catch (IOException | RuntimeException ignored) {
            // A malformed response can contain credentials or unpublished material.
        }
        throw new IOException("无法解析 Zenodo 回执，请核对远端状态。");
    }

    void upload(String path, byte[] bytes, ZenodoClient.Recheck beforeSend) throws IOException {
        Reply reply = request("PUT", path, bytes, JSON_LIMIT, beforeSend);
        if (reply.status != 200) {
            check(reply, 201);
        }
    }

    void publish(String path, ZenodoClient.Recheck reserve) throws IOException {
        check(request("POST", path + "/actions/publish", null, JSON_LIMIT, reserve), 202);
    }

    byte[] download(String path, int length) throws IOException {
        return download(path, length, NO_RESERVATION);
    }

    byte[] download(String path, int length, ZenodoClient.Recheck beforeSend) throws IOException {
        Reply reply = request("GET", path, null, length, beforeSend);
        check(reply, 200);
        return reply.body;
    }

    private synchronized void checkOpen() throws IOException {
        if (closed || Thread.currentThread().isInterrupted()) {
            throw new IOException("Zenodo 会话已关闭或操作已中断。");
        }
    }

    private Reply request(String method, String path, byte[] body, int limit, ZenodoClient.Recheck reserve)
            throws IOException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(origin + path))
                .timeout(Duration.ofMinutes(2))
                .header("User-Agent", "Laevateinn/1.0 (+https://github.com/xenoamess-s-civilization/xenoamess-s-civilization)");
        synchronized (this) {
            checkOpen();
            if (!path.startsWith("/api/records/")) {
                builder.header("Authorization", "Bearer " + new String(token));
            }
        }
        if (body != null) {
            builder.header("Content-Type", !path.startsWith("/api/files/") ? "application/json"
                    : path.endsWith("/research.zip") ? "application/zip" : "application/pdf");
        }
        HttpRequest request = builder.method(method, body == null
                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body)).build();
        Transport transport = route(request.uri());
        try {
            synchronized (this) {
                checkOpen();
                if (shared == null) active.add(transport);
            }
            reserve.verify();
            checkOpen();
            try {
                return transport.send(request, limit);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Zenodo 操作中断。请先核对草稿或公开记录。");
            } catch (IOException | RuntimeException failed) {
                throw new IOException("Zenodo 通信失败。请先核对草稿或公开记录，勿重复提交。");
            }
        } finally {
            if (shared == null) {
                synchronized (this) { active.remove(transport); }
                transport.close();
            }
        }
    }

    private static void check(Reply reply, int expected) throws IOException {
        if (reply.status != expected) {
            String reason = switch (reply.status) {
                case 401 -> "令牌无效";
                case 403 -> "请核对令牌权限及草稿归属";
                case 400, 422 -> "请核对元数据和文件";
                case 429 -> "请求过于频繁";
                default -> "请核对远端状态";
            };
            throw new IOException("Zenodo HTTP " + reply.status + "，" + reason + "。");
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        Arrays.fill(token, '\0');
        if (shared != null) shared.close();
        active.forEach(Transport::close);
        active.clear();
    }
}
