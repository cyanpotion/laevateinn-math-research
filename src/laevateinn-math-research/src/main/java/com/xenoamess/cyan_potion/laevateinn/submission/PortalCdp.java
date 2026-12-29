package com.xenoamess.cyan_potion.laevateinn.submission;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** One private browser socket, one tab, and at most one outstanding command. Never replay a command. */
final class PortalCdp implements AutoCloseable, WebSocket.Listener {
    static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration CONNECT = Duration.ofSeconds(5);
    private final HttpClient client = HttpClient.newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY).connectTimeout(CONNECT).build();
    private WebSocket socket;
    private volatile String session;
    private volatile Pending pending;
    private long sequence;
    private StringBuilder fragments = new StringBuilder();
    private final CompletableFuture<Void> disconnected = new CompletableFuture<>();

    private record Pending(long id, CompletableFuture<JsonNode> reply) {}

    void connect(Process browser, Path profile) throws IOException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        try {
            URI endpoint;
            while ((endpoint = endpoint(profile)) == null) waitForStart(browser, deadline);
            socket = client.newWebSocketBuilder().connectTimeout(CONNECT)
                    .buildAsync(endpoint, this).get(CONNECT.toMillis(), TimeUnit.MILLISECONDS);
            JsonNode processes = call("SystemInfo.getProcessInfo", Map.of()).path("processInfo");
            if (!browser.isAlive() || processes.valueStream().noneMatch(p ->
                    p.path("type").asText().equals("browser") && p.path("id").asLong() == browser.pid())) {
                throw new IOException("未能核对投稿浏览器进程。");
            }
            while (true) {
                for (JsonNode target : call("Target.getTargets", Map.of()).path("targetInfos")) {
                    if ("page".equals(target.path("type").asText()) && !target.has("openerId")
                            && !target.path("attached").asBoolean() && "about:blank".equals(target.path("url").asText())) {
                        session = call("Target.attachToTarget", Map.of("targetId", target.path("targetId").asText(),
                                "flatten", true)).path("sessionId").textValue();
                        if (session == null) throw new IOException("无法连接投稿标签页。");
                        return;
                    }
                }
                waitForStart(browser, deadline);
            }
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("投稿浏览器启动已取消。");
        } catch (TimeoutException | ExecutionException failure) {
            throw new IOException("无法连接独立投稿浏览器。");
        }
    }

    private static void waitForStart(Process browser, long deadline) throws IOException, InterruptedException {
        if (!browser.isAlive() || System.nanoTime() >= deadline) throw new IOException("投稿浏览器未能启动。");
        Thread.sleep(50);
    }

    // Chromium writes this rendezvous file only after binding its own ephemeral port.
    static URI endpoint(Path profile) throws IOException {
        Path path = profile.resolve("DevToolsActivePort");
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null;
        var lines = Files.readAllLines(path);
        if (lines.size() < 2) return null;
        if (lines.size() != 2 || !lines.getFirst().matches("[1-9][0-9]{0,4}")
                || Integer.parseInt(lines.getFirst()) > 65535
                || !lines.getLast().matches("/devtools/browser/[0-9a-fA-F-]+")) {
            throw new IOException("投稿浏览器端口无效。");
        }
        return URI.create("ws://127.0.0.1:" + lines.getFirst() + lines.getLast());
    }

    JsonNode call(String method, Map<String, ?> params) throws IOException {
        if (!alive()) throw new IOException("投稿浏览器连接已断开。");
        var request = JSON.createObjectNode().put("id", ++sequence).put("method", method);
        if (session != null && !method.equals("Browser.close")) request.put("sessionId", session);
        request.set("params", JSON.valueToTree(params));
        var current = new Pending(sequence, new CompletableFuture<>());
        pending = current;
        try {
            if (!alive()) throw new IOException("投稿浏览器连接已断开。");
            var answer = socket.sendText(JSON.writeValueAsString(request), true)
                    .thenCompose(sent -> current.reply()).get(method.equals("Browser.close") ? 2 : 20, TimeUnit.SECONDS);
            if (!answer.path("result").isObject()) throw new IOException("投稿页面状态已变化，请重新检查。");
            return answer.path("result");
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            disconnect();
            throw new InterruptedIOException("已中断投稿浏览器操作，请在期刊系统核对结果。");
        } catch (TimeoutException | ExecutionException | IllegalStateException failure) {
            disconnect();
            throw new IOException("投稿浏览器未响应，请在期刊系统核对结果。");
        } finally {
            pending = null;
        }
    }

    @Override public CompletionStage<?> onText(WebSocket socket, CharSequence text, boolean last) {
        fragments.append(text);
        if (last) {
            try {
                JsonNode message = JSON.readTree(fragments.toString());
                Pending current = pending;
                if (current != null && message.path("id").asLong() == current.id()) {
                    current.reply().complete(message);
                } else if ("Target.detachedFromTarget".equals(message.path("method").asText())
                        && session != null && session.equals(message.at("/params/sessionId").asText())) {
                    disconnect();
                }
            } catch (IOException malformed) {
                disconnect();
            }
            fragments = new StringBuilder();
        }
        socket.request(1);
        return null;
    }

    @Override public CompletionStage<?> onClose(WebSocket socket, int statusCode, String reason) {
        disconnect();
        return null;
    }

    @Override public void onError(WebSocket socket, Throwable error) {
        disconnect();
    }

    private void disconnect() {
        disconnected.complete(null);
        Pending current = pending;
        if (current != null) current.reply().completeExceptionally(new IOException());
    }

    boolean alive() {
        return socket != null && !disconnected.isDone();
    }

    void onDisconnect(Runnable cleanup) {
        disconnected.thenRunAsync(cleanup, Thread::startVirtualThread);
    }

    @Override public void close() {
        if (alive() && session != null) {
            try {
                call("Browser.close", Map.of());
            } catch (IOException ignored) {
                // The socket may close before the browser acknowledges shutdown.
            }
        }
        disconnect();
        if (socket != null) socket.abort();
        client.shutdownNow();
    }
}
