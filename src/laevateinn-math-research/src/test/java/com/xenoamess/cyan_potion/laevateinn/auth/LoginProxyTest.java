package com.xenoamess.cyan_potion.laevateinn.auth;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class LoginProxyTest {
    private static final class Route extends ProxySelector {
        final List<String> paths = new CopyOnWriteArrayList<>();
        volatile List<Proxy> choices;

        @Override public List<Proxy> select(URI uri) {
            paths.add(uri.getPath());
            if (choices == null) throw new IllegalStateException("private-route");
            return choices;
        }

        @Override public void connectFailed(URI uri, SocketAddress address, IOException error) {}
    }

    private static String field(URI login, String name) {
        for (String pair : login.getRawQuery().split("&")) {
            if (pair.startsWith(name + "=")) return URLDecoder.decode(pair.substring(name.length() + 1), UTF_8);
        }
        throw new AssertionError("Missing browser callback argument");
    }

    @Test void onlyOidcUsesTheLiveRouteAndTheBrowserCallbackStaysLocal(@TempDir Path home) throws Exception {
        var route = new Route();
        var requests = new CopyOnWriteArrayList<Boolean>();
        var endpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint.createContext("/", exchange -> {
            try (exchange) {
                requests.add(exchange.getRequestURI().isAbsolute());
                exchange.getRequestBody().readAllBytes();
                byte[] reply = "{\"error\":\"invalid_scope\"}".getBytes(UTF_8);
                exchange.sendResponseHeaders(400, reply.length);
                exchange.getResponseBody().write(reply);
            }
        });
        endpoint.start();
        var base = URI.create("http://127.0.0.1:" + endpoint.getAddress().getPort());
        try (var browser = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            var auth = new ChatGptAuth(home, login -> {
                URI callback = URI.create(field(login, "redirect_uri") + "?state=" + field(login, "state")
                        + "&client_id=fixture&code=synthetic");
                assertEquals("127.0.0.1", callback.getHost());
                assertEquals(200, browser.send(HttpRequest.newBuilder(callback).build(),
                        HttpResponse.BodyHandlers.discarding()).statusCode());
            }, base, route);
            route.choices = List.of(new Proxy(Proxy.Type.HTTP, endpoint.getAddress()));
            assertThrows(ChatGptAuth.LoginFailure.class, auth::login);
            route.choices = List.of(Proxy.NO_PROXY);
            assertThrows(ChatGptAuth.LoginFailure.class, auth::login);
            route.choices = null;
            var error = assertThrows(ChatGptAuth.LoginFailure.class, auth::login);
            assertNull(error.getCause());
            assertFalse(error.getMessage().contains("private-route"));
            assertTrue(auth.account().isEmpty());
            assertEquals(List.of(true, false), requests);
            assertEquals(List.of("/api/accounts/oauth/token", "/api/accounts/oauth/token",
                    "/api/accounts/oauth/token"), route.paths);
        } finally {
            endpoint.stop(0);
        }
    }

    @Test void refreshRejectsAnUnsupportedRouteWithoutFallingBackToDirect() throws Exception {
        var route = new Route();
        var requests = new CopyOnWriteArrayList<Boolean>();
        var endpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint.createContext("/api/accounts/oauth/token", exchange -> {
            try (exchange) {
                requests.add(exchange.getRequestURI().isAbsolute());
                exchange.getRequestBody().readAllBytes();
                byte[] reply = "{}".getBytes(UTF_8);
                exchange.sendResponseHeaders(200, reply.length);
                exchange.getResponseBody().write(reply);
            }
        });
        endpoint.start();
        try {
            var server = URI.create("http://127.0.0.1:" + endpoint.getAddress().getPort());
            var oidc = new OpenAiOidc(server, route);
            var form = Map.of("grant_type", "refresh_token", "refresh_token", "fixture");
            route.choices = List.of(new Proxy(Proxy.Type.HTTP, endpoint.getAddress()));
            oidc.token(form);
            route.choices = List.of(new Proxy(Proxy.Type.SOCKS, endpoint.getAddress()), Proxy.NO_PROXY);
            var failure = assertThrows(ChatGptAuth.LoginFailure.class, () -> oidc.token(form));
            assertNull(failure.getCause());
            route.choices = List.of();
            assertThrows(ChatGptAuth.LoginFailure.class, () -> oidc.token(form));
            route.choices = List.of(Proxy.NO_PROXY);
            oidc.token(form);
            assertEquals(List.of(true, false), requests);
            assertEquals(4, route.paths.size());
        } finally {
            endpoint.stop(0);
        }
    }

    @Test void openingAndRestoringARegistrationDoesNotContactAProxyOrChangeJvmDefaults(@TempDir Path home)
            throws IOException {
        var route = new Route();
        var before = ProxySelector.getDefault();
        Path profile = home.resolve("player");
        try (var advisor = Advisor.withAccounts(home, profile, route)) {
            advisor.addAccount("合成账号");
        }
        try (var other = Advisor.withAccounts(home, profile, route)) {
            assertEquals(1, other.profiles().size());
            assertTrue(other.selectedAccount().isEmpty());
        }
        assertSame(before, ProxySelector.getDefault());
        assertTrue(route.paths.isEmpty());
    }
}
