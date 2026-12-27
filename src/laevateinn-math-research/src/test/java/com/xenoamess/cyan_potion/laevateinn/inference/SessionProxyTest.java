package com.xenoamess.cyan_potion.laevateinn.inference;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Both the target and the simulated HTTP proxies are local. None of them forwards a request. */
@Timeout(20)
final class SessionProxyTest {
    private static final class Route extends ProxySelector {
        volatile List<Proxy> selected = List.of(Proxy.NO_PROXY);

        @Override public List<Proxy> select(URI uri) {
            if (selected == null) throw new IllegalStateException("private-proxy");
            return selected;
        }

        @Override public void connectFailed(URI uri, SocketAddress address, IOException error) {}
    }

    private static HttpServer endpoint(List<String> received, String name) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                received.add(name + path);
                exchange.getRequestBody().readAllBytes();
                String reply = path.endsWith("/models") ? "{\"models\":[]}" : """
                        data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"message","status":"completed","role":"assistant","content":[{"type":"output_text","text":"result"}]}]}}

                        """;
                byte[] bytes = reply.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        return server;
    }

    @Test void readsTheCurrentSessionRouteBeforeEveryCatalogAndInferenceExchange() throws Exception {
        var received = new CopyOnWriteArrayList<String>();
        var direct = endpoint(received, "local");
        var first = endpoint(received, "first");
        var second = endpoint(received, "second");
        var base = URI.create("http://127.0.0.1:" + direct.getAddress().getPort() + "/v1/");
        var route = new Route();
        var initial = ProxySelector.getDefault();
        try (var client = new ResponsesClient(base, route);
             var independent = new ResponsesClient(base, new Route())) {
            route.selected = List.of(new Proxy(Proxy.Type.HTTP, first.getAddress()));
            assertTrue(client.models("fixture").isEmpty());
            assertTrue(independent.models("fixture").isEmpty());
            route.selected = List.of(new Proxy(Proxy.Type.HTTP, second.getAddress()));
            var result = client.respondRound("fixture", "model", "high", "rules", "question",
                    false, ignored -> {}, ignored -> {});
            assertEquals("result", result.text());
            assertTrue(client.models("fixture").isEmpty());
            route.selected = List.of(Proxy.NO_PROXY);
            assertTrue(client.models("fixture").isEmpty());
            assertSame(initial, ProxySelector.getDefault());
            assertEquals(List.of("first/v1/models", "local/v1/models", "second/v1/responses",
                    "second/v1/models", "local/v1/models"), received);
        } finally {
            direct.stop(0);
            first.stop(0);
            second.stop(0);
        }
    }

    @Test void brokenRouteCannotFallBackToAnExistingConnectionOrMarkTheTurnAsSent() throws Exception {
        var received = new CopyOnWriteArrayList<String>();
        var direct = endpoint(received, "local");
        var base = URI.create("http://127.0.0.1:" + direct.getAddress().getPort() + "/v1/");
        var route = new Route();
        try (var client = new ResponsesClient(base, route)) {
            client.models("fixture");
            var progress = new ArrayList<ResponsesClient.Progress>();
            route.selected = null;
            var failure = assertThrows(ResponsesClient.Failure.class, () -> client.respondRound(
                    "fixture", "model", "high", "rules", "question", false, ignored -> {}, progress::add));
            assertEquals(ResponsesClient.Kind.TEMPORARY, failure.kind());
            assertEquals("proxy_unavailable", failure.code());
            assertNull(failure.getCause());
            assertFalse(failure.getMessage().contains("private-proxy"));
            assertTrue(progress.isEmpty());
            route.selected = List.of();
            assertThrows(ResponsesClient.Failure.class, () -> client.models("fixture"));
            route.selected = List.of(new Proxy(Proxy.Type.SOCKS, direct.getAddress()), Proxy.NO_PROXY);
            assertThrows(ResponsesClient.Failure.class, () -> client.models("fixture"));
            assertEquals(List.of("local/v1/models"), received);
        } finally {
            direct.stop(0);
        }
    }
}
