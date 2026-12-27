package com.xenoamess.cyan_potion.laevateinn.zenodo;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;

/** All authenticated requests stay on one fixed HTTPS origin. Never expose response bodies in errors. */
final class ZenodoApi implements AutoCloseable {
    static final String DEPOSITS = "/api/deposit/depositions";
    static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private static final int JSON_LIMIT = 1024 * 1024;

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
    private final Transport transport;
    private final char[] token;
    private boolean closed;

    ZenodoApi(ZenodoClient.Site site, char[] token, Transport transport) {
        origin = site.origin;
        this.transport = transport;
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

    static Transport https() {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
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

    String filePath(JsonNode draft) throws IOException {
        String bucket = draft.path("links").path("bucket").asText("");
        if (!bucket.startsWith(origin) || !bucket.substring(origin.length()).matches("/api/files/[A-Za-z0-9-]+")) {
            throw new IOException("Zenodo 返回的文件地址不属于当前站点或格式不正确。");
        }
        return bucket.substring(origin.length()) + "/main.pdf";
    }

    JsonNode json(String method, String path, byte[] body, int expected) throws IOException {
        Reply reply = request(method, path, body, JSON_LIMIT);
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

    void upload(String path, byte[] pdf) throws IOException {
        Reply reply = request("PUT", path, pdf, JSON_LIMIT);
        if (reply.status != 200) {
            check(reply, 201);
        }
    }

    void publish(String path) throws IOException {
        check(request("POST", path + "/actions/publish", null, JSON_LIMIT), 202);
    }

    byte[] download(String path, int length) throws IOException {
        Reply reply = request("GET", path, null, length);
        check(reply, 200);
        return reply.body;
    }

    private Reply request(String method, String path, byte[] body, int limit) throws IOException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(origin + path))
                .timeout(Duration.ofMinutes(2))
                .header("User-Agent", "Laevateinn/1.0 (+https://github.com/xenoamess-s-civilization/xenoamess-s-civilization)");
        synchronized (this) {
            if (closed || Thread.currentThread().isInterrupted()) {
                throw new IOException("Zenodo 会话已关闭或操作已中断。");
            }
            if (!path.startsWith("/api/records/")) {
                builder.header("Authorization", "Bearer " + new String(token));
            }
        }
        if (body != null) {
            builder.header("Content-Type", path.startsWith("/api/files/") ? "application/pdf" : "application/json");
        }
        HttpRequest request = builder.method(method, body == null
                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body)).build();
        try {
            return transport.send(request, limit);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Zenodo 操作中断。请先核对草稿或公开记录。");
        } catch (IOException | RuntimeException failed) {
            throw new IOException("Zenodo 通信失败。请先核对草稿或公开记录，勿重复提交。");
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
        transport.close();
    }
}
